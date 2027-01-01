package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatchSettings.Watched;
import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.presence.ConnectedDevices;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;

/**
 * Notices when a camera is gone: cable pulled, no power, broken. Every {@link #INTERVAL} it asks each
 * watched camera directly ({@link Probe}). Only that answer decides. The Omada controller adds whether
 * it still sees the camera, because it can report wired devices late or wrongly.
 * <p>
 * A camera that gave no answer for the waiting time counts as an outage: one message to the phone, an
 * entry in the event log, and the optional variable becomes true. When it answers again, the same in
 * reverse. Cameras that go together are reported together. The state survives a restart, so that
 * nothing is reported twice.
 * <p>
 * A covered or turned camera still answers and is not noticed.
 */
public final class CameraWatch implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CameraWatch.class);

	static final Duration INTERVAL = Duration.ofMinutes(1);

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	/** The controller may be away this long, e.g. for a backup, before that is reported. */
	static final Duration OMADA_WAIT = Duration.ofMinutes(10);

	/** Cameras gone almost as long as the first one are reported with it. */
	private static final Duration TOGETHER = Duration.ofSeconds(90);

	/** Asks a camera whether it is there. */
	@FunctionalInterface
	interface Probe {

		boolean answers(CameraWatchSettings.Address address);

	}

	/** What the Omada controller says about a camera. */
	public enum Omada {
		CONNECTED, DISCONNECTED, NOT_READABLE,
		/** No MAC address entered, or no controller configured. */
		UNUSED
	}

	/**
	 * One camera for the admin page.
	 *
	 * @param offline      an outage was reported and lasts
	 * @param missingSince first check without an answer, {@code null} while it answers
	 * @param everSeen     whether it has ever answered at this address
	 */
	public record CameraStatus(Watched watched, boolean offline, Instant missingSince, Instant lastSeen,
			boolean everSeen, Omada omada) {
	}

	/**
	 * @param omadaUsed  whether a camera is compared with the Omada controller
	 * @param omadaError why it cannot be read, {@code null} if fine
	 */
	public record Status(Instant lastCheck, List<CameraStatus> cameras, boolean omadaUsed, String omadaError,
			boolean phoneConfigured) {

		public long offline() {
			return cameras.stream().filter(CameraStatus::offline).count();
		}

	}

	private final CameraRepository cameras;

	private final VariableRegistry registry;

	private final Probe probe;

	private final ConnectedDevices devices;

	private final PhoneMessages phone;

	private final CameraWatchStore store;

	private final Clock clock;

	private final ZoneId zone;

	private volatile CameraWatchSettings settings;

	/** Reported outages with their begin. */
	private final Map<String, Instant> offlineSince = new TreeMap<>();

	private final Set<String> seen = new TreeSet<>();

	/** First check without an answer, also for reported outages. */
	private final Map<String, Instant> missingSince = new TreeMap<>();

	private final Map<String, Instant> lastSeen = new TreeMap<>();

	private final Map<String, Omada> omada = new TreeMap<>();

	private Instant omadaMissingSince;

	/** Begin of the outage of the controller that was reported, {@code null} without one. */
	private Instant omadaReported;

	private String omadaError;

	private Instant lastCheck;

	private ScheduledExecutorService executor;

	CameraWatch(CameraRepository cameras, VariableRegistry registry, Probe probe, ConnectedDevices devices,
			PhoneMessages phone, Path dataDir, Clock clock, ZoneId zone) {
		this.cameras = cameras;
		this.registry = registry;
		this.probe = probe;
		this.devices = devices;
		this.phone = phone;
		this.store = new CameraWatchStore(dataDir);
		this.clock = clock;
		this.zone = zone;
		this.settings = store.loadSettings();
		CameraWatchStore.State state = store.loadState();
		state.offlineSince().forEach((camera, since) -> {
			if (settings.camera(camera).isPresent()) {
				offlineSince.put(camera, since);
				missingSince.put(camera, since);
			}
		});
		seen.addAll(state.seen());
		omadaReported = state.omadaReported();
		omadaMissingSince = omadaReported;
		cameras.addListener(this::camerasChanged);
	}

	/**
	 * Loads the settings; {@link #start()} begins the checks.
	 *
	 * @param devices {@code null} if the Omada controller is not configured; used from one thread
	 * @param phone   {@code null} if no messages can be sent
	 */
	public static CameraWatch open(CameraRepository cameras, VariableRegistry registry, ConnectedDevices devices,
			PhoneMessages phone, Path dataDir, Clock clock, ZoneId zone) {
		return new CameraWatch(cameras, registry, new TcpProbe(TIMEOUT), devices, phone, dataDir, clock, zone);
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "camera-watch");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::checkSafely, 0, INTERVAL.toSeconds(), TimeUnit.SECONDS);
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

	private void checkSafely() {
		try {
			check();
		}
		catch (RuntimeException e) {
			log.error("Error while watching the cameras", e);
		}
	}

	private synchronized void checkSoon() {
		if (executor != null) {
			try {
				executor.execute(this::checkSafely);
			}
			catch (RejectedExecutionException e) {
				// stopped
			}
		}
	}

	// --- check ---------------------------------------------------------------------------------------

	/** Asks all cameras and the controller, then reports what changed. The network is used without the lock. */
	void check() {
		CameraWatchSettings s = settings;
		if (s.cameras().isEmpty()) {
			return;
		}
		Map<String, Boolean> answers = new LinkedHashMap<>();
		for (Watched w : s.cameras()) {
			answers.put(w.camera(), probe.answers(w.address()));
		}
		Set<String> macs = null;
		String error = null;
		if (omadaUsed(s)) {
			try {
				macs = devices.macs();
			}
			catch (RuntimeException e) {
				error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			}
		}
		synchronized (this) {
			if (s != settings) {
				return;
			}
			Instant now = clock.instant();
			lastCheck = now;
			for (Watched w : s.cameras()) {
				omada.put(w.camera(), devices == null || w.mac() == null ? Omada.UNUSED
						: macs == null ? Omada.NOT_READABLE
								: macs.contains(w.mac()) ? Omada.CONNECTED : Omada.DISCONNECTED);
			}
			back(s, answers, now);
			gone(s, answers, now);
			controller(omadaUsed(s), error, now);
			setVariables(s);
			saveState();
		}
	}

	private boolean omadaUsed(CameraWatchSettings s) {
		return devices != null && s.cameras().stream().anyMatch(w -> w.mac() != null);
	}

	private void back(CameraWatchSettings s, Map<String, Boolean> answers, Instant now) {
		List<String> parts = new ArrayList<>();
		for (Watched w : s.cameras()) {
			String camera = w.camera();
			if (!answers.get(camera)) {
				continue;
			}
			seen.add(camera);
			lastSeen.put(camera, now);
			missingSince.remove(camera);
			Instant since = offlineSince.remove(camera);
			if (since != null) {
				String after = "nach " + length(Duration.between(since, now));
				parts.add("Kamera " + camera + " wieder erreichbar " + after);
				event("online", camera, after);
			}
		}
		report(parts, "; ", now);
	}

	private void gone(CameraWatchSettings s, Map<String, Boolean> answers, Instant now) {
		Duration wait = Duration.ofMinutes(s.waitMinutes());
		List<Watched> candidates = new ArrayList<>();
		boolean due = false;
		// Half the waiting time at most, so that a single failed check never counts.
		Duration together = TOGETHER.compareTo(wait.dividedBy(2)) < 0 ? TOGETHER : wait.dividedBy(2);
		for (Watched w : s.cameras()) {
			if (answers.get(w.camera())) {
				continue;
			}
			Instant since = missingSince.computeIfAbsent(w.camera(), c -> now);
			if (offlineSince.containsKey(w.camera())) {
				continue;
			}
			Duration missing = Duration.between(since, now);
			due |= missing.compareTo(wait) >= 0;
			if (missing.compareTo(wait.minus(together)) >= 0) {
				candidates.add(w);
			}
		}
		if (!due) {
			return;
		}
		List<String> parts = new ArrayList<>();
		for (Watched w : candidates) {
			String camera = w.camera();
			Instant since = missingSince.get(camera);
			offlineSince.put(camera, since);
			String text = seen.contains(camera) ? "nicht erreichbar seit " + time(since, now, zone) + omadaText(omada.get(camera))
					: "noch nie erreicht, bitte Adresse prüfen" + omadaText(omada.get(camera));
			parts.add("Kamera " + camera + " " + text);
			event("offline", camera, text);
		}
		if (s.cameras().size() > 1 && offlineSince.size() == s.cameras().size() && parts.size() > 1) {
			parts.add("Alle überwachten Kameras sind weg, vielleicht liegt es am Switch oder am Strom");
		}
		report(parts, "; ", now);
	}

	private static String omadaText(Omada state) {
		return switch (state) {
			case CONNECTED -> ", in Omada noch verbunden";
			case DISCONNECTED -> ", in Omada getrennt";
			case NOT_READABLE -> ", Omada nicht erreichbar";
			case UNUSED -> "";
		};
	}

	/** An outage of the controller is a message of its own, never "camera gone". */
	private void controller(boolean used, String error, Instant now) {
		if (error == null) {
			if (omadaError != null) {
				log.info("Omada controller readable again for the cameras.");
			}
			if (used && omadaReported != null) {
				report(List.of("Omada-Controller wieder erreichbar nach "
						+ length(Duration.between(omadaReported, now))), "", now);
			}
			omadaMissingSince = null;
			omadaReported = null;
		}
		else {
			if (!error.equals(omadaError)) {
				log.warn("Omada controller not readable, the cameras are only asked directly: {}", error);
			}
			if (omadaMissingSince == null) {
				omadaMissingSince = now;
			}
			if (omadaReported == null && !now.isBefore(omadaMissingSince.plus(OMADA_WAIT))) {
				omadaReported = omadaMissingSince;
				report(List.of("Omada-Controller nicht erreichbar seit " + time(omadaReported, now, zone)
						+ ", die Kameras werden weiter direkt geprüft"), "", now);
			}
		}
		omadaError = error;
	}

	private void report(List<String> parts, String separator, Instant now) {
		if (parts.isEmpty()) {
			return;
		}
		String text = String.join(separator, parts);
		log.warn("Camera monitoring: {}", text);
		if (phone != null) {
			phone.send(now, text);
		}
	}

	private void event(String type, String camera, String note) {
		registry.events().write(Event.of(EventGroup.CAMERA, type).withBy("housekeeper").withCamera(camera, null)
			.withNote(note));
	}

	/** A variable is true while one of its cameras is gone; before the first answer it stays as it is. */
	private void setVariables(CameraWatchSettings s) {
		Map<String, Boolean> values = new LinkedHashMap<>();
		for (Watched w : s.cameras()) {
			if (w.variable() == null) {
				continue;
			}
			Boolean value = offlineSince.containsKey(w.camera()) ? Boolean.TRUE
					: missingSince.containsKey(w.camera()) ? null : Boolean.FALSE;
			if (!values.containsKey(w.variable())) {
				values.put(w.variable(), value);
			}
			else if (Boolean.TRUE.equals(value) || value == null && !Boolean.TRUE.equals(values.get(w.variable()))) {
				values.put(w.variable(), value);
			}
		}
		values.forEach((variable, value) -> {
			if (value != null) {
				set(variable, value, value ? "camera monitoring: camera gone" : "camera monitoring: cameras answer");
			}
		});
	}

	private void set(String variable, boolean value, String note) {
		try {
			registry.setWithNote(variable, Boolean.toString(value), ChangeSource.CAMERA, note);
		}
		catch (RuntimeException e) {
			log.warn("Could not set camera variable '{}' to {}: {}", variable, value, e.getMessage());
		}
	}

	static String time(Instant t, Instant now, ZoneId zone) {
		boolean today = t.atZone(zone).toLocalDate().equals(now.atZone(zone).toLocalDate());
		return DateTimeFormatter.ofPattern(today ? "HH:mm" : "dd.MM. HH:mm").format(t.atZone(zone));
	}

	static String length(Duration d) {
		long minutes = Math.max(1, d.toMinutes());
		return minutes < 120 ? minutes + " min" : minutes / 60 + " h " + minutes % 60 + " min";
	}

	private void saveState() {
		store.saveState(new CameraWatchStore.State(Map.copyOf(offlineSince), List.copyOf(seen), omadaReported));
	}

	// --- settings ------------------------------------------------------------------------------------

	public CameraWatchSettings settings() {
		return settings;
	}

	/**
	 * Watches a camera, or changes how it is watched.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public void watch(Watched wanted) {
		if (!cameras.settings().hasCamera(wanted.camera())) {
			throw new IllegalArgumentException("Unknown camera '" + wanted.camera() + "'.");
		}
		if (wanted.variable() != null) {
			checkVariable(wanted.variable());
		}
		synchronized (this) {
			List<Watched> list = new ArrayList<>(settings.cameras());
			list.removeIf(w -> w.camera().equals(wanted.camera()));
			list.add(wanted);
			save(new CameraWatchSettings(settings.waitMinutes(), list));
		}
		checkSoon();
	}

	/** Ends the monitoring of a camera. */
	public synchronized void unwatch(String camera) {
		save(new CameraWatchSettings(settings.waitMinutes(),
				settings.cameras().stream().filter(w -> !w.camera().equals(camera)).toList()));
	}

	/** @throws IllegalArgumentException with a message for the admin */
	public synchronized void setWaitMinutes(int minutes) {
		save(new CameraWatchSettings(minutes, settings.cameras()));
	}

	private void checkVariable(String key) {
		String blocked = Variables.blockedTarget(key);
		if (blocked != null) {
			throw new IllegalArgumentException(blocked);
		}
		Variable v = registry.get(key)
			.orElseThrow(() -> new IllegalArgumentException("Unknown variable '" + key + "'."));
		if (!v.definition().writable() || v.definition().type() != VariableType.BOOLEAN) {
			throw new IllegalArgumentException("Variable '" + key + "' must be a writable boolean.");
		}
		if (cameras.settings().assignments().stream().anyMatch(a -> a.variable().equals(key))) {
			throw new IllegalArgumentException("Variable '" + key + "' is already set by detections of a camera.");
		}
	}

	private void save(CameraWatchSettings wanted) {
		wanted.validate();
		CameraWatchSettings old = settings;
		store.saveSettings(wanted);
		settings = wanted;
		for (Watched w : old.cameras()) {
			Watched now = wanted.camera(w.camera()).orElse(null);
			if (now == null || !now.address().equals(w.address())) {
				// Another address is another device: start anew.
				offlineSince.remove(w.camera());
				missingSince.remove(w.camera());
				lastSeen.remove(w.camera());
				seen.remove(w.camera());
				omada.remove(w.camera());
			}
			if (w.variable() != null && wanted.cameras().stream().noneMatch(x -> w.variable().equals(x.variable()))) {
				set(w.variable(), false, "camera monitoring: no longer used");
			}
		}
		saveState();
		log.info("Camera monitoring saved: {} camera(s), waiting time {} min.", wanted.cameras().size(),
				wanted.waitMinutes());
	}

	private synchronized void camerasChanged(CameraSettings changed) {
		for (Watched w : settings.cameras()) {
			if (!changed.hasCamera(w.camera())) {
				unwatch(w.camera());
			}
		}
	}

	public synchronized Status status() {
		CameraWatchSettings s = settings;
		return new Status(lastCheck, s.cameras()
			.stream()
			.map(w -> new CameraStatus(w, offlineSince.containsKey(w.camera()), missingSince.get(w.camera()),
					lastSeen.get(w.camera()), seen.contains(w.camera()), omada.getOrDefault(w.camera(), Omada.UNUSED)))
			.toList(), omadaUsed(s), omadaUsed(s) ? omadaError : null, phone != null);
	}

}
