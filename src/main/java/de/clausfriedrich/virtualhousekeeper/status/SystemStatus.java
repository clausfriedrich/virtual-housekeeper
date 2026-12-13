package de.clausfriedrich.virtualhousekeeper.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.webhook.WebhookActivity;

/**
 * Collects the state of the parts that can fail while the server itself still answers: CCU,
 * trigger scheduler, webhook endpoint and data directory. Each check gives {@code ok},
 * {@code warn} or {@code down}; the overall state is the worst of them. Shows no variable values,
 * addresses or camera names, only states and times.
 */
public final class SystemStatus {

	/** State of a check and of the whole. */
	public enum Level {
		OK, WARN, DOWN;

		/** Lower case, as shown in the JSON. */
		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/** Result of one check; {@code details} are shown as they are, times as {@link Instant}. */
	public record Check(String name, Level level, String message, Map<String, Object> details) {
	}

	/** Snapshot of all checks. */
	public record Report(Level level, String version, Instant startedAt, Instant time, List<Check> checks) {
	}

	/** How long the result of the write test of the data directory is reused. */
	static final Duration WRITE_TEST_INTERVAL = Duration.ofSeconds(30);

	private static final long MEGABYTE = 1024L * 1024L;

	private final Clock clock;

	private final String version;

	private final Instant startedAt;

	private final CcuStatus ccu;

	private final Supplier<Instant> lastTick;

	private final Supplier<? extends Collection<String>> ccuKeys;

	private final WebhookActivity webhook;

	private final Path dataDir;

	private final StatusThresholds thresholds;

	private final List<Supplier<Check>> extraChecks = new java.util.concurrent.CopyOnWriteArrayList<>();

	private Instant lastWriteTest;

	private String writeError;

	/**
	 * @param ccuKeys    keys of the variables sent to the CCU; those in state error make the CCU check warn
	 * @param lastTick   end of the last scheduler tick, {@code null} before the first
	 * @param webhook    {@code null} if the webhook endpoint is switched off
	 * @param dataDir    the data directory, checked for write access and free space
	 */
	public SystemStatus(Clock clock, String version, CcuStatus ccu, Supplier<? extends Collection<String>> ccuKeys,
			Supplier<Instant> lastTick, WebhookActivity webhook, Path dataDir, StatusThresholds thresholds) {
		this.clock = clock;
		this.version = version;
		this.startedAt = clock.instant();
		this.ccu = ccu;
		this.ccuKeys = ccuKeys;
		this.lastTick = lastTick;
		this.webhook = webhook;
		this.dataDir = dataDir;
		this.thresholds = thresholds;
	}

	/** Adds a check of another part, e.g. the calendar; it is run with every report. */
	public SystemStatus withCheck(Supplier<Check> check) {
		extraChecks.add(check);
		return this;
	}

	/** Runs all checks. */
	public Report report() {
		Instant now = clock.instant();
		List<Check> checks = new ArrayList<>();
		checks.add(scheduler(now));
		checks.add(ccu(now));
		checks.add(webhook(now));
		checks.add(dataDirectory(now));
		for (Supplier<Check> extra : extraChecks) {
			checks.add(extra.get());
		}
		Level level = checks.stream().map(Check::level).max(Comparator.naturalOrder()).orElse(Level.OK);
		return new Report(level, version, startedAt, now, List.copyOf(checks));
	}

	private Check scheduler(Instant now) {
		Instant tick = lastTick.get();
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("lastTick", tick);
		// Before the first tick the start of the server counts, so that a slow start is not an outage.
		Duration silent = Duration.between(tick == null ? startedAt : tick, now);
		if (exceeded(silent, thresholds.schedulerDownAfter())) {
			return new Check("scheduler", Level.DOWN, "no tick for " + seconds(silent), details);
		}
		return new Check("scheduler", Level.OK, tick == null ? "starting" : "running", details);
	}

	private Check ccu(Instant now) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", ccu.enabled());
		if (!ccu.enabled()) {
			return new Check("ccu", Level.OK, "not configured", details);
		}
		Instant lastContact = ccu.lastContact();
		details.put("reachable", ccu.reachable());
		details.put("lastContact", lastContact);
		long recentWarnings = thresholds.ccuWarningWindow() == null ? 0
				: ccu.warnings()
					.stream()
					.filter(w -> w.time().isAfter(now.minus(thresholds.ccuWarningWindow())))
					.count();
		details.put("recentWarnings", recentWarnings);
		long variablesInError = ccuKeys.get()
			.stream()
			.filter(key -> ccu.status(key).map(st -> st.state() == CcuSync.State.ERROR).orElse(false))
			.count();
		details.put("variablesInError", variablesInError);
		Duration silent = Duration.between(lastContact == null ? startedAt : lastContact, now);
		if (!ccu.reachable() && exceeded(silent, thresholds.ccuDownAfter())) {
			return new Check("ccu", Level.DOWN, "not reachable for " + seconds(silent), details);
		}
		if (!ccu.reachable() && exceeded(silent, thresholds.ccuWarnAfter())) {
			return new Check("ccu", Level.WARN, "not reachable for " + seconds(silent), details);
		}
		if (variablesInError > 0) {
			return new Check("ccu", Level.WARN, variablesInError + " variable(s) in error", details);
		}
		if (recentWarnings > 0) {
			return new Check("ccu", Level.WARN, recentWarnings + " warning(s) recently", details);
		}
		return new Check("ccu", Level.OK, ccu.reachable() ? "reachable" : "not reachable for " + seconds(silent), details);
	}

	private Check webhook(Instant now) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", webhook != null);
		if (webhook == null) {
			return new Check("webhook", Level.OK, "not configured", details);
		}
		Instant last = webhook.lastRequest();
		details.put("running", webhook.running());
		details.put("lastRequest", last);
		if (!webhook.running()) {
			return new Check("webhook", Level.DOWN, "server not running", details);
		}
		Duration quiet = Duration.between(last == null ? startedAt : last, now);
		if (exceeded(quiet, thresholds.webhookQuietAfter())) {
			return new Check("webhook", Level.WARN, "no camera request for " + seconds(quiet), details);
		}
		return new Check("webhook", Level.OK, "running", details);
	}

	private Check dataDirectory(Instant now) {
		Map<String, Object> details = new LinkedHashMap<>();
		String error = writeTest(now);
		details.put("writable", error == null);
		Long freeMegabytes = null;
		try {
			freeMegabytes = Files.getFileStore(dataDir).getUsableSpace() / MEGABYTE;
		}
		catch (IOException | RuntimeException e) {
			// shown as unknown
		}
		details.put("freeMegabytes", freeMegabytes);
		if (error != null) {
			return new Check("dataDirectory", Level.DOWN, "not writable: " + error, details);
		}
		if (freeMegabytes != null && freeMegabytes < thresholds.minFreeMegabytes()) {
			return new Check("dataDirectory", Level.WARN, "only " + freeMegabytes + " MB free", details);
		}
		return new Check("dataDirectory", Level.OK, "writable", details);
	}

	/**
	 * Writes and deletes a test file, at most every {@link #WRITE_TEST_INTERVAL}, so that frequent
	 * requests do not keep the disk busy.
	 *
	 * @return {@code null} if writing works, otherwise the error
	 */
	private synchronized String writeTest(Instant now) {
		if (lastWriteTest == null || !now.isBefore(lastWriteTest.plus(WRITE_TEST_INTERVAL))) {
			lastWriteTest = now;
			try {
				Path probe = Files.createTempFile(dataDir, ".status-test-", ".tmp");
				Files.delete(probe);
				writeError = null;
			}
			catch (IOException | RuntimeException e) {
				writeError = e.getClass().getSimpleName();
			}
		}
		return writeError;
	}

	private static boolean exceeded(Duration elapsed, Duration limit) {
		return limit != null && elapsed.compareTo(limit) > 0;
	}

	private static String seconds(Duration d) {
		long s = d.toSeconds();
		return s < 120 ? s + " s" : (s / 60) + " min";
	}

}
