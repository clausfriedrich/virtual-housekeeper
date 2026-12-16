package de.clausfriedrich.virtualhousekeeper.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;

class TokenLockoutTest {

	/** A clock the test moves forward. */
	private static final class TestClock extends Clock {

		Instant now = Instant.parse("2026-12-16T08:00:00Z");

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

	private final TestClock clock = new TestClock();

	private final TokenLockout lockout = new TokenLockout(LockoutConfig.DEFAULT, clock);

	@Test
	void locksAnAddressAfterTenWrongTokensWithinTenMinutes() {
		for (int i = 1; i < 10; i++) {
			assertFalse(lockout.failure("203.0.113.7"));
			clock.now = clock.now.plusSeconds(30);
		}
		assertNull(lockout.lockedFor("203.0.113.7"));
		assertTrue(lockout.failure("203.0.113.7"), "the tenth wrong token locks");
		assertEquals(Duration.ofMinutes(30), lockout.lockedFor("203.0.113.7"));
		assertNull(lockout.lockedFor("198.51.100.1"), "other addresses are not locked");

		clock.now = clock.now.plus(Duration.ofMinutes(29));
		assertEquals(Duration.ofMinutes(1), lockout.lockedFor("203.0.113.7"));
		clock.now = clock.now.plus(Duration.ofMinutes(1));
		assertNull(lockout.lockedFor("203.0.113.7"), "unlocked after 30 minutes");
		assertFalse(lockout.failure("203.0.113.7"), "counting starts again");
	}

	@Test
	void writesWrongTokensAndTheLockToTheEventLog() {
		List<String> lines = new ArrayList<>();
		TokenLockout logged = new TokenLockout(new LockoutConfig(2, Duration.ofMinutes(10), Duration.ofMinutes(30)),
				clock, new EventLog(clock, ZoneOffset.UTC, lines::add));
		logged.failure("203.0.113.7");
		logged.failure("203.0.113.7");
		assertEquals(3, lines.size(), lines.toString());
		assertTrue(lines.get(0).contains("\"type\":\"mcp_token_rejected\""), lines.get(0));
		assertTrue(lines.get(0).contains("\"group\":\"admin\""), lines.get(0));
		assertTrue(lines.get(0).contains("203.0.113.7, wrong or missing token 1 of 2 in 10 min"), lines.get(0));
		assertTrue(lines.get(2).contains("\"type\":\"mcp_locked\""), lines.get(2));
		assertTrue(lines.get(2).contains("203.0.113.7 locked for 30 min after 2 wrong tokens"), lines.get(2));
		logged.failure("203.0.113.7");
		assertEquals(3, lines.size(), "nothing more while locked");
	}

	@Test
	void failuresOutsideTheWindowDoNotCount() {
		for (int i = 0; i < 9; i++) {
			lockout.failure("203.0.113.7");
		}
		clock.now = clock.now.plus(Duration.ofMinutes(10));
		assertFalse(lockout.failure("203.0.113.7"), "the nine earlier ones are older than ten minutes");
		assertNull(lockout.lockedFor("203.0.113.7"));
	}

	@Test
	void aCorrectTokenClearsTheCountButNotALock() {
		for (int i = 0; i < 9; i++) {
			lockout.failure("a");
		}
		lockout.success("a");
		assertFalse(lockout.failure("a"));
		assertNull(lockout.lockedFor("a"));

		for (int i = 0; i < 10; i++) {
			lockout.failure("b");
		}
		lockout.success("b");
		assertEquals(Duration.ofMinutes(30), lockout.lockedFor("b"));
	}

	@Test
	void keepsTheNumberOfAddressesBounded() {
		for (int i = 0; i < TokenLockout.MAX_ADDRESSES + 50; i++) {
			lockout.failure("10.0." + (i / 256) + "." + (i % 256));
		}
		assertTrue(lockout.tracked() <= TokenLockout.MAX_ADDRESSES, Integer.toString(lockout.tracked()));
	}

	@Test
	void configFromTheEnvironment() {
		assertEquals(LockoutConfig.DEFAULT, LockoutConfig.fromEnvironment(Map.of()));
		LockoutConfig c = LockoutConfig.fromEnvironment(
				Map.of("MCP_LOCKOUT_FAILURES", "5", "MCP_LOCKOUT_WINDOW_MINUTES", "15", "MCP_LOCKOUT_MINUTES", "60"));
		assertEquals(5, c.failures());
		assertEquals(Duration.ofMinutes(15), c.window());
		assertEquals(Duration.ofMinutes(60), c.lock());
		assertThrows(IllegalArgumentException.class,
				() -> LockoutConfig.fromEnvironment(Map.of("MCP_LOCKOUT_FAILURES", "0")));
		assertThrows(IllegalArgumentException.class,
				() -> LockoutConfig.fromEnvironment(Map.of("MCP_LOCKOUT_MINUTES", "halbe Stunde")));
	}

	@Test
	void addressFromCloudflareHeaderOrConnection() {
		assertEquals("203.0.113.7", BearerTokenFilter.clientAddress(" 203.0.113.7 ", "172.18.0.5"));
		assertEquals("2001:db8::1", BearerTokenFilter.clientAddress("2001:db8::1", "172.18.0.5"));
		assertEquals("172.18.0.5", BearerTokenFilter.clientAddress(null, "172.18.0.5"));
		assertEquals("172.18.0.5", BearerTokenFilter.clientAddress("", "172.18.0.5"));
		assertEquals("172.18.0.5", BearerTokenFilter.clientAddress("<script>", "172.18.0.5"), "no address");
	}

}
