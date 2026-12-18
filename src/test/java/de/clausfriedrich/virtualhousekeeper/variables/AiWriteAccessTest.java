package de.clausfriedrich.virtualhousekeeper.variables;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Write access of the AI: on for 24 hours, then off by itself. */
class AiWriteAccessTest {

	/** A clock that the test moves on. */
	private static final class MovingClock extends Clock {

		private Instant now = Instant.parse("2026-12-18T15:00:00Z");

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

	@TempDir
	Path dataDir;

	private final MovingClock clock = new MovingClock();

	private VariableRegistry open() {
		return VariableRegistry.open(dataDir, Variables.builtIn(), clock);
	}

	@Test
	void offByDefault() {
		VariableRegistry registry = open();
		registry.updateGlobal(new GlobalSettings(true, false, null));
		assertFalse(registry.aiMayWrite());
		assertNull(registry.aiWriteUntil());
	}

	@Test
	void endsByItselfAfter24Hours() {
		VariableRegistry registry = open();
		registry.updateGlobal(new GlobalSettings(true, false, null));

		Instant until = registry.grantAiWrite("admin");

		assertEquals(Instant.parse("2026-12-19T15:00:00Z"), until);
		assertTrue(registry.aiMayWrite());
		clock.now = clock.now.plus(Duration.ofHours(24)).minusSeconds(1);
		assertTrue(registry.aiMayWrite());
		clock.now = clock.now.plusSeconds(1);
		assertFalse(registry.aiMayWrite());
		assertNull(registry.aiWriteUntil());
	}

	@Test
	void grantingAgainStartsTheTimeAgain() {
		VariableRegistry registry = open();
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.grantAiWrite("admin");
		clock.now = clock.now.plus(Duration.ofHours(20));

		assertEquals(Instant.parse("2026-12-20T11:00:00Z"), registry.grantAiWrite("admin"));
	}

	@Test
	void switchingOffEndsItAtOnce() {
		VariableRegistry registry = open();
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.grantAiWrite("admin");

		registry.revokeAiWrite("admin");

		assertFalse(registry.aiMayWrite());
	}

	@Test
	void needsMcpAccess() {
		VariableRegistry registry = open();
		registry.grantAiWrite("admin");
		assertFalse(registry.aiMayWrite(), "MCP is off");
	}

	@Test
	void survivesARestartAndStillEnds() throws Exception {
		VariableRegistry registry = open();
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.grantAiWrite("admin");
		String json = Files.readString(dataDir.resolve(ConfigStore.CONFIG_FILE), StandardCharsets.UTF_8);
		assertTrue(json.replaceAll("\\s", "").contains("\"aiWriteUntil\":\"2026-12-19T15:00:00Z\""), json);

		VariableRegistry reopened = open();
		assertTrue(reopened.aiMayWrite());
		clock.now = clock.now.plus(Duration.ofHours(25));
		assertFalse(open().aiMayWrite());
	}

}
