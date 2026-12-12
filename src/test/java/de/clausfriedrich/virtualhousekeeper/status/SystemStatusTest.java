package de.clausfriedrich.virtualhousekeeper.status;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.status.SystemStatus.Level;
import de.clausfriedrich.virtualhousekeeper.webhook.WebhookActivityAccess;

class SystemStatusTest {

	private static final Instant START = Instant.parse("2026-12-12T10:00:00Z");

	private static final StatusThresholds LIMITS = new StatusThresholds(Duration.ofSeconds(60),
			Duration.ofMinutes(5), Duration.ofMinutes(30), Duration.ofMinutes(15), Duration.ofHours(6), 1);

	@TempDir
	Path dataDir;

	private final MutableClock clock = new MutableClock(START);

	private Instant lastTick;

	private List<String> ccuKeys = List.of();

	private final FakeCcu ccu = new FakeCcu();

	private final WebhookActivityAccess webhook = WebhookActivityAccess.create();

	private SystemStatus status(StatusThresholds limits) {
		return new SystemStatus(clock, "1.0", ccu, () -> ccuKeys, () -> lastTick, webhook.activity(), dataDir, limits);
	}

	private static Map<String, Level> levels(SystemStatus.Report report) {
		Map<String, Level> levels = new java.util.LinkedHashMap<>();
		report.checks().forEach(c -> levels.put(c.name(), c.level()));
		return levels;
	}

	@Test
	void everythingFineIsOk() {
		SystemStatus status = status(LIMITS);
		webhook.running(true);
		clock.advance(Duration.ofSeconds(30));
		lastTick = clock.instant();
		ccu.lastContact = clock.instant();
		SystemStatus.Report report = status.report();
		assertEquals(Level.OK, report.level());
		assertEquals(Map.of("scheduler", Level.OK, "ccu", Level.OK, "webhook", Level.OK, "dataDirectory", Level.OK),
				levels(report));
		assertEquals(START, report.startedAt());
	}

	@Test
	void schedulerWithoutTickIsDownAfterLimit() {
		SystemStatus status = status(LIMITS);
		webhook.running(true);
		ccu.lastContact = START;
		clock.advance(Duration.ofSeconds(60));
		assertEquals(Level.OK, status.report().level(), "no tick yet, but within the limit after the start");
		clock.advance(Duration.ofSeconds(1));
		assertEquals(Level.DOWN, levels(status.report()).get("scheduler"));
		lastTick = clock.instant();
		assertEquals(Level.OK, levels(status.report()).get("scheduler"));
		clock.advance(Duration.ofSeconds(61));
		SystemStatus.Report report = status.report();
		assertEquals(Level.DOWN, levels(report).get("scheduler"));
		assertEquals(Level.DOWN, report.level());
	}

	@Test
	void unreachableCcuWarnsThenGoesDown() {
		SystemStatus status = status(LIMITS);
		webhook.running(true);
		lastTick = START;
		ccu.lastContact = START;
		ccu.reachable = false;
		clock.advance(Duration.ofMinutes(5));
		lastTick = clock.instant();
		assertEquals(Level.OK, levels(status.report()).get("ccu"));
		clock.advance(Duration.ofSeconds(1));
		lastTick = clock.instant();
		assertEquals(Level.WARN, levels(status.report()).get("ccu"));
		assertEquals(Level.WARN, status.report().level());
		clock.advance(Duration.ofMinutes(25));
		lastTick = clock.instant();
		assertEquals(Level.DOWN, levels(status.report()).get("ccu"));
	}

	@Test
	void ccuWithoutDownLimitOnlyWarns() {
		SystemStatus status = status(new StatusThresholds(Duration.ofSeconds(60), Duration.ofMinutes(5), null,
				Duration.ofMinutes(15), null, 1));
		ccu.reachable = false;
		clock.advance(Duration.ofHours(10));
		lastTick = clock.instant();
		assertEquals(Level.WARN, levels(status.report()).get("ccu"));
	}

	@Test
	void recentCcuWarningWarnsOldOneDoesNot() {
		SystemStatus status = status(LIMITS);
		webhook.running(true);
		clock.advance(Duration.ofMinutes(20));
		lastTick = clock.instant();
		ccu.lastContact = clock.instant();
		ccu.warnings.add(new CcuSync.Warning(clock.instant().minus(Duration.ofMinutes(16)), "a", "old"));
		assertEquals(Level.OK, levels(status.report()).get("ccu"));
		ccu.warnings.addFirst(new CcuSync.Warning(clock.instant().minus(Duration.ofMinutes(1)), "a", "new"));
		assertEquals(Level.WARN, levels(status.report()).get("ccu"));
	}

	@Test
	void ccuVariableInErrorWarns() {
		SystemStatus status = status(LIMITS);
		webhook.running(true);
		lastTick = START;
		ccu.lastContact = START;
		ccuKeys = List.of("a", "b");
		ccu.states.put("a", CcuSync.State.SYNCHRONIZED);
		assertEquals(Level.OK, levels(status.report()).get("ccu"));
		ccu.states.put("b", CcuSync.State.ERROR);
		SystemStatus.Check check = status.report().checks().stream().filter(c -> c.name().equals("ccu"))
			.findFirst().orElseThrow();
		assertEquals(Level.WARN, check.level());
		assertEquals(1L, check.details().get("variablesInError"));
		ccu.states.put("c", CcuSync.State.ERROR);
		assertEquals(1L, status.report().checks().get(1).details().get("variablesInError"),
				"only variables sent to the CCU count");
	}

	@Test
	void ccuNotConfiguredIsOk() {
		ccu.enabled = false;
		lastTick = START;
		assertEquals(Level.OK, levels(status(LIMITS).report()).get("ccu"));
	}

	@Test
	void webhookStoppedIsDownQuietWarns() {
		SystemStatus status = status(LIMITS);
		lastTick = START;
		ccu.lastContact = START;
		assertEquals(Level.DOWN, levels(status.report()).get("webhook"));
		webhook.running(true);
		webhook.requestReceived(START);
		clock.advance(Duration.ofHours(6));
		lastTick = clock.instant();
		ccu.lastContact = clock.instant();
		assertEquals(Level.OK, levels(status.report()).get("webhook"));
		clock.advance(Duration.ofSeconds(1));
		lastTick = clock.instant();
		ccu.lastContact = clock.instant();
		assertEquals(Level.WARN, levels(status.report()).get("webhook"));
	}

	@Test
	void webhookNotConfiguredIsOk() {
		lastTick = START;
		ccu.lastContact = START;
		SystemStatus status = new SystemStatus(clock, "1.0", ccu, () -> ccuKeys, () -> lastTick, null, dataDir, LIMITS);
		assertEquals(Level.OK, levels(status.report()).get("webhook"));
	}

	@Test
	void missingDataDirectoryIsDown() throws Exception {
		Path gone = dataDir.resolve("gone");
		lastTick = START;
		ccu.lastContact = START;
		webhook.running(true);
		SystemStatus status = new SystemStatus(clock, "1.0", ccu, () -> ccuKeys, () -> lastTick, webhook.activity(), gone, LIMITS);
		assertEquals(Level.DOWN, levels(status.report()).get("dataDirectory"));
		Files.createDirectories(gone);
		assertEquals(Level.DOWN, levels(status.report()).get("dataDirectory"), "result reused for a while");
		clock.advance(SystemStatus.WRITE_TEST_INTERVAL);
		lastTick = clock.instant();
		ccu.lastContact = clock.instant();
		assertEquals(Level.OK, levels(status.report()).get("dataDirectory"));
	}

	@Test
	void littleFreeSpaceWarns() {
		lastTick = START;
		ccu.lastContact = START;
		webhook.running(true);
		SystemStatus status = status(new StatusThresholds(Duration.ofSeconds(60), null, null, null, null,
				Long.MAX_VALUE));
		assertEquals(Level.WARN, levels(status.report()).get("dataDirectory"));
	}

	private static final class FakeCcu implements CcuStatus {

		boolean enabled = true;

		boolean reachable = true;

		Instant lastContact;

		final List<CcuSync.Warning> warnings = new ArrayList<>();

		final Map<String, CcuSync.State> states = new java.util.HashMap<>();

		@Override
		public boolean enabled() {
			return enabled;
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
		public Optional<CcuSync.Status> status(String key) {
			return Optional.ofNullable(states.get(key)).map(st -> new CcuSync.Status(st, "", START));
		}

		@Override
		public List<CcuSync.Warning> warnings() {
			return List.copyOf(warnings);
		}

	}

	private static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration d) {
			now = now.plus(d);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

}
