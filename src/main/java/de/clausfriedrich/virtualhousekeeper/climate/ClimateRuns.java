package de.clausfriedrich.virtualhousekeeper.climate;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.triggers.ClimateSwitch;
import de.clausfriedrich.virtualhousekeeper.triggers.ClimateTarget;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;

/**
 * Carries out the runs of the air conditioners: on at the start of a trigger's window, at its end
 * either off or on in fan-only mode for the run-on time and then off.
 * <p>
 * The variable of a run follows the device and not the plan: it gets its value when Sensibo has
 * switched the device on, and its end value when the run-on starts or the device is off, also if a
 * user switched it off. While Sensibo is not reachable it stays as it is.
 * <p>
 * Changes by hand are respected: a device switched off by hand is not switched on again, and at the
 * end of the run-on a device that somebody has set to another mode is left alone.
 * <p>
 * A failed command is repeated. The runs are kept in {@value #FILE}, so that a device is switched
 * off even if the housekeeper is restarted in between. All commands are sent by one thread, never
 * with the lock held.
 */
public final class ClimateRuns implements ClimateSwitch, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(ClimateRuns.class);

	static final String FILE = "climate-runs.json";

	private static final int TICK_SECONDS = 10;

	/** After this many failures in a row the failure is reported. */
	static final int REPORT_AFTER = 3;

	static final Duration FIRST_RETRIES = Duration.ofSeconds(30);

	static final Duration RETRY = Duration.ofMinutes(2);

	/** After this time a device that cannot be switched off is given up. */
	static final Duration GIVE_UP = Duration.ofHours(12);

	/** A reading sooner after a command may still show the state before it. */
	static final Duration SETTLE = Duration.ofSeconds(30);

	/** How long after a restart a stored run waits for its window before it is ended. */
	static final Duration CLAIM = Duration.ofMinutes(2);

	/** How often the variable is written to the CCU again while it has its value. */
	static final Duration KEEP_ALIVE = Duration.ofMinutes(10);

	private enum Phase {
		/** Is to be switched on. */
		STARTING,
		/** Was switched on. */
		ON,
		/** The window is over; is to be switched to fan-only mode or off. */
		ENDING,
		/** Runs in fan-only mode until {@code until}. */
		RUN_ON
	}

	/** Guarded by the lock of the {@link ClimateRuns}; {@code run} never changes. */
	private static final class State {

		final Run run;

		Phase phase;

		/** End of the run-on; for {@code ENDING} when the window ended. */
		Instant until;

		boolean variableOn;

		/** Whether a command to switch on was sent, successful or not. */
		boolean sent;

		int failures;

		Instant nextAttempt = Instant.MIN;

		Instant lastCommand = Instant.MIN;

		Instant lastWrite = Instant.MIN;

		/** Read from the file, and its window has not come up since. */
		boolean unclaimed;

		State(Run run, Phase phase) {
			this.run = run;
			this.phase = phase;
		}

	}

	private final DeviceControl control;

	private final ClimateService service;

	private final VariableRegistry registry;

	private final Path file;

	private final Clock clock;

	/** At most one run per device, key: device id. */
	private final Map<String, State> states = new LinkedHashMap<>();

	private final List<Consumer<Event>> listeners = new CopyOnWriteArrayList<>();

	private final Instant opened;

	private ScheduledExecutorService executor;

	/**
	 * Loads the stored runs.
	 *
	 * @throws IllegalStateException if the file exists but cannot be read
	 */
	ClimateRuns(DeviceControl control, ClimateService service, VariableRegistry registry, Path dataDir, Clock clock) {
		this.control = control;
		this.service = service;
		this.registry = registry;
		this.file = dataDir.resolve(FILE);
		this.clock = clock;
		this.opened = clock.instant();
		load();
	}

	public static ClimateRuns open(SensiboClient client, ClimateService service, VariableRegistry registry,
			Path dataDir, Clock clock) {
		return new ClimateRuns(client, service, registry, dataDir, clock);
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "climate-runs");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::safeTick, 0, TICK_SECONDS, TimeUnit.SECONDS);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	@Override
	public void addListener(Consumer<Event> listener) {
		listeners.add(listener);
	}

	@Override
	public synchronized boolean start(Run run) {
		String device = run.target().deviceId();
		State old = states.get(device);
		if (old != null && old.run.equals(run) && (old.phase == Phase.STARTING || old.phase == Phase.ON)) {
			old.unclaimed = false;
			return old.phase == Phase.ON;
		}
		State state = new State(run, Phase.STARTING);
		if (old != null) {
			// The old run may have left the device on, so the end of this one must switch it off.
			state.sent = old.sent;
			if (old.variableOn && old.run.holder().equals(run.holder()) && Objects.equals(old.run.variable(), run.variable())
					&& Objects.equals(old.run.value(), run.value())) {
				state.variableOn = true;
				state.lastWrite = old.lastWrite;
			}
			else {
				variable(old, false);
			}
			if (!old.run.holder().equals(run.holder())) {
				log.info("Air conditioner '{}': trigger '{}' takes over from '{}'.", run.target().room(),
						run.triggerName(), old.run.triggerName());
			}
		}
		states.put(device, state);
		save();
		wake();
		return false;
	}

	@Override
	public synchronized void end(String holder) {
		for (State s : List.copyOf(states.values())) {
			if (s.run.holder().equals(holder) && (s.phase == Phase.STARTING || s.phase == Phase.ON)) {
				ending(s);
			}
		}
		save();
		wake();
	}

	private void ending(State s) {
		if (s.phase == Phase.STARTING && !s.sent) {
			variable(s, false);
			states.remove(s.run.target().deviceId());
			return;
		}
		s.phase = Phase.ENDING;
		s.until = clock.instant();
		s.failures = 0;
		s.nextAttempt = Instant.MIN;
	}

	private void wake() {
		if (executor != null) {
			executor.execute(this::safeTick);
		}
	}

	private void safeTick() {
		try {
			tick();
		}
		catch (RuntimeException e) {
			log.error("Error while switching the air conditioners", e);
		}
	}

	/** Sends what is due and lets the variables follow. Runs in one thread only. */
	void tick() {
		Instant now = clock.instant();
		List<State> due = new ArrayList<>();
		synchronized (this) {
			boolean changed = false;
			for (State s : List.copyOf(states.values())) {
				if (s.unclaimed && !now.isBefore(opened.plus(CLAIM))) {
					s.unclaimed = false;
					if (s.phase == Phase.STARTING || s.phase == Phase.ON) {
						log.info("Air conditioner '{}': the window of trigger '{}' ended while the housekeeper was off.",
								s.run.target().room(), s.run.triggerName());
						ending(s);
						changed = true;
					}
				}
				boolean open = s.phase == Phase.STARTING && !s.unclaimed || s.phase == Phase.ENDING
						|| s.phase == Phase.RUN_ON && !s.until.isAfter(now);
				if (open && !s.nextAttempt.isAfter(now)) {
					due.add(s);
				}
				else if (s.phase == Phase.ON) {
					changed |= follow(s, now);
				}
			}
			if (changed) {
				save();
			}
		}
		for (State s : due) {
			attempt(s);
		}
	}

	/** Brings the variable in step with the last reading, if that is newer than the last command. */
	private boolean follow(State s, Instant now) {
		ClimateService.Status status = service.status();
		if (status.lastSuccess() != null && !status.lastSuccess().isBefore(s.lastCommand.plus(SETTLE))) {
			AirConditioner device = status.devices()
				.stream()
				.filter(d -> d.id().equals(s.run.target().deviceId()) && d.online() && d.on() != null)
				.findFirst()
				.orElse(null);
			if (device != null) {
				boolean running = device.on()
						&& (!ClimateTarget.FAN.equals(device.mode()) || s.run.target().fanOnly());
				if (running != s.variableOn && s.run.variable() != null) {
					log.info("Air conditioner '{}' was switched by hand: {}.", device.name(),
							running ? "running" : "not running");
					variable(s, running);
					return true;
				}
			}
		}
		if (s.variableOn && !s.lastWrite.plus(KEEP_ALIVE).isAfter(now) && s.run.variable() != null
				&& registry.get(s.run.variable()).map(v -> s.run.value().equals(v.value().value())).orElse(false)) {
			registry.refresh(s.run.variable());
			s.lastWrite = now;
		}
		return false;
	}

	/** One command, sent without the lock. If the run was changed meanwhile, its result does not count. */
	private void attempt(State s) {
		Phase phase;
		synchronized (this) {
			if (states.get(s.run.target().deviceId()) != s) {
				return;
			}
			phase = s.phase;
			if (phase == Phase.STARTING) {
				s.sent = true;
				save();
			}
		}
		ClimateTarget target = s.run.target();
		// If the device does not accept the fan-only mode, it is switched off instead
		boolean fan = phase == Phase.ENDING && target.runOnMinutes() > 0 && s.failures < REPORT_AFTER;
		Event event;
		try {
			AirConditioner device = control.read(target.deviceId());
			boolean sent = true;
			String how = "off";
			if (!device.online()) {
				throw new SensiboException("the device is offline");
			}
			if (phase == Phase.STARTING) {
				control.send(device, true, target.mode(), target.temperature(), target.fanLevel());
			}
			else if (Boolean.FALSE.equals(device.on())) {
				sent = false;
				how = "was already off";
			}
			else if (phase == Phase.RUN_ON && device.mode() != null && !ClimateTarget.FAN.equals(device.mode())) {
				sent = false;
				how = "left on, because it was set to " + device.mode() + " by hand";
			}
			else if (fan) {
				control.send(device, true, ClimateTarget.FAN, null, fanLevel(device));
			}
			else {
				control.send(device, false, null, null, null);
			}
			event = succeeded(s, phase, fan && sent, how);
			if (sent) {
				service.refreshAt(clock.instant().plus(SETTLE));
			}
		}
		catch (RuntimeException e) {
			event = failed(s, phase, e);
		}
		if (event != null) {
			for (Consumer<Event> listener : listeners) {
				listener.accept(event);
			}
		}
	}

	private synchronized Event succeeded(State s, Phase phase, boolean runOn, String how) {
		if (states.get(s.run.target().deviceId()) != s) {
			return null;
		}
		Instant now = clock.instant();
		s.lastCommand = now;
		s.failures = 0;
		s.nextAttempt = Instant.MIN;
		Event event;
		if (phase == Phase.STARTING) {
			// The end may have come while the command was on its way; it follows with the next tick.
			if (s.phase != Phase.STARTING) {
				return null;
			}
			s.phase = Phase.ON;
			variable(s, true);
			event = new Event(s.run, Kind.STARTED, "ok");
		}
		else if (runOn) {
			s.phase = Phase.RUN_ON;
			s.until = now.plus(Duration.ofMinutes(s.run.target().runOnMinutes()));
			variable(s, false);
			event = new Event(s.run, Kind.RUN_ON, "ok");
		}
		else {
			variable(s, false);
			states.remove(s.run.target().deviceId());
			event = new Event(s.run, Kind.ENDED, how);
		}
		log.info("Air conditioner '{}' (trigger '{}'): {}", s.run.target().room(), s.run.triggerName(),
				switch (event.kind()) {
					case STARTED -> "on, " + s.run.target().describeSettings();
					case RUN_ON -> "runs on in fan-only mode until " + s.until;
					default -> how;
				});
		save();
		return event;
	}

	private synchronized Event failed(State s, Phase phase, RuntimeException e) {
		if (states.get(s.run.target().deviceId()) != s || s.phase != phase) {
			return null;
		}
		String message = e instanceof SensiboException ? e.getMessage() : e.getClass().getSimpleName();
		Instant now = clock.instant();
		s.failures++;
		Duration wait = s.failures < REPORT_AFTER ? FIRST_RETRIES : RETRY;
		if (e instanceof SensiboException x && x.retryAfter() != null && x.retryAfter().compareTo(wait) > 0) {
			wait = x.retryAfter();
		}
		s.nextAttempt = now.plus(wait);
		log.warn("Air conditioner '{}' (trigger '{}') could not be switched {}: {}", s.run.target().room(),
				s.run.triggerName(), phase == Phase.STARTING ? "on" : "off", message);
		if (phase != Phase.STARTING && now.isAfter(s.until.plus(GIVE_UP))) {
			variable(s, false);
			states.remove(s.run.target().deviceId());
			save();
			return new Event(s.run, Kind.END_FAILED, message + "; given up");
		}
		return s.failures == REPORT_AFTER
				? new Event(s.run, phase == Phase.STARTING ? Kind.START_FAILED : Kind.END_FAILED, message) : null;
	}

	/** The fan level for the run-on: as it is, if the device offers it in fan-only mode. */
	private static String fanLevel(AirConditioner device) {
		SensiboDevice.Mode mode = device.device().modes().get(ClimateTarget.FAN);
		if (mode == null || mode.fanLevels().isEmpty() || mode.fanLevels().contains(device.fanLevel())) {
			return null;
		}
		return mode.fanLevels().contains("auto") ? "auto" : mode.fanLevels().getFirst();
	}

	/** Sets the variable of the run to its value or end value, with the shared hold rule. */
	private void variable(State s, boolean on) {
		Run run = s.run;
		if (run.variable() == null || s.variableOn == on && !on) {
			return;
		}
		s.variableOn = on;
		try {
			if (on) {
				registry.holds().hold(run.variable(), run.holder());
				registry.setAndResend(run.variable(), run.value(), ChangeSource.TRIGGER, run.triggerName());
				s.lastWrite = clock.instant();
			}
			else if (registry.holds().release(run.variable(), run.holder())) {
				registry.set(run.variable(), run.endValue(), ChangeSource.TRIGGER, run.triggerName());
			}
		}
		catch (RuntimeException e) {
			log.warn("Trigger '{}' could not set '{}': {}", run.triggerName(), run.variable(), e.getMessage());
		}
	}

	private void save() {
		List<Map<String, Object>> list = new ArrayList<>();
		for (State s : states.values()) {
			Map<String, Object> m = new LinkedHashMap<>();
			ClimateTarget t = s.run.target();
			m.put("holder", s.run.holder());
			m.put("triggerId", s.run.triggerId());
			m.put("triggerName", s.run.triggerName());
			m.put("notifyPhone", s.run.notifyPhone());
			m.put("deviceId", t.deviceId());
			m.put("room", t.room());
			m.put("mode", t.mode());
			m.put("temperature", t.temperature() == null ? null : t.temperature().toPlainString());
			m.put("fanLevel", t.fanLevel());
			m.put("runOnMinutes", t.runOnMinutes());
			m.put("variable", s.run.variable());
			m.put("value", s.run.value());
			m.put("endValue", s.run.endValue());
			m.put("phase", s.phase.name());
			m.put("until", s.until == null ? null : s.until.toString());
			m.put("variableOn", s.variableOn);
			m.put("sent", s.sent);
			list.add(m);
		}
		try {
			JsonFiles.write(file, Map.of("runs", list));
		}
		catch (RuntimeException e) {
			// The device must be switched all the same.
			log.error("The runs of the air conditioners cannot be saved: {}", e.getMessage());
		}
	}

	private void load() {
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null || !(root.get("runs") instanceof List<?> list)) {
			return;
		}
		for (Object entry : list) {
			@SuppressWarnings("unchecked")
			Map<String, Object> m = (Map<String, Object>) entry;
			String temperature = JsonFiles.string(m, "temperature", file);
			ClimateTarget target = new ClimateTarget(JsonFiles.string(m, "deviceId", file),
					JsonFiles.string(m, "room", file), JsonFiles.string(m, "mode", file),
					temperature == null ? null : new BigDecimal(temperature), JsonFiles.string(m, "fanLevel", file),
					JsonFiles.integer(m, "runOnMinutes", file));
			Run run = new Run(JsonFiles.string(m, "holder", file), JsonFiles.string(m, "triggerId", file),
					JsonFiles.string(m, "triggerName", file), JsonFiles.bool(m, "notifyPhone", false, file), target,
					JsonFiles.string(m, "variable", file), JsonFiles.string(m, "value", file),
					JsonFiles.string(m, "endValue", file));
			State s = new State(run, Phase.valueOf(JsonFiles.string(m, "phase", file)));
			String until = JsonFiles.string(m, "until", file);
			s.until = until == null ? null : Instant.parse(until);
			s.variableOn = JsonFiles.bool(m, "variableOn", false, file);
			s.sent = JsonFiles.bool(m, "sent", false, file);
			s.unclaimed = true;
			if (s.variableOn && run.variable() != null) {
				registry.holds().hold(run.variable(), run.holder());
			}
			states.put(target.deviceId(), s);
		}
	}

}
