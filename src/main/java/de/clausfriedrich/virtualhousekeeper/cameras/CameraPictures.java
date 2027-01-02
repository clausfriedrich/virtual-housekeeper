package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.cameras.PictureSource.Access;
import de.clausfriedrich.virtualhousekeeper.cameras.PictureSource.PictureException;
import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.phone.Pushover;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;

/**
 * Notices when the lens of a camera is covered or sprayed. Every {@link #INTERVAL} it fetches a small
 * still picture of each chosen camera and measures how much there is to see ({@link PictureMeasure}). The
 * values go to a log of their own, the pictures are not stored.
 * <p>
 * A message is sent only where the admin has entered a limit, separately for day and night, because no
 * limit fits all cameras. If the share of empty fields stays at or above it for {@link #WAIT}, the camera
 * counts as covered and its current picture goes to the phone. An optional variable is true as long as the
 * camera counts as covered, another one gets the measured share, with or without a limit. No picture never
 * means "covered" and leaves the variables as they are; whether
 * a camera is there at all is the task of {@link CameraWatch}, which also holds the address.
 */
public final class CameraPictures implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CameraPictures.class);

	/** Gets a line per measured picture, written to {@code logs/pictures-YYYY-MM-DD.log}. */
	private static final Logger values = LoggerFactory.getLogger("pictures");

	static final Duration INTERVAL = Duration.ofMinutes(1);

	static final Duration WAIT = Duration.ofMinutes(3);

	/** So many clear pictures in a row end a report. */
	private static final int CLEAR_PICTURES = 2;

	/**
	 * How a camera is checked.
	 *
	 * @param fingerprint certificate accepted over HTTPS
	 * @param dayLimit    share of empty fields in percent from which the lens counts as covered between
	 *                    sunrise and sunset; {@code null}: only measure
	 * @param nightLimit  the same between sunset and sunrise
	 * @param variable    boolean variable that is true while the lens is covered; {@code null} for none
	 * @param emptyVariable number variable that gets the share of empty fields of every picture; {@code null} for none
	 */
	public record Checked(boolean https, String fingerprint, Integer dayLimit, Integer nightLimit, String variable,
			String emptyVariable) {

		void validate() {
			for (Integer limit : new Integer[] { dayLimit, nightLimit }) {
				if (limit != null && (limit < 1 || limit > 100)) {
					throw new IllegalArgumentException("A limit must be between 1 and 100 percent, or empty.");
				}
			}
			if (https && fingerprint == null) {
				throw new IllegalArgumentException("The certificate of the camera is missing.");
			}
		}

	}

	/**
	 * One camera for the admin page; the measured values are {@code null} before the first picture.
	 *
	 * @param error why the last picture could not be fetched, {@code null} if fine
	 */
	public record CameraStatus(String camera, Checked checked, Instant lastPicture, Integer empty, Integer brightness,
			Boolean dark, String error, Instant coveredSince) {
	}

	private static final class Progress {

		Instant lastPicture;

		PictureMeasure measure;

		Boolean dark;

		String error;

		Instant overSince;

		int clear;

	}

	private final CameraRepository cameras;

	private final Function<String, String> address;

	private final PictureSource source;

	private final PhoneMessages phone;

	private final VariableRegistry registry;

	private final SunTimesSource sun;

	private final CameraPictureStore store;

	private final Clock clock;

	private final ZoneId zone;

	private final Consumer<String> valueLog;

	private volatile Map<String, Checked> settings;

	private final Map<String, Instant> coveredSince;

	private final Map<String, Progress> progress = new TreeMap<>();

	private ScheduledExecutorService executor;

	/** @param address IP address of a camera by its name, {@code null} if unknown */
	CameraPictures(CameraRepository cameras, Function<String, String> address, PictureSource source, PhoneMessages phone,
			VariableRegistry registry, SunTimesSource sun, Path dataDir, Clock clock, ZoneId zone, Consumer<String> valueLog) {
		this.cameras = cameras;
		this.address = address;
		this.source = source;
		this.phone = phone;
		this.registry = registry;
		this.sun = sun;
		this.store = new CameraPictureStore(dataDir);
		this.clock = clock;
		this.zone = zone;
		this.valueLog = valueLog;
		this.settings = Map.copyOf(store.loadSettings());
		this.coveredSince = store.loadState();
		coveredSince.keySet().retainAll(settings.keySet());
		cameras.addListener(this::camerasChanged);
	}

	/**
	 * Loads the settings; {@link #start()} begins the checks.
	 *
	 * @param watch knows the addresses of the cameras
	 * @param phone {@code null} if no messages can be sent
	 */
	public static CameraPictures open(CameraRepository cameras, CameraWatch watch, ReolinkConfig config,
			PhoneMessages phone, VariableRegistry registry, SunTimesSource sun, Path dataDir, Clock clock, ZoneId zone) {
		return new CameraPictures(cameras,
				camera -> watch.settings().camera(camera).map(w -> w.address().ip()).orElse(null),
				config.enabled() ? new ReolinkPictures(config, clock) : null, phone, registry, sun, dataDir, clock, zone,
				values::info);
	}

	/** Whether the login for the cameras is configured. */
	public boolean configured() {
		return source != null;
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "camera-pictures");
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
		if (e == null) {
			return;
		}
		e.shutdownNow();
		try {
			e.awaitTermination(2, TimeUnit.SECONDS);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return;
		}
		if (source != null) {
			source.close();
		}
	}

	private void checkSafely() {
		try {
			check();
		}
		catch (RuntimeException | LinkageError e) {
			log.error("Error while checking the pictures of the cameras", e);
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

	/** Fetches and measures a picture of every chosen camera. The network is used without the lock. */
	void check() {
		if (source == null) {
			return;
		}
		for (Map.Entry<String, Checked> e : new TreeMap<>(settings).entrySet()) {
			String camera = e.getKey();
			Checked checked = e.getValue();
			try {
				byte[] jpeg = source.picture(access(camera, checked), false);
				PictureMeasure measure = PictureMeasure.of(jpeg);
				if (measured(camera, checked, measure)) {
					covered(camera, checked, jpeg);
				}
			}
			catch (PictureException ex) {
				failed(camera, checked, ex.getMessage());
			}
		}
	}

	private Access access(String camera, Checked checked) {
		String ip = address.apply(camera);
		if (ip == null) {
			throw new PictureException("no IP address: enter it under Monitoring");
		}
		return new Access(ip, checked.https(), checked.fingerprint());
	}

	private synchronized void failed(String camera, Checked checked, String error) {
		if (!checked.equals(settings.get(camera))) {
			return;
		}
		Progress p = progress.computeIfAbsent(camera, c -> new Progress());
		if (!error.equals(p.error)) {
			log.warn("No picture of camera '{}': {}", camera, error);
		}
		p.error = error;
		// Only pictures count, not the time without them.
		p.overSince = null;
		p.clear = 0;
	}

	/** Takes over a measurement; {@code true} if the camera counts as covered from now on. */
	private synchronized boolean measured(String camera, Checked checked, PictureMeasure m) {
		if (!checked.equals(settings.get(camera))) {
			return false;
		}
		Instant now = clock.instant();
		boolean dark = SwitchTime.DARK.allows(now, zone, sun).orElse(false);
		Progress p = progress.computeIfAbsent(camera, c -> new Progress());
		if (p.error != null) {
			log.info("Pictures of camera '{}' again.", camera);
		}
		p.error = null;
		p.lastPicture = now;
		p.measure = m;
		p.dark = dark;
		valueLog.accept(String.format(Locale.ROOT, "%s camera=%s phase=%s empty=%d brightness=%d contrast=%.1f",
				DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(now.truncatedTo(ChronoUnit.SECONDS).atZone(zone)), camera,
				dark ? "night" : "day", m.empty(), m.brightness(), m.contrast()));
		if (checked.emptyVariable() != null) {
			try {
				registry.set(checked.emptyVariable(), Integer.toString(m.empty()), ChangeSource.MEASUREMENT);
			}
			catch (RuntimeException e) {
				log.warn("Could not set camera variable '{}' to {}: {}", checked.emptyVariable(), m.empty(), e.getMessage());
			}
		}
		Integer limit = dark ? checked.nightLimit() : checked.dayLimit();
		if (limit == null) {
			// Without a limit nothing can be said; a report and the variable last until the next clear picture with one.
			p.overSince = null;
			p.clear = 0;
			return false;
		}
		if (m.empty() >= limit) {
			p.clear = 0;
			if (p.overSince == null) {
				p.overSince = now;
			}
			boolean reported = coveredSince.containsKey(camera);
			if (!reported) {
				if (Duration.between(p.overSince, now).compareTo(WAIT) < 0) {
					return false;
				}
				coveredSince.put(camera, p.overSince);
				store.saveState(coveredSince);
			}
			setVariable(checked.variable());
			return !reported;
		}
		p.overSince = null;
		if (coveredSince.containsKey(camera) && ++p.clear >= CLEAR_PICTURES) {
			Instant since = coveredSince.remove(camera);
			store.saveState(coveredSince);
			String after = "nach " + CameraWatch.length(Duration.between(since, now));
			event("uncovered", camera, after);
			report(now, "Kamera " + camera + " wieder freie Sicht " + after, null);
		}
		setVariable(checked.variable());
		return false;
	}

	/** The variables that are true because a camera counts as covered. */
	private Set<String> coveredVariables() {
		Set<String> result = new TreeSet<>();
		settings.forEach((camera, c) -> {
			if (c.variable() != null && coveredSince.containsKey(camera)) {
				result.add(c.variable());
			}
		});
		return result;
	}

	/** True while one of the cameras with this variable counts as covered. */
	private void setVariable(String variable) {
		if (variable != null) {
			boolean covered = coveredVariables().contains(variable);
			set(variable, covered, covered ? "camera pictures: lens covered" : "camera pictures: clear view");
		}
	}

	private void set(String variable, boolean value, String note) {
		try {
			registry.setWithNote(variable, Boolean.toString(value), ChangeSource.CAMERA, note);
		}
		catch (RuntimeException e) {
			log.warn("Could not set camera variable '{}' to {}: {}", variable, value, e.getMessage());
		}
	}

	private void covered(String camera, Checked checked, byte[] small) {
		byte[] picture = small;
		try {
			byte[] large = source.picture(access(camera, checked), true);
			if (large.length <= Pushover.MAX_PICTURE) {
				picture = large;
			}
		}
		catch (PictureException e) {
			log.info("Large picture of camera '{}' not available, the small one is sent: {}", camera, e.getMessage());
		}
		Instant since;
		synchronized (this) {
			since = coveredSince.get(camera);
		}
		if (since == null) {
			return;
		}
		Instant now = clock.instant();
		String text = "vermutlich abgedeckt seit " + CameraWatch.time(since, now, zone);
		event("covered", camera, text);
		report(now, "Kamera " + camera + " " + text, picture);
	}

	private void report(Instant now, String text, byte[] picture) {
		log.warn("Camera pictures: {}", text);
		if (phone != null) {
			phone.send(now, text, picture);
		}
	}

	private void event(String type, String camera, String note) {
		registry.events().write(Event.of(EventGroup.CAMERA, type).withBy("housekeeper").withCamera(camera, null).withNote(note));
	}

	/**
	 * The current picture for the test message: the large one if it is small enough for the phone.
	 *
	 * @throws IllegalArgumentException with a message for the admin if there is none
	 */
	public byte[] currentPicture(String camera) {
		Checked checked = known(camera);
		try {
			Access access = access(camera, checked);
			byte[] large = source.picture(access, true);
			return large.length <= Pushover.MAX_PICTURE ? large : source.picture(access, false);
		}
		catch (PictureException e) {
			throw new IllegalArgumentException("No picture of camera '" + camera + "': " + e.getMessage() + ".");
		}
	}

	// --- settings ------------------------------------------------------------------------------------

	/**
	 * Checks the pictures of a camera, or changes how. With HTTPS the certificate the camera shows is
	 * stored the first time; a stored one stays until {@link #trustCurrentCertificate}.
	 *
	 * @param variable      true while the lens is covered, {@code null} for none
	 * @param emptyVariable gets the measured share of empty fields in percent, {@code null} for none
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public void save(String camera, boolean https, Integer dayLimit, Integer nightLimit, String variable,
			String emptyVariable) {
		if (!cameras.settings().hasCamera(camera)) {
			throw new IllegalArgumentException("Unknown camera '" + camera + "'.");
		}
		if (variable != null) {
			cameras.checkStateVariable(variable);
		}
		if (emptyVariable != null) {
			cameras.checkValueVariable(emptyVariable);
			if (settings.entrySet().stream().anyMatch(e -> !e.getKey().equals(camera)
					&& emptyVariable.equals(e.getValue().emptyVariable()))) {
				throw new IllegalArgumentException("Variable '" + emptyVariable + "' already takes the value of another camera.");
			}
		}
		Checked old = settings.get(camera);
		String fingerprint = !https ? null
				: old != null && old.fingerprint() != null ? old.fingerprint() : currentFingerprint(camera);
		put(camera, new Checked(https, fingerprint, dayLimit, nightLimit, variable, emptyVariable));
	}

	/** Accepts the certificate the camera shows now, e.g. after a firmware update. */
	public void trustCurrentCertificate(String camera) {
		Checked old = known(camera);
		put(camera, new Checked(true, currentFingerprint(camera), old.dayLimit(), old.nightLimit(), old.variable(),
				old.emptyVariable()));
	}

	private String currentFingerprint(String camera) {
		String ip = address.apply(camera);
		if (source == null || ip == null) {
			throw new IllegalArgumentException(source == null ? "The login for the cameras is not configured."
					: "Enter the IP address of camera '" + camera + "' under Monitoring first.");
		}
		try {
			return source.fingerprint(ip);
		}
		catch (PictureException e) {
			throw new IllegalArgumentException(e.getMessage() + ". Switch on HTTPS in the camera or choose HTTP.");
		}
	}

	private Checked known(String camera) {
		Checked checked = settings.get(camera);
		if (checked == null || source == null) {
			throw new IllegalArgumentException("The pictures of camera '" + camera + "' are not checked.");
		}
		return checked;
	}

	private void put(String camera, Checked checked) {
		checked.validate();
		synchronized (this) {
			Map<String, Checked> changed = new TreeMap<>(settings);
			changed.put(camera, checked);
			store(changed);
		}
		checkSoon();
	}

	/** Ends the check of a camera. */
	public synchronized void remove(String camera) {
		Map<String, Checked> changed = new TreeMap<>(settings);
		if (changed.remove(camera) != null) {
			store(changed);
		}
	}

	private void store(Map<String, Checked> changed) {
		store.saveSettings(changed);
		Set<String> before = coveredVariables();
		for (String camera : List.copyOf(progress.keySet())) {
			if (!Objects.equals(changed.get(camera), settings.get(camera))) {
				progress.remove(camera);
			}
		}
		settings = Map.copyOf(changed);
		// Without any limit no clear picture could end a report.
		if (coveredSince.keySet().removeIf(camera -> !changed.containsKey(camera)
				|| changed.get(camera).dayLimit() == null && changed.get(camera).nightLimit() == null)) {
			store.saveState(coveredSince);
		}
		Set<String> after = coveredVariables();
		after.forEach(this::setVariable);
		before.stream().filter(v -> !after.contains(v)).forEach(v -> set(v, false, "camera pictures: no longer checked"));
		log.info("Camera pictures saved: {} camera(s).", changed.size());
	}

	private synchronized void camerasChanged(CameraSettings changed) {
		settings.keySet().stream().filter(camera -> !changed.hasCamera(camera)).toList().forEach(this::remove);
	}

	/** Whether a camera sets this variable. */
	public boolean uses(String variable) {
		return settings.values().stream().anyMatch(c -> variable.equals(c.variable()) || variable.equals(c.emptyVariable()));
	}

	public synchronized List<CameraStatus> status() {
		return new TreeMap<>(settings).entrySet().stream().map(e -> {
			Progress p = progress.getOrDefault(e.getKey(), new Progress());
			return new CameraStatus(e.getKey(), e.getValue(), p.lastPicture, p.measure == null ? null : p.measure.empty(),
					p.measure == null ? null : p.measure.brightness(), p.dark, p.error, coveredSince.get(e.getKey()));
		}).toList();
	}

}
