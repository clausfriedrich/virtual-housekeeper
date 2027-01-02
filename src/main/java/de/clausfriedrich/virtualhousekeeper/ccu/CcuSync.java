package de.clausfriedrich.virtualhousekeeper.ccu;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * Keeps the variables with "Send to CCU" in step with their system variables in the CCU.
 * <ul>
 * <li>A change from the admin, the AI or the housekeeper is written to the CCU at once and read
 * back. Own writes do not count as changes from outside.</li>
 * <li>Every {@link #POLL_INTERVAL} the system variables are read. The CCU leads: a different
 * value there is taken over with the source {@link ChangeSource#CCU}. After a restart the values
 * therefore come from the CCU, not from the data directory.</li>
 * <li>If the CCU cannot be reached, changes stay allowed. Only the last value per variable is
 * kept and written once the CCU is back, even if the CCU value changed meanwhile ("written
 * late"). Changes older than the expiry time are dropped instead.</li>
 * <li>A local change that is not yet written is never overwritten by a CCU value read before it
 * was written; the change is written first.</li>
 * </ul>
 * Only variables of type {@link VariableType#BOOLEAN} (CCU type logic) and
 * {@link VariableType#NUMBER} (CCU type number) are supported; the JSON-RPC interface has no
 * method to write strings. All work runs on one thread.
 */
public final class CcuSync implements CcuStatus, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CcuSync.class);

	/** How often the CCU is read; from the concept, later adjustable in the admin interface. */
	public static final Duration POLL_INTERVAL = Duration.ofSeconds(10);

	/** How long a change waits for the CCU unless the variable sets its own expiry time. */
	public static final Duration DEFAULT_EXPIRY = Duration.ofMinutes(15);

	static final int MAX_WARNINGS = 100;

	/** State of one variable towards the CCU. */
	public enum State {
		/** Same value in the housekeeper and the CCU. */
		SYNCHRONIZED,
		/** A change waits for the CCU, or the CCU cannot be reached. */
		NOT_SYNCHRONIZED,
		/** The system variable is missing, has another type, or did not take the value. */
		ERROR
	}

	/** State of one variable with a message for the admin. */
	public record Status(State state, String message, Instant since) {

	}

	/** Something the admin and the AI should know about, e.g. a dropped change. */
	public record Warning(Instant time, String key, String message) {

	}

	/** @param quiet a keep-alive write of an unchanged value or a measured value: logged only at DEBUG */
	private record Pending(String value, Instant since, boolean failedOnce, boolean quiet) {

	}

	private final VariableRegistry registry;

	private final CcuSystemVariables ccu;

	private final Clock clock;

	/** Runs all work of this class, one task at a time. */
	private final Executor executor;

	/** Owns the thread in production; {@code null} in tests. */
	private ScheduledExecutorService scheduler;

	/** Changes not yet confirmed by the CCU; only touched on the executor thread. */
	private final Map<String, Pending> pending = new HashMap<>();

	/**
	 * Number of local changes per variable handed to the executor but not yet taken into
	 * {@link #pending}. Counted up in the registry's lock, so that a poll that read the CCU before
	 * the change does not overwrite it with the old CCU value.
	 */
	private final Map<String, Integer> queued = new ConcurrentHashMap<>();

	private final Map<String, Status> status = new ConcurrentHashMap<>();

	private final Deque<Warning> warnings = new ArrayDeque<>();

	private volatile boolean reachable = true;

	private volatile Instant lastContact;

	private volatile List<CcuSystemVariable> systemVariables = List.of();

	CcuSync(VariableRegistry registry, CcuSystemVariables ccu, Clock clock, Executor executor) {
		this.registry = registry;
		this.ccu = ccu;
		this.clock = clock;
		this.executor = executor;
		registry.addChangeListener(this::onChange);
		registry.addRefreshListener(this::onRefresh);
	}

	/** Connects the registry with the CCU and starts reading it every {@link #POLL_INTERVAL}. */
	public static CcuSync start(VariableRegistry registry, CcuSystemVariables ccu) {
		ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "ccu-sync");
			thread.setDaemon(true);
			return thread;
		});
		CcuSync sync = new CcuSync(registry, ccu, Clock.systemUTC(), executor);
		sync.scheduler = executor;
		executor.scheduleWithFixedDelay(sync::pollSafely, 0, POLL_INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
		return sync;
	}

	@Override
	public boolean enabled() {
		return true;
	}

	@Override
	public boolean reachable() {
		return reachable && lastContact != null;
	}

	@Override
	public Instant lastContact() {
		return lastContact;
	}

	@Override
	public Optional<Status> status(String key) {
		return Optional.ofNullable(status.get(key));
	}

	@Override
	public List<Warning> warnings() {
		synchronized (warnings) {
			return new ArrayList<>(warnings);
		}
	}

	@Override
	public List<CcuSystemVariable> systemVariables() {
		return systemVariables;
	}

	@Override
	public void close() {
		if (scheduler != null) {
			scheduler.shutdownNow();
			try {
				scheduler.awaitTermination(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		ccu.close();
	}

	// --- runs in the registry's lock: only hand over to the executor ---------------------------

	private void onChange(Variable variable, ChangeSource source) {
		if (source == ChangeSource.CCU || !variable.settings().sendToCcu()) {
			return;
		}
		String key = variable.definition().key();
		String value = variable.value().value();
		Instant now = clock.instant();
		queued.merge(key, 1, Integer::sum);
		executor.execute(() -> {
			queued.computeIfPresent(key, (k, n) -> n > 1 ? n - 1 : null);
			onLocalChange(key, value, now, source == ChangeSource.MEASUREMENT, source == ChangeSource.MEASUREMENT);
		});
	}

	/** A trigger keeps its value alive: write it again, quietly. */
	private void onRefresh(Variable variable) {
		if (!variable.settings().sendToCcu()) {
			return;
		}
		String key = variable.definition().key();
		String value = variable.value().value();
		Instant now = clock.instant();
		executor.execute(() -> onLocalChange(key, value, now, true, false));
	}

	// --- executor thread -------------------------------------------------------------------------

	/** @param measured a value that changes all the time: no warning per change while the CCU is away */
	private void onLocalChange(String key, String value, Instant since, boolean quiet, boolean measured) {
		Pending previous = pending.get(key);
		pending.put(key, new Pending(value, since, previous != null && previous.failedOnce(),
				quiet && (previous == null || previous.quiet())));
		Variable variable = registry.get(key).orElse(null);
		if (variable == null || !variable.settings().sendToCcu()) {
			pending.remove(key);
			return;
		}
		if (!reachable) {
			markFailed(key);
			if (!measured) {
				warn(key, "Changed while the CCU cannot be reached; the value is written when it is back.");
			}
			setStatus(key, State.NOT_SYNCHRONIZED, "Waiting for the CCU.");
			return;
		}
		try {
			writePending(variable);
		}
		catch (CcuException e) {
			lostConnection(e);
			markFailed(key);
			if (!measured) {
				warn(key, "Changed while the CCU cannot be reached; the value is written when it is back.");
			}
		}
	}

	void pollSafely() {
		try {
			poll();
		}
		catch (RuntimeException e) {
			log.warn("Reading the CCU failed: {}", e.toString());
		}
	}

	/** Reads all system variables once and brings each variable in step. */
	void poll() {
		Map<String, CcuSystemVariable> all;
		try {
			all = ccu.readAll();
		}
		catch (CcuException e) {
			lostConnection(e);
			return;
		}
		if (!reachable) {
			log.info("The CCU can be reached again.");
		}
		reachable = true;
		lastContact = clock.instant();
		systemVariables = all.values().stream()
			.sorted(Comparator.comparing(CcuSystemVariable::name, String.CASE_INSENSITIVE_ORDER))
			.toList();
		for (Variable variable : registry.list()) {
			String key = variable.definition().key();
			if (!variable.settings().sendToCcu()) {
				status.remove(key);
				pending.remove(key);
				continue;
			}
			try {
				syncOne(variable, all.get(ccuName(variable)));
			}
			catch (CcuException e) {
				lostConnection(e);
				return;
			}
		}
	}

	private void syncOne(Variable variable, CcuSystemVariable sv) {
		String key = variable.definition().key();
		String name = ccuName(variable);
		if (sv == null) {
			setStatus(key, State.ERROR, "System variable '" + name + "' does not exist in the CCU.");
			return;
		}
		String problem = typeProblem(variable.definition().type(), sv.type());
		if (problem != null) {
			setStatus(key, State.ERROR, problem);
			return;
		}
		Pending p = pending.get(key);
		if (p != null) {
			if (expired(variable, p)) {
				pending.remove(key);
				warn(key, "Change to " + p.value() + " dropped: the CCU could not be reached before it expired.");
			}
			else {
				writePending(variable);
				return;
			}
		}
		String ccuValue;
		try {
			ccuValue = variable.definition().type().normalize(sv.value());
		}
		catch (IllegalArgumentException e) {
			setStatus(key, State.ERROR, "The CCU reports an unexpected value: " + sv.value());
			return;
		}
		// In the registry's lock: a local change made after the CCU was read is queued and wins.
		synchronized (registry) {
			if (queued.containsKey(key)) {
				return;
			}
			Variable current = registry.get(key).orElse(null);
			if (current == null) {
				return;
			}
			if (!ccuValue.equals(current.value().value())) {
				registry.set(key, ccuValue, ChangeSource.CCU);
			}
		}
		setStatus(key, State.SYNCHRONIZED, null);
	}

	/** Writes the pending value of a variable and reads it back. */
	private void writePending(Variable variable) {
		String key = variable.definition().key();
		Pending p = pending.get(key);
		if (p == null) {
			return;
		}
		String name = ccuName(variable);
		VariableType type = variable.definition().type();
		switch (type) {
			case BOOLEAN -> ccu.writeBoolean(name, Boolean.parseBoolean(p.value()));
			case NUMBER -> ccu.writeNumber(name, new BigDecimal(p.value()));
			case STRING -> {
				pending.remove(key);
				setStatus(key, State.ERROR, "Strings cannot be written to the CCU.");
				return;
			}
		}
		String back = ccu.read(name);
		pending.remove(key);
		String confirmed;
		try {
			confirmed = type.normalize(back);
		}
		catch (IllegalArgumentException e) {
			confirmed = null;
		}
		if (!p.value().equals(confirmed)) {
			setStatus(key, State.ERROR, "The CCU did not take " + p.value() + ", it reports '" + back + "'.");
			warn(key, "The CCU did not take " + p.value() + "; its value '" + back + "' is taken over.");
			return;
		}
		if (p.failedOnce()) {
			warn(key, "Written late: " + p.value() + " (changed at " + p.since() + ").");
		}
		setStatus(key, State.SYNCHRONIZED, null);
		if (p.quiet()) {
			log.debug("Wrote '{}' = {} to the CCU (keep-alive or measured)", name, p.value());
		}
		else {
			log.info("Wrote '{}' = {} to the CCU", name, p.value());
		}
	}

	private void lostConnection(CcuException e) {
		if (reachable) {
			log.warn("The CCU cannot be reached: {}", e.getMessage());
		}
		reachable = false;
		for (String key : pending.keySet()) {
			markFailed(key);
		}
		for (Variable variable : registry.list()) {
			if (variable.settings().sendToCcu()) {
				setStatus(variable.definition().key(), State.NOT_SYNCHRONIZED, "The CCU cannot be reached.");
			}
		}
	}

	private void markFailed(String key) {
		pending.computeIfPresent(key, (k, p) -> new Pending(p.value(), p.since(), true, p.quiet()));
	}

	private boolean expired(Variable variable, Pending p) {
		Integer minutes = variable.settings().pendingExpiryMinutes();
		Duration expiry = minutes == null ? DEFAULT_EXPIRY : Duration.ofMinutes(minutes);
		return p.since().plus(expiry).isBefore(clock.instant());
	}

	private static String ccuName(Variable variable) {
		return variable.settings().effectiveCcuName(variable.definition().key());
	}

	/** Why a variable type does not fit the CCU type, or {@code null} if it fits. */
	static String typeProblem(VariableType type, String ccuType) {
		String expected = switch (type) {
			case BOOLEAN -> "LOGIC";
			case NUMBER -> "NUMBER";
			case STRING -> null;
		};
		if (expected == null) {
			return "Strings cannot be written to the CCU.";
		}
		if (!expected.equals(ccuType)) {
			return "The system variable has the CCU type " + ccuType + ", expected " + expected + ".";
		}
		return null;
	}

	private void setStatus(String key, State state, String message) {
		Status old = status.get(key);
		if (old != null && old.state() == state && Objects.equals(old.message(), message)) {
			return;
		}
		status.put(key, new Status(state, message, clock.instant()));
		if (state == State.ERROR) {
			log.warn("CCU: {}: {}", key, message);
		}
	}

	private void warn(String key, String message) {
		log.warn("CCU: {}: {}", key, message);
		synchronized (warnings) {
			warnings.addFirst(new Warning(clock.instant(), key, message));
			while (warnings.size() > MAX_WARNINGS) {
				warnings.removeLast();
			}
		}
	}

}
