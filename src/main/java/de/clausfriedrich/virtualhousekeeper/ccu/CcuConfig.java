package de.clausfriedrich.virtualhousekeeper.ccu;

import java.net.URI;
import java.util.Map;

/**
 * Access to the CCU, read from environment variables:
 * <ul>
 * <li>{@code CCU_URL}: address of the CCU WebUI, e.g. {@code https://ccu.example}; without it the
 * housekeeper does not talk to the CCU</li>
 * <li>{@code CCU_USER}, {@code CCU_PASSWORD}: CCU user; level "user" is enough for system variables</li>
 * </ul>
 *
 * @param url      base address of the WebUI, without trailing slash; {@code null} when disabled
 * @param user     CCU user, {@code null} when authentication is off
 * @param password password, {@code null} when authentication is off
 */
public record CcuConfig(URI url, String user, String password) {

	public static final String ENV_URL = "CCU_URL";
	public static final String ENV_USER = "CCU_USER";
	public static final String ENV_PASSWORD = "CCU_PASSWORD";

	/**
	 * @throws IllegalArgumentException if the address is invalid or only one of user and password is set
	 */
	public static CcuConfig fromEnvironment(Map<String, String> env) {
		String url = blankToNull(env.get(ENV_URL));
		if (url == null) {
			return new CcuConfig(null, null, null);
		}
		URI uri;
		try {
			uri = URI.create(url.replaceAll("/+$", ""));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(ENV_URL + " is not a valid address: " + url);
		}
		if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()) || uri.getHost() == null) {
			throw new IllegalArgumentException(ENV_URL + " must start with http:// or https:// and name a host.");
		}
		String user = blankToNull(env.get(ENV_USER));
		String password = env.get(ENV_PASSWORD);
		if (password != null && password.isEmpty()) {
			password = null;
		}
		if ((user == null) != (password == null)) {
			throw new IllegalArgumentException(ENV_USER + " and " + ENV_PASSWORD + " must be set together.");
		}
		return new CcuConfig(uri, user, password);
	}

	public boolean enabled() {
		return url != null;
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

	/** Never print the password. */
	@Override
	public String toString() {
		if (!enabled()) {
			return "CcuConfig[disabled]";
		}
		return "CcuConfig[url=" + url + ", user=" + (user == null ? "-" : user) + ", password="
				+ (password == null ? "-" : "***") + "]";
	}

}
