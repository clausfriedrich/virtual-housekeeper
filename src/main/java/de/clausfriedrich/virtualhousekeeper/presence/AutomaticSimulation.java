package de.clausfriedrich.virtualhousekeeper.presence;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableValue;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;

/**
 * Starts the presence simulation when nobody has been at home for a while and ends it as soon as
 * somebody is back. It follows the {@link PresenceService} and the cameras that hold
 * {@value PresenceService#TARGET}; off until the admin switches it on.
 * <ul>
 * <li>It needs phones <b>and</b> motion sensors, because either alone is wrong too often: phones leave the
 * WLAN while somebody is there, and nobody moves while sleeping.</li>
 * <li>It does not start while a source cannot be read, nor until the sources have been readable for as
 * long as it takes a phone to count as away.</li>
 * <li>Who set {@value Variables#PRESENCE_SIMULATION} last is stored with the variable. Only a simulation
 * with the source {@link ChangeSource#PRESENCE} belongs to the automatic and is ended by it. If the
 * calendar or the AI switches it on in the meantime, it becomes theirs (see {@link VariableRegistry}).</li>
 * <li>Switched off by hand while nobody is at home, it stays off until somebody has been back.</li>
 * </ul>
 * The start of the absence is stored, so a restart neither loses nor repeats the waiting time.
 */
public final class AutomaticSimulation {

	private static final Logger log = LoggerFactory.getLogger(AutomaticSimulation.class);

	static final String FILE = "automatic-simulation.json";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm");

	/** Shortest and longest waiting time in minutes. */
	static final int MIN_WAIT = 30;

	static final int MAX_WAIT = 72 * 60;

	/**
	 * @param waitMinutes how long nobody must have been at home
	 * @param notifyPhone whether start and end are reported to the phone
	 */
	public record Settings(boolean enabled, int waitMinutes, boolean notifyPhone) {

		public static final Settings DEFAULT = new Settings(false, 120, true);

		/** @throws IllegalArgumentException with a message for the admin */
		void validate() {
			if (waitMinutes < MIN_WAIT || waitMinutes > MAX_WAIT) {
				throw new IllegalArgumentException("The time until the simulation starts must be between 0.5 and "
						+ MAX_WAIT / 60 + " hours.");
			}
		}

	}

	public enum State {

		/** Switched off by the admin. */
		OFF,

		/** Phones or motion sensors are missing. */
		INCOMPLETE,

		/** The detection does not know yet whether somebody is at home. */
		UNKNOWN,

		/** Somebody is at home. */
		AT_HOME,

		/** Nobody is at home, the waiting time runs. */
		WAITING,

		/** Nobody is at home, but a source cannot be read. */
		UNREADABLE,

		/** Switched off by hand; off until somebody has been back. */
		SUPPRESSED,

		/** Running, started by the automatic. */
		RUNNING,

		/** Running, switched on by the calendar, the AI or in the CCU; the automatic leaves it alone. */
		RUNNING_OTHERWISE

	}

	/**
	 * @param awaySince since when nobody is at home, {@code null} if somebody is or it is not known
	 * @param startAt   when the simulation starts, only for {@link State#WAITING}
	 */
	public record Status(State state, Instant awaySince, Instant startAt) {
	}

	private final PresenceService presence;

	private final TriggerScheduler scheduler;

	private final VariableRegistry registry;

	private final PhoneMessages phone;

	private final Path file;

	private final Clock clock;

	private final ZoneId zone;

	private Settings settings;

	private Instant awaySince;

	/** Whether a camera said "at home" last; then the absence begins when it stops saying so. */
	private boolean camera;

	/** Since when all sources can be read without an outage, {@code null} while one cannot. */
	private Instant readableSince;

	/**
	 * Loads the stored settings. The presence detection calls it from then on.
	 *
	 * @param phone {@code null} if messages to the phone are not configured
	 * @throws IllegalStateException if the file exists but cannot be read
	 */
	public AutomaticSimulation(PresenceService presence, TriggerScheduler scheduler, VariableRegistry registry,
			PhoneMessages phone, Path dataDir, Clock clock, ZoneId zone) {
		this.presence = presence;
		this.scheduler = scheduler;
		this.registry = registry;
		this.phone = phone;
		this.file = dataDir.resolve(FILE);
		this.clock = clock;
		this.zone = zone;
		load();
		presence.useAutomatic(this);
	}

	public synchronized Settings settings() {
		return settings;
	}

	/** Whether messages can reach the phone at all. */
	public boolean phoneConfigured() {
		return phone != null;
	}

	/**
	 * Saves new settings and applies them at once. Switching the automatic off ends a simulation it
	 * started.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public synchronized void saveSettings(Settings wanted) {
		wanted.validate();
		Settings old = settings;
		settings = wanted;
		try {
			save();
		}
		catch (RuntimeException e) {
			settings = old;
			throw e;
		}
		log.info("Automatic simulation: {}", wanted);
		tick();
	}

	/** Follows the detection. Called after every query and every few seconds. */
	synchronized void tick() {
		Instant now = clock.instant();
		PresenceService.Status s = presence.status();
		follow(s, now);
		Status status = status(s, now);
		switch (status.state()) {
			case OFF, INCOMPLETE -> {
				// Nobody would notice the return any more, so nothing started by itself may go on.
				if (startedHere()) {
					scheduler.setSimulation(false, ChangeSource.PRESENCE, "automatic simulation switched off");
				}
			}
			case AT_HOME -> {
				if (startedHere()) {
					scheduler.endSimulationOnReturn("somebody is at home");
					report(now, "Anwesenheitssimulation beendet: jemand ist zu Hause");
				}
			}
			case WAITING -> {
				if (!now.isBefore(status.startAt())) {
					scheduler.setSimulation(true, ChangeSource.PRESENCE,
							"nobody at home since " + TIME.format(awaySince.atZone(zone)));
					report(now, "Anwesenheitssimulation automatisch gestartet");
				}
			}
			default -> {
				// nothing to do
			}
		}
	}

	public synchronized Status status() {
		return status(presence.status(), clock.instant());
	}

	/** Notes the begin of an absence and since when the sources can be read. */
	private void follow(PresenceService.Status s, Instant now) {
		if (!readable(s.phones()) || !readable(s.sensors())) {
			readableSince = null;
		}
		else if (readableSince == null) {
			readableSince = now;
		}
		Instant since = awaySince;
		boolean byCamera = camera;
		if (!s.otherHolders().isEmpty()) {
			since = null;
			byCamera = true;
		}
		else if (Boolean.FALSE.equals(s.atHome())) {
			if (since == null) {
				since = byCamera || s.since() == null ? now : s.since();
			}
			byCamera = false;
		}
		else {
			since = null;
			byCamera = false;
		}
		if (!Objects.equals(since, awaySince) || byCamera != camera) {
			awaySince = since;
			camera = byCamera;
			save();
		}
	}

	private static boolean readable(PresenceService.SourceStatus s) {
		return s.configured() && s.inUse() && s.error() == null && s.lastSuccess() != null;
	}

	private Status status(PresenceService.Status s, Instant now) {
		VariableValue simulation = simulation();
		boolean running = "true".equals(simulation.value());
		State state;
		if (!settings.enabled()) {
			state = State.OFF;
		}
		else if (!s.phones().inUse() || !s.sensors().inUse()) {
			state = State.INCOMPLETE;
		}
		else if (running && simulation.source() != ChangeSource.PRESENCE) {
			state = State.RUNNING_OTHERWISE;
		}
		else if (Boolean.TRUE.equals(s.atHome()) || !s.otherHolders().isEmpty()) {
			state = State.AT_HOME;
		}
		else if (running) {
			state = State.RUNNING;
		}
		else if (awaySince == null) {
			state = State.UNKNOWN;
		}
		else if (switchedOffByHand(simulation)) {
			state = State.SUPPRESSED;
		}
		else {
			state = readableSince == null ? State.UNREADABLE : State.WAITING;
		}
		return new Status(state, awaySince, state == State.WAITING ? startAt() : null);
	}

	/** After an outage a phone that is there again needs the chance to be seen first. */
	private Instant startAt() {
		Instant start = awaySince.plus(Duration.ofMinutes(settings.waitMinutes()));
		Instant seen = readableSince.plus(Duration.ofMinutes(presence.settings().phoneAwayMinutes()));
		return seen.isAfter(start) ? seen : start;
	}

	private boolean startedHere() {
		VariableValue v = simulation();
		return "true".equals(v.value()) && v.source() == ChangeSource.PRESENCE;
	}

	/** The end of a holiday in the calendar is no decision against the simulation. */
	private boolean switchedOffByHand(VariableValue v) {
		return v.changedAt() != null && !v.changedAt().isBefore(awaySince) && v.source() != ChangeSource.PRESENCE
				&& v.source() != ChangeSource.CALENDAR;
	}

	private VariableValue simulation() {
		return registry.get(Variables.PRESENCE_SIMULATION)
			.map(Variable::value)
			.orElse(new VariableValue(null, null, null));
	}

	private void report(Instant now, String text) {
		if (settings.notifyPhone() && phone != null) {
			phone.send(now, text);
		}
	}

	private void load() {
		Settings d = Settings.DEFAULT;
		settings = d;
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return;
		}
		Integer wait = JsonFiles.integer(root, "waitMinutes", file);
		settings = new Settings(JsonFiles.bool(root, "enabled", d.enabled(), file),
				wait == null ? d.waitMinutes() : wait, JsonFiles.bool(root, "notifyPhone", d.notifyPhone(), file));
		camera = JsonFiles.bool(root, "camera", false, file);
		try {
			settings.validate();
			String since = JsonFiles.string(root, "awaySince", file);
			awaySince = since == null ? null : Instant.parse(since);
		}
		catch (IllegalArgumentException | DateTimeParseException e) {
			throw new IllegalStateException(file + ": " + e.getMessage(), e);
		}
	}

	private void save() {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("enabled", settings.enabled());
		root.put("waitMinutes", settings.waitMinutes());
		root.put("notifyPhone", settings.notifyPhone());
		root.put("awaySince", awaySince == null ? null : awaySince.toString());
		root.put("camera", camera);
		JsonFiles.write(file, root);
	}

}
