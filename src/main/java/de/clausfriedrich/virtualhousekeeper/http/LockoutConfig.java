package de.clausfriedrich.virtualhousekeeper.http;

import java.time.Duration;
import java.util.Map;

/**
 * When an address is locked out of the MCP endpoint after wrong tokens, read from environment
 * variables:
 * <ul>
 * <li>{@code MCP_LOCKOUT_FAILURES}: wrong tokens that lock an address, default
 * {@value #DEFAULT_FAILURES}</li>
 * <li>{@code MCP_LOCKOUT_WINDOW_MINUTES}: within this many minutes, default
 * {@value #DEFAULT_WINDOW_MINUTES}</li>
 * <li>{@code MCP_LOCKOUT_MINUTES}: how long the address stays locked, default
 * {@value #DEFAULT_LOCK_MINUTES}</li>
 * </ul>
 */
public record LockoutConfig(int failures, Duration window, Duration lock) {

	public static final String ENV_FAILURES = "MCP_LOCKOUT_FAILURES";

	public static final String ENV_WINDOW_MINUTES = "MCP_LOCKOUT_WINDOW_MINUTES";

	public static final String ENV_LOCK_MINUTES = "MCP_LOCKOUT_MINUTES";

	public static final int DEFAULT_FAILURES = 10;

	public static final int DEFAULT_WINDOW_MINUTES = 10;

	public static final int DEFAULT_LOCK_MINUTES = 30;

	public static final LockoutConfig DEFAULT = new LockoutConfig(DEFAULT_FAILURES,
			Duration.ofMinutes(DEFAULT_WINDOW_MINUTES), Duration.ofMinutes(DEFAULT_LOCK_MINUTES));

	/** @throws IllegalArgumentException if a value is not a whole number in its range */
	public static LockoutConfig fromEnvironment(Map<String, String> env) {
		return new LockoutConfig(number(env, ENV_FAILURES, DEFAULT_FAILURES, 1000),
				Duration.ofMinutes(number(env, ENV_WINDOW_MINUTES, DEFAULT_WINDOW_MINUTES, 24 * 60)),
				Duration.ofMinutes(number(env, ENV_LOCK_MINUTES, DEFAULT_LOCK_MINUTES, 7 * 24 * 60)));
	}

	private static int number(Map<String, String> env, String name, int fallback, int max) {
		String v = env.get(name);
		if (v == null || v.isBlank()) {
			return fallback;
		}
		try {
			int n = Integer.parseInt(v.strip());
			if (n >= 1 && n <= max) {
				return n;
			}
		}
		catch (NumberFormatException e) {
			// below
		}
		throw new IllegalArgumentException(name + " must be a whole number from 1 to " + max + ", not '" + v.strip()
				+ "'.");
	}

	@Override
	public String toString() {
		return "lockout after " + failures + " wrong tokens in " + window.toMinutes() + " min for " + lock.toMinutes()
				+ " min";
	}

}
