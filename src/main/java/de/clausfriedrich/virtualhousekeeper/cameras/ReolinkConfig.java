package de.clausfriedrich.virtualhousekeeper.cameras;

import java.util.Map;

/**
 * Login for the still pictures of the Reolink cameras, read from environment variables; the same at
 * every camera:
 * <ul>
 * <li>{@code REOLINK_USER}: name of the camera user</li>
 * <li>{@code REOLINK_PASSWORD}: its password</li>
 * </ul>
 * Without both, no pictures are fetched.
 */
public record ReolinkConfig(String user, String password) {

	public static final String ENV_USER = "REOLINK_USER";

	public static final String ENV_PASSWORD = "REOLINK_PASSWORD";

	/** @throws IllegalArgumentException if only one of the two values is set */
	public static ReolinkConfig fromEnvironment(Map<String, String> env) {
		String user = blankToNull(env.get(ENV_USER));
		String password = blankToNull(env.get(ENV_PASSWORD));
		if ((user == null) != (password == null)) {
			throw new IllegalArgumentException("Pictures of the cameras need both " + ENV_USER + " and " + ENV_PASSWORD + ".");
		}
		return new ReolinkConfig(user, password);
	}

	public boolean enabled() {
		return user != null;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s;
	}

	/** Without the secrets. */
	@Override
	public String toString() {
		return enabled() ? "camera pictures on" : "camera pictures off";
	}

}
