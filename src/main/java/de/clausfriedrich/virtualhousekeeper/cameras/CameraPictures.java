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
import java.util.TreeMap;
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
import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.phone.Pushover;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;

/**
 * Notices when the lens of a camera is covered or sprayed. Every {@link #INTERVAL} it fetches a small
 * still picture of each chosen camera and measures how much there is to see ({@link PictureMeasure}). The
 * values go to a log of their own, the pictures are not stored.
 * <p>
 * A message is sent only where the admin has entered a limit, separately for day and night, because no
 * limit fits all cameras. If the share of empty fields stays at or above it for {@link #WAIT}, the camera
 * counts as covered and its current picture goes to the phone. No picture never means "covered"; whether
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
	 */
	public record Checked(boolean https, String fingerprint, Integer dayLimit, Integer nightLimit) {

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

	private final EventLog events;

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
			EventLog events, SunTimesSource sun, Path dataDir, Clock clock, ZoneId zone, Consumer<String> valueLog) {
		this.cameras = cameras;
		this.address = address;
		this.source = source;
		this.phone = phone;
		this.events = events;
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
			PhoneMessages phone, EventLog events, SunTimesSource sun, Path dataDir, Clock clock, ZoneId zone) {
		return new CameraPictures(cameras,
				camera -> watch.settings().camera(camera).map(w -> w.address().ip()).orElse(null),
				config.enabled() ? new ReolinkPictures(config, clock) : null, phone, events, sun, dataDir, clock, zone,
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
		Integer limit = dark ? checked.nightLimit() : checked.dayLimit();
		if (limit == null) {
			// Without a limit nothing can be said; a report lasts until the next clear picture with one.
			p.overSince = null;
			p.clear = 0;
			return false;
		}
		if (m.empty() >= limit) {
			p.clear = 0;
			if (p.overSince == null) {
				p.overSince = now;
			}
			if (coveredSince.containsKey(camera) || Duration.between(p.overSince, now).compareTo(WAIT) < 0) {
				return false;
			}
			coveredSince.put(camera, p.overSince);
			store.saveState(coveredSince);
			return true;
		}
		p.overSince = null;
		if (coveredSince.containsKey(camera) && ++p.clear >= CLEAR_PICTURES) {
			Instant since = coveredSince.remove(camera);
			store.saveState(coveredSince);
			String after = "nach " + CameraWatch.length(Duration.between(since, now));
			event("uncovered", camera, after);
			report(now, "Kamera " + camera + " wieder freie Sicht " + after, null);
		}
		return false;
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
		events.write(Event.of(EventGroup.CAMERA, type).withBy("housekeeper").withCamera(camera, null).withNote(note));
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
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public void save(String camera, boolean https, Integer dayLimit, Integer nightLimit) {
		if (!cameras.settings().hasCamera(camera)) {
			throw new IllegalArgumentException("Unknown camera '" + camera + "'.");
		}
		Checked old = settings.get(camera);
		String fingerprint = !https ? null
				: old != null && old.fingerprint() != null ? old.fingerprint() : currentFingerprint(camera);
		put(camera, new Checked(https, fingerprint, dayLimit, nightLimit));
	}

	/** Accepts the certificate the camera shows now, e.g. after a firmware update. */
	public void trustCurrentCertificate(String camera) {
		Checked old = known(camera);
		put(camera, new Checked(true, currentFingerprint(camera), old.dayLimit(), old.nightLimit()));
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
		log.info("Camera pictures saved: {} camera(s).", changed.size());
	}

	private synchronized void camerasChanged(CameraSettings changed) {
		settings.keySet().stream().filter(camera -> !changed.hasCamera(camera)).toList().forEach(this::remove);
	}

	public synchronized List<CameraStatus> status() {
		return new TreeMap<>(settings).entrySet().stream().map(e -> {
			Progress p = progress.getOrDefault(e.getKey(), new Progress());
			return new CameraStatus(e.getKey(), e.getValue(), p.lastPicture, p.measure == null ? null : p.measure.empty(),
					p.measure == null ? null : p.measure.brightness(), p.dark, p.error, coveredSince.get(e.getKey()));
		}).toList();
	}

}
