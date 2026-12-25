package de.clausfriedrich.virtualhousekeeper.phone;

import java.util.Map;

/**
 * Messages to the phone over Pushover, read from environment variables:
 * <ul>
 * <li>{@code PUSHOVER_TOKEN}: API token of the application created at pushover.net</li>
 * <li>{@code PUSHOVER_USER}: user key (or group key) that receives the messages</li>
 * </ul>
 * Without both, no messages are sent.
 */
public record PushoverConfig(String token, String user) {

	public static final String ENV_TOKEN = "PUSHOVER_TOKEN";

	public static final String ENV_USER = "PUSHOVER_USER";

	/** @throws IllegalArgumentException if only one of the two values is set */
	public static PushoverConfig fromEnvironment(Map<String, String> env) {
		String token = blank(env.get(ENV_TOKEN));
		String user = blank(env.get(ENV_USER));
		if ((token == null) != (user == null)) {
			throw new IllegalArgumentException("Messages to the phone need both " + ENV_TOKEN + " and " + ENV_USER + ".");
		}
		return new PushoverConfig(token, user);
	}

	public boolean enabled() {
		return token != null;
	}

	/** Without the secrets. */
	@Override
	public String toString() {
		return enabled() ? "phone messages over Pushover" : "phone messages off";
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
