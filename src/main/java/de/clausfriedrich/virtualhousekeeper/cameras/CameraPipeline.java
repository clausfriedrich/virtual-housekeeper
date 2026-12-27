package de.clausfriedrich.virtualhousekeeper.cameras;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;

/**
 * Turns camera detections into variable values:
 * <ol>
 * <li><b>Normalize</b>: the camera's type becomes a {@link CameraCategory} by the type table of the
 * settings. Unknown types become {@link CameraCategory#SONSTIGES} and are logged, not dropped
 * silently. The time of receipt counts; the camera's own time is only carried along.</li>
 * <li><b>Filter</b>: only PERSON, FAHRZEUG and TIER go on.</li>
 * <li><b>Switch time</b>: an assignment may be limited to darkness or daylight ({@link SwitchTime}).
 * Outside of it a detection is only remembered; a running hold time ends normally.</li>
 * <li><b>Hold</b>: the assigned boolean variable is set to true. After the hold time without a
 * further event of the same camera and category it is set back to false; every event starts the
 * hold time again. If several assignments or triggers share one variable, it falls back only when
 * none of them holds it any more (shared hold rule). The main switch of the presence simulation is
 * never set.</li>
 * <li><b>Count</b>: an optional number variable of the assignment is raised by one every time the
 * pair becomes active, i.e. per visit, not per message. It is never reset.</li>
 * </ol>
 * The registry changes a value only if it differs, so the CCU is written only on a change of state.
 * Writing to the CCU happens on the CCU sync's own thread; errors there are logged and never reach
 * the webhook. All work of this class runs on one thread, in the order the detections arrived.
 */
public final class CameraPipeline implements Consumer<CameraDetection>, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CameraPipeline.class);

	/** How often ended hold times are checked; the hold time ends at most this much late. */
	static final Duration TICK = Duration.ofSeconds(1);

	/** How many events the admin page shows. */
	static final int RECENT_EVENTS = 20;

	/** A pair that is active right now, for the admin page. */
	public record ActiveHold(String camera, CameraCategory category, String variable, Instant until) {
	}

	private final CameraRepository repository;

	private final VariableRegistry registry;

	private final SunTimesSource sun;

	private final ZoneId zone;

	private final Clock clock;

	private final Executor executor;

	/** Owns the thread in production; {@code null} in tests. */
	private ScheduledExecutorService scheduler;

	private final HoldTimers timers = new HoldTimers();

	/** The variable each active pair set; it may differ from the settings after a change. */
	private final Map<HoldTimers.Key, String> activeVariables = new HashMap<>();

	private final Deque<CameraEvent> recent = new ArrayDeque<>();

	CameraPipeline(CameraRepository repository, VariableRegistry registry, SunTimesSource sun, ZoneId zone, Clock clock,
			Executor executor) {
		this.repository = repository;
		this.registry = registry;
		this.sun = sun;
		this.zone = zone;
		this.clock = clock;
		this.executor = executor;
		repository.addListener(settings -> run(() -> settingsChanged(settings)));
	}

	/**
	 * Starts the pipeline: sets all assigned variables to false (also in the CCU, even if the
	 * housekeeper already has false), then checks the hold times every {@link #TICK}.
	 *
	 * @param sun sunrise and sunset for assignments limited to darkness or daylight
	 */
	public static CameraPipeline start(CameraRepository repository, VariableRegistry registry, SunTimesSource sun,
			ZoneId zone) {
		ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "camera-events");
			thread.setDaemon(true);
			return thread;
		});
		CameraPipeline pipeline = new CameraPipeline(repository, registry, sun, zone, Clock.systemUTC(), executor);
		pipeline.scheduler = executor;
		executor.execute(pipeline::resetAll);
		executor.scheduleWithFixedDelay(pipeline::tickSafely, TICK.toMillis(), TICK.toMillis(),
				TimeUnit.MILLISECONDS);
		return pipeline;
	}

	/** Queues a detection; never blocks. */
	@Override
	public void accept(CameraDetection detection) {
		run(() -> process(detection));
	}

	private void run(Runnable task) {
		try {
			executor.execute(() -> {
				try {
					task.run();
				}
				catch (RuntimeException e) {
					log.error("Error while handling a camera event", e);
				}
			});
		}
		catch (RejectedExecutionException e) {
			log.warn("Camera event dropped: the pipeline is stopped.");
		}
	}

	// --- pipeline thread -----------------------------------------------------------------------

	/** Sets every assigned variable to false and has it written to the CCU again. */
	synchronized void resetAll() {
		Set<String> variables = new LinkedHashSet<>();
		for (CameraSettings.Assignment a : repository.settings().assignments()) {
			// Neither the main switch nor a variable a trigger or the presence detection holds right now is touched.
			if (Variables.blockedTarget(a.variable()) == null && !registry.holds().isHeld(a.variable())) {
				variables.add(a.variable());
			}
		}
		for (String variable : variables) {
			try {
				registry.setAndResend(variable, "false", ChangeSource.CAMERA);
			}
			catch (RuntimeException e) {
				log.warn("Could not reset camera variable '{}': {}", variable, e.getMessage());
			}
		}
		if (!variables.isEmpty()) {
			log.info("Camera variables reset to false: {}", variables);
		}
	}

	/** Normalizes a detection with the given settings. */
	static CameraEvent normalize(CameraDetection d, CameraSettings settings) {
		return new CameraEvent(d.camera(), settings.categoryOf(d.type()), d.type(), d.receivedAt(), d.cameraTime());
	}

	synchronized void process(CameraDetection detection) {
		CameraSettings settings = repository.settings();
		if (!settings.hasCamera(detection.camera())) {
			log.warn("Event from unknown camera '{}' (type {}) ignored; add the camera in the admin interface.",
					detection.camera(), detection.type());
			return;
		}
		CameraEvent event = normalize(detection, settings);
		remember(event);
		if (!event.category().triggers()) {
			log.info("Camera '{}': type {} counts as {}, nothing is set.", event.camera(), event.type(),
					event.category());
			return;
		}
		Optional<CameraSettings.Assignment> assignment = settings.assignment(event.camera(), event.category());
		if (assignment.isEmpty()) {
			log.info("Camera '{}': {} detected, no variable assigned.", event.camera(), event.category());
			return;
		}
		CameraSettings.Assignment a = assignment.get();
		HoldTimers.Key key = new HoldTimers.Key(event.camera(), event.category());
		String blocked = Variables.blockedTarget(a.variable());
		if (blocked != null) {
			log.warn("Camera '{}': {} detected, nothing is set: {}", event.camera(), event.category(), blocked);
			return;
		}
		Optional<Boolean> allowed = a.switchTime().allows(event.receivedAt(), zone, sun);
		if (allowed.isEmpty()) {
			log.warn("Camera '{}': sunrise and sunset are unknown, '{}' is ignored for {}.", event.camera(),
					a.switchTime().label(), event.category());
		}
		else if (!allowed.get()) {
			log.info("Camera '{}': {} detected, nothing is set: {}.", event.camera(), event.category(),
					a.switchTime().label());
			return;
		}
		String previous = activeVariables.put(key, a.variable());
		if (previous != null && !previous.equals(a.variable())) {
			release(key, previous);
		}
		if (timers.event(key, event.receivedAt(), Duration.ofSeconds(a.holdSeconds()))) {
			log.info("Camera '{}': {} detected, '{}' on for {} s.", event.camera(), event.category(), a.variable(),
					a.holdSeconds());
			if (a.counterVariable() != null) {
				count(a.counterVariable());
			}
		}
		registry.holds().hold(a.variable(), holder(key));
		// Every event sets true again: if something else set false meanwhile, the event wins.
		set(a.variable(), true, "camera '" + event.camera() + "': " + event.category() + " detected");
	}

	void tickSafely() {
		try {
			tick();
		}
		catch (RuntimeException e) {
			log.error("Error while checking the camera hold times", e);
		}
	}

	/** Ends the hold times that are over. */
	synchronized void tick() {
		for (HoldTimers.Key key : timers.expire(clock.instant())) {
			String variable = activeVariables.remove(key);
			if (variable != null) {
				log.info("Camera '{}': no {} for the hold time.", key.camera(), key.category());
				release(key, variable);
			}
		}
	}

	/** After a change of the settings, pairs whose assignment is gone or changed end at once. */
	synchronized void settingsChanged(CameraSettings settings) {
		for (HoldTimers.Key key : new ArrayList<>(activeVariables.keySet())) {
			String variable = activeVariables.get(key);
			boolean unchanged = settings.assignment(key.camera(), key.category())
				.map(a -> a.variable().equals(variable))
				.orElse(false);
			if (!unchanged) {
				timers.remove(key);
				activeVariables.remove(key);
				release(key, variable);
			}
		}
	}

	/**
	 * The pair lets its variable go; it becomes false unless another pair or a trigger still holds
	 * it (shared hold rule, {@link de.clausfriedrich.virtualhousekeeper.variables.VariableHolds}).
	 */
	private void release(HoldTimers.Key key, String variable) {
		// Together, so that a source that starts to hold right now is not overwritten.
		synchronized (registry) {
			if (registry.holds().release(variable, holder(key))) {
				set(variable, false, "camera '" + key.camera() + "': hold time over");
				return;
			}
		}
		log.info("Camera '{}': '{}' stays on, still held by {}", key.camera(), variable,
				registry.holds().holders(variable));
	}

	/** How a camera and category pair appears in the hold rule. */
	static String holder(HoldTimers.Key key) {
		return "camera " + key;
	}

	private void set(String variable, boolean value, String reason) {
		try {
			registry.setWithNote(variable, Boolean.toString(value), ChangeSource.CAMERA, reason);
		}
		catch (RuntimeException e) {
			log.warn("Could not set camera variable '{}' to {}: {}", variable, value, e.getMessage());
		}
	}

	/** Raises a number variable by one; an empty value counts as 0. */
	private void count(String variable) {
		try {
			String current = registry.get(variable).map(v -> v.value().value()).orElse(null);
			BigDecimal next = (current == null || current.isBlank() ? BigDecimal.ZERO : new BigDecimal(current))
				.add(BigDecimal.ONE);
			registry.set(variable, next.toPlainString(), ChangeSource.CAMERA);
		}
		catch (RuntimeException e) {
			log.warn("Could not raise camera counter '{}': {}", variable, e.getMessage());
		}
	}

	private void remember(CameraEvent event) {
		recent.addFirst(event);
		while (recent.size() > RECENT_EVENTS) {
			recent.removeLast();
		}
	}

	// --- for the admin page --------------------------------------------------------------------

	/** The pairs active right now. */
	public synchronized List<ActiveHold> active() {
		List<ActiveHold> result = new ArrayList<>();
		for (HoldTimers.Active a : timers.active()) {
			result.add(new ActiveHold(a.key().camera(), a.key().category(), activeVariables.get(a.key()), a.until()));
		}
		return result;
	}

	/** The last events since the start, newest first; kept in memory only. */
	public synchronized List<CameraEvent> recentEvents() {
		return List.copyOf(recent);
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
	}

}
