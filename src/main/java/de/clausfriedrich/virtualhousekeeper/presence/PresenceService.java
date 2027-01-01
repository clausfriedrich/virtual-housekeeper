package de.clausfriedrich.virtualhousekeeper.presence;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Phone;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Sensor;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/**
 * Detects whether anybody is at home and sets the variable {@value #TARGET}. Two sources, asked every
 * {@link PresenceSettings#intervalSeconds()}:
 * <ol>
 * <li><b>Phones</b> in the WLAN ({@link ConnectedDevices}): at home at once, away only after a phone
 * has been missing for {@link PresenceSettings#phoneAwayMinutes()} without an outage in between.</li>
 * <li><b>Motion and outer doors</b> from the CCU-Historian, see {@link DoorMotionLogic}. The course since
 * the last query is read, because a door is often open for a few seconds only.</li>
 * </ol>
 * Somebody is at home if one source says so, nobody only if all sources in use say so. A source that
 * cannot be reached keeps its last state; one that knows nothing yet leaves the variable alone.
 * <p>
 * While the detection says "at home" it holds the variable (shared hold rule), so that a camera
 * assigned to the same variable cannot set it to false. The other way round a running hold time of a
 * camera keeps the variable true, and the variable becomes false when the last of them ends.
 * <p>
 * The state is stored and valid again after a restart; messages of doors and sensors from the time in
 * between are read later. Only the {@link AutomaticSimulation} depends on the result, if it is switched on.
 */
public final class PresenceService implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(PresenceService.class);

	/** The variable that takes the result; the admin creates it (it is not built in). */
	public static final String TARGET = "presence.home";

	/** How the detection appears in the hold rule. */
	static final String HOLDER = "presence detection";

	/** How far back the messages of newly chosen sensors are read. */
	public static final Duration LOOK_BACK = Duration.ofDays(7);

	/** Values per call of the CCU-Historian. */
	static final int LIMIT = 1000;

	private static final Duration TICK = Duration.ofSeconds(5);

	/** One phone for the admin page; {@code atHome} is {@code null} while unknown. */
	public record PhoneStatus(Phone phone, Boolean atHome, Instant lastSeen) {
	}

	/** One sensor for the admin page; {@code on} is motion or an open door. */
	public record SensorStatus(Sensor sensor, boolean on, Instant lastMessage) {
	}

	/** One source: last successful query and the current error, {@code null} if fine. */
	public record SourceStatus(boolean configured, boolean inUse, Instant lastSuccess, String error) {
	}

	/**
	 * @param checkUntil end of the quiet time after an outer door closed, {@code null} if none runs
	 * @param problem    why the result cannot be written to the variable, {@code null} if it can
	 */
	public record Status(boolean active, Boolean atHome, String reason, Instant since, Instant checkUntil, List<String> otherHolders,
			SourceStatus phones, SourceStatus sensors, String problem) {
	}

	/** State of the connection to a source; an outage is logged once. */
	private static final class Connection {

		final String name;

		volatile Instant lastSuccess;

		volatile String error;

		Connection(String name) {
			this.name = name;
		}

		void ok(Instant now) {
			if (error != null) {
				log.info("{} readable again.", name);
			}
			error = null;
			lastSuccess = now;
		}

		void failed(RuntimeException e) {
			String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			if (!message.equals(error)) {
				log.warn("{} not readable, presence keeps its last state: {}", name, message);
			}
			error = message;
		}

	}

	private final ConnectedDevices devices;

	private final HistorianClient historian;

	private final VariableRegistry registry;

	private final PresenceStore store;

	private final Clock clock;

	private final PresenceStore.State state;

	private final Connection wlan = new Connection("Omada controller");

	private final Connection archive = new Connection("CCU-Historian");

	/** Since when a phone (by variable key) has been missing without an outage in between. */
	private final Map<String, Instant> missingSince = new HashMap<>();

	private final Map<String, Instant> lastSeen = new HashMap<>();

	/** Last value per sensor since the start, for the admin page. */
	private final Map<Long, Boolean> lastValue = new HashMap<>();

	private volatile PresenceSettings settings;

	private String problem;

	private Instant lastQuery;

	private ScheduledExecutorService executor;

	/** {@code null} if not connected. */
	private volatile AutomaticSimulation automatic;

	/**
	 * Create it before the camera pipeline starts: the stored state then already holds the variable.
	 *
	 * @param devices   {@code null} if the Omada controller is not configured
	 * @param historian {@code null} if the CCU-Historian is not configured; closed by its owner
	 */
	public PresenceService(ConnectedDevices devices, HistorianClient historian, VariableRegistry registry, Path dataDir,
			Clock clock) {
		this.devices = devices;
		this.historian = historian;
		this.registry = registry;
		this.store = new PresenceStore(dataDir);
		this.clock = clock;
		this.settings = store.loadSettings();
		this.state = store.loadState();
		if (settings.active() && Boolean.TRUE.equals(state.result)) {
			registry.holds().hold(TARGET, HOLDER);
		}
	}

	/** Called by the automatic simulation itself; before {@link #start()}. */
	void useAutomatic(AutomaticSimulation simulation) {
		this.automatic = simulation;
	}

	/** The automatic start of the presence simulation, {@code null} if it is not connected. */
	public AutomaticSimulation automatic() {
		return automatic;
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "presence");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::tickSafely, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public void close() {
		ScheduledExecutorService e;
		synchronized (this) {
			e = executor;
			executor = null;
		}
		if (e != null) {
			e.shutdownNow();
		}
	}

	private void tickSafely() {
		try {
			Instant now = clock.instant();
			if (lastQuery == null || !now.isBefore(lastQuery.plusSeconds(settings.intervalSeconds()))) {
				lastQuery = now;
				query();
			}
			// Every tick, because a camera can report somebody between two queries.
			AutomaticSimulation a = automatic;
			if (a != null) {
				a.tick();
			}
		}
		catch (RuntimeException e) {
			log.error("Error in the presence detection", e);
		}
	}

	private void queryLater() {
		ScheduledExecutorService e;
		synchronized (this) {
			e = executor;
		}
		if (e != null) {
			try {
				e.execute(() -> {
					lastQuery = null;
					tickSafely();
				});
			}
			catch (RejectedExecutionException ex) {
				// stopped
			}
		}
	}

	// --- detection -----------------------------------------------------------------------------------

	/** Asks both sources and sets the variables. The network is used without holding a lock. */
	void query() {
		PresenceSettings s = settings;
		if (!s.active()) {
			return;
		}
		if (!s.phones().isEmpty() && devices != null) {
			try {
				Set<String> macs = devices.macs();
				Instant now = clock.instant();
				synchronized (this) {
					if (s != settings) {
						return;
					}
					phones(s, macs, now);
					wlan.ok(now);
				}
			}
			catch (RuntimeException e) {
				synchronized (this) {
					// The time of a phone counts anew after an outage.
					missingSince.clear();
					wlan.failed(e);
				}
			}
		}
		if (!s.motion().isEmpty() && historian != null) {
			try {
				// Before the query: only up to here all messages are known.
				Instant now = clock.instant();
				List<DoorMotionLogic.Message> messages = messages(s, now);
				synchronized (this) {
					if (s != settings) {
						return;
					}
					Duration quiet = Duration.ofMinutes(s.quietMinutes());
					for (DoorMotionLogic.Message m : messages) {
						lastValue.put(m.sensor().id(), m.on());
						state.sensors.message(m, quiet);
					}
					state.sensors.advance(now, quiet);
					archive.ok(now);
				}
			}
			catch (RuntimeException e) {
				archive.failed(e);
			}
		}
		evaluate(s);
	}

	private void phones(PresenceSettings s, Set<String> macs, Instant now) {
		for (Phone p : s.phones()) {
			String key = p.variable();
			if (p.macs().stream().anyMatch(macs::contains)) {
				missingSince.remove(key);
				lastSeen.put(key, now);
				state.phones.put(key, true);
			}
			else {
				Instant since = missingSince.computeIfAbsent(key, k -> now);
				if (!now.isBefore(since.plus(Duration.ofMinutes(s.phoneAwayMinutes())))) {
					state.phones.put(key, false);
				}
			}
		}
	}

	/** All messages of the sensors that are not handled yet, in the order of time. */
	private List<DoorMotionLogic.Message> messages(PresenceSettings s, Instant now) {
		Map<Long, Instant> handled;
		synchronized (this) {
			handled = new HashMap<>(state.sensors.handled);
		}
		List<DoorMotionLogic.Message> result = new ArrayList<>();
		for (Sensor sensor : s.motion()) {
			read(sensor, false, handled.get(sensor.id()), now, result);
		}
		for (Sensor sensor : s.doors()) {
			read(sensor, true, handled.get(sensor.id()), now, result);
		}
		result.sort(Comparator.comparing(DoorMotionLogic.Message::time));
		return result;
	}

	private void read(Sensor sensor, boolean door, Instant handled, Instant now, List<DoorMotionLogic.Message> result) {
		Instant oldest = now.minus(LOOK_BACK);
		Instant begin = handled == null || handled.isBefore(oldest) ? oldest : handled.plusMillis(1);
		List<HistorianClient.Sample> samples;
		do {
			samples = historian.timeseries(sensor.id(), begin, LIMIT);
			for (HistorianClient.Sample x : samples) {
				if (x.good() && x.value() != null) {
					result.add(new DoorMotionLogic.Message(sensor, door, x.time(), x.value().signum() != 0));
				}
				begin = x.time().plusMillis(1);
			}
		}
		while (samples.size() >= LIMIT);
	}

	/** Puts the sources together and sets the variables. */
	private synchronized void evaluate(PresenceSettings s) {
		if (s != settings) {
			return;
		}
		for (Phone p : s.phones()) {
			Boolean home = state.phones.get(p.variable());
			if (home != null) {
				setPhone(p, home, s.phoneAwayMinutes());
			}
		}
		Boolean result = result(s);
		if (result != null) {
			if (!result.equals(state.result)) {
				state.result = result;
				state.since = clock.instant();
			}
			state.reason = reason(s, result);
			setTarget(result, state.reason);
		}
		store.saveState(state);
	}

	/** {@code null} if no source says "at home" and one in use does not know. */
	private Boolean result(PresenceSettings s) {
		List<Boolean> parts = new ArrayList<>();
		s.phones().forEach(p -> parts.add(state.phones.get(p.variable())));
		if (!s.motion().isEmpty()) {
			parts.add(state.sensors.somebody);
		}
		if (parts.contains(Boolean.TRUE)) {
			return true;
		}
		return parts.isEmpty() || parts.contains(null) ? null : false;
	}

	private String reason(PresenceSettings s, boolean result) {
		List<String> parts = new ArrayList<>();
		if (result) {
			s.phones()
				.stream()
				.filter(p -> Boolean.TRUE.equals(state.phones.get(p.variable())))
				.forEach(p -> parts.add("phone '" + p.name() + "' in the WLAN"));
			if (!s.motion().isEmpty() && Boolean.TRUE.equals(state.sensors.somebody)) {
				parts.add(state.sensors.reason);
			}
		}
		else {
			if (!s.phones().isEmpty()) {
				parts.add("no phone in the WLAN (" + String.join(", ", s.phones().stream().map(Phone::name).toList())
						+ ")");
			}
			if (!s.motion().isEmpty()) {
				parts.add(state.sensors.reason);
			}
		}
		return String.join("; ", parts);
	}

	private void setPhone(Phone p, boolean home, int awayMinutes) {
		try {
			if (registry.get(p.variable()).isEmpty()) {
				registry.addCustom(phoneVariable(p.variable()));
			}
			registry.setWithNote(p.variable(), Boolean.toString(home), ChangeSource.PRESENCE,
					"phone '" + p.name() + "' " + (home ? "in the WLAN" : "not in the WLAN for " + awayMinutes + " min"));
		}
		catch (RuntimeException e) {
			log.warn("Phone variable '{}' cannot be set: {}", p.variable(), e.getMessage());
		}
	}

	private void setTarget(boolean home, String reason) {
		String found = targetProblem();
		if (!Objects.equals(found, problem)) {
			problem = found;
			if (found != null) {
				log.warn("Presence detection: {}", found);
			}
		}
		if (found != null) {
			return;
		}
		// Together, so that a camera whose hold time ends right now cannot set false in between.
		synchronized (registry) {
			if (home) {
				registry.holds().hold(TARGET, HOLDER);
			}
			else if (!registry.holds().release(TARGET, HOLDER)) {
				return;
			}
			registry.setWithNote(TARGET, Boolean.toString(home), ChangeSource.PRESENCE, reason);
		}
	}

	private String targetProblem() {
		Variable v = registry.get(TARGET).orElse(null);
		if (v == null) {
			return "there is no variable '" + TARGET + "'; create it on the page Variables (type boolean)";
		}
		return v.definition().type() != VariableType.BOOLEAN || !v.definition().writable()
				? "the variable '" + TARGET + "' must be a writable boolean" : null;
	}

	// --- settings ------------------------------------------------------------------------------------

	public PresenceSettings settings() {
		return settings;
	}

	/**
	 * Checks and saves new settings and queries the sources at once. A new phone gets its variable; the
	 * variable of a removed phone is deleted.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public void saveSettings(PresenceSettings wanted) {
		wanted.validate();
		synchronized (this) {
			PresenceSettings old = settings;
			Set<String> used = new HashSet<>();
			wanted.phones().stream().map(Phone::variable).filter(Objects::nonNull).forEach(used::add);
			List<Phone> phones = new ArrayList<>();
			List<String> created = new ArrayList<>();
			for (Phone p : wanted.phones()) {
				if (p.variable() == null) {
					String key = freeKey(p.name(), used);
					used.add(key);
					created.add(key);
					phones.add(new Phone(p.name(), key, p.macs()));
				}
				else {
					phones.add(p);
				}
			}
			PresenceSettings s = wanted.withPhones(phones);
			created.forEach(key -> registry.addCustom(phoneVariable(key)));
			try {
				store.saveSettings(s);
			}
			catch (RuntimeException e) {
				created.forEach(registry::removeCustom);
				throw e;
			}
			settings = s;
			for (Phone p : old.phones()) {
				if (!used.contains(p.variable())) {
					forget(p.variable());
					if (registry.isCustom(p.variable())) {
						registry.removeCustom(p.variable());
					}
				}
			}
			if (!s.motion().equals(old.motion()) || !s.doors().equals(old.doors())) {
				// The messages of all sensors are read again, so that they are handled in order.
				state.sensors.clear();
				lastValue.clear();
			}
			if (!s.active()) {
				registry.holds().release(TARGET, HOLDER);
				state.result = null;
				state.reason = null;
				state.since = null;
				problem = null;
			}
			if (s.phones().isEmpty()) {
				wlan.error = null;
			}
			if (s.motion().isEmpty()) {
				archive.error = null;
			}
			store.saveState(state);
		}
		log.info("Presence settings saved: {} phone(s), {} motion sensor(s), {} door(s).", wanted.phones().size(),
				wanted.motion().size(), wanted.doors().size());
		queryLater();
	}

	private void forget(String key) {
		state.phones.remove(key);
		missingSince.remove(key);
		lastSeen.remove(key);
	}

	private static VariableDefinition phoneVariable(String key) {
		return VariableDefinition.custom(key, "Presence", VariableType.BOOLEAN, Visibility.ADMIN,
				"This phone is at home (set by the presence detection)");
	}

	/** {@code presence.phone_<name>}, with a number if it is taken. */
	private String freeKey(String name, Set<String> used) {
		String part = name.toLowerCase(Locale.ROOT)
			.replace("ä", "ae")
			.replace("ö", "oe")
			.replace("ü", "ue")
			.replace("ß", "ss")
			.replaceAll("[^a-z0-9]+", "_")
			.replaceAll("^_|_$", "");
		String base = "presence.phone" + (part.isEmpty() ? "" : "_" + part);
		String key = base;
		for (int i = 2; used.contains(key) || registry.get(key).isPresent(); i++) {
			key = base + "_" + i;
		}
		return key;
	}

	// --- for the pages -------------------------------------------------------------------------------

	public synchronized Status status() {
		PresenceSettings s = settings;
		return new Status(s.active(), state.result, state.reason, state.since,
				state.sensors.checking ? state.sensors.lastClosed.plus(Duration.ofMinutes(s.quietMinutes())) : null,
				registry.holds().holders(TARGET).stream().filter(h -> !h.equals(HOLDER)).toList(),
				new SourceStatus(devices != null, !s.phones().isEmpty(), wlan.lastSuccess, wlan.error),
				new SourceStatus(historian != null, !s.motion().isEmpty(), archive.lastSuccess, archive.error),
				problem);
	}

	public synchronized List<PhoneStatus> phones() {
		return settings.phones()
			.stream()
			.map(p -> new PhoneStatus(p, state.phones.get(p.variable()), lastSeen.get(p.variable())))
			.toList();
	}

	/** The chosen sensors by id; {@code lastMessage} is {@code null} without a message in {@link #LOOK_BACK}. */
	public synchronized Map<Long, SensorStatus> sensors() {
		Map<Long, SensorStatus> result = new LinkedHashMap<>();
		for (Sensor x : settings.motion()) {
			result.put(x.id(), new SensorStatus(x, lastValue.getOrDefault(x.id(), false), state.sensors.handled.get(x.id())));
		}
		for (Sensor x : settings.doors()) {
			result.put(x.id(), new SensorStatus(x, state.sensors.openDoors.contains(x.id()),
					state.sensors.handled.get(x.id())));
		}
		return result;
	}

	/**
	 * Data points that look like motion or presence sensors and contacts, with their latest value.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be read
	 */
	public List<HistorianClient.LatestValue> candidates() {
		return historian == null ? List.of() : historian.presenceSensors();
	}

}
