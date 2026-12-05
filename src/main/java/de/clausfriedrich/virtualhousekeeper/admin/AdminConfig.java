package de.clausfriedrich.virtualhousekeeper.admin;

import java.nio.file.Path;
import java.util.Map;

/**
 * Settings of the admin web interface (configuration of the housekeeper), read from environment
 * variables:
 * <ul>
 * <li>{@code ADMIN_PASSWORD}: password for the login. Without it the admin interface does not start.
 * At least {@value #MIN_PASSWORD_LENGTH} characters.</li>
 * <li>{@code ADMIN_USER}: user name, default {@value #DEFAULT_USER}</li>
 * <li>{@code ADMIN_HTTP_PORT}: plain HTTP port, only redirects to HTTPS, default {@value #DEFAULT_HTTP_PORT}</li>
 * <li>{@code ADMIN_HTTPS_PORT}: HTTPS port of the interface, default {@value #DEFAULT_HTTPS_PORT}</li>
 * <li>{@code ADMIN_PUBLIC_HTTPS_PORT}: HTTPS port as seen by the browser, used in the redirect.
 * Differs from {@code ADMIN_HTTPS_PORT} when the container maps ports (e.g. 443 to 8443).
 * Default: {@code ADMIN_HTTPS_PORT}.</li>
 * <li>{@code ADMIN_BIND_ADDRESS}: address to listen on, default {@value #DEFAULT_BIND_ADDRESS}</li>
 * <li>{@code DATA_DIR}: directory for persistent data such as the TLS certificate,
 * default {@value #DEFAULT_DATA_DIR} (relative to the working directory)</li>
 * </ul>
 *
 * @param enabled         whether the admin interface starts at all
 * @param bindAddress     address to listen on
 * @param httpPort        plain HTTP port (redirect only); 0 picks a free port (for tests)
 * @param httpsPort       HTTPS port; 0 picks a free port (for tests)
 * @param publicHttpsPort HTTPS port in redirect URLs
 * @param user            login user name
 * @param password        login password, {@code null} when disabled
 * @param dataDir         directory for persistent data
 */
public record AdminConfig(boolean enabled, String bindAddress, int httpPort, int httpsPort, int publicHttpsPort,
		String user, String password, Path dataDir) {

	public static final String ENV_PASSWORD = "ADMIN_PASSWORD";
	public static final String ENV_USER = "ADMIN_USER";
	public static final String ENV_HTTP_PORT = "ADMIN_HTTP_PORT";
	public static final String ENV_HTTPS_PORT = "ADMIN_HTTPS_PORT";
	public static final String ENV_PUBLIC_HTTPS_PORT = "ADMIN_PUBLIC_HTTPS_PORT";
	public static final String ENV_BIND_ADDRESS = "ADMIN_BIND_ADDRESS";
	public static final String ENV_DATA_DIR = "DATA_DIR";

	public static final String DEFAULT_USER = "admin";
	public static final int DEFAULT_HTTP_PORT = 8080;
	public static final int DEFAULT_HTTPS_PORT = 8443;
	public static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";
	public static final String DEFAULT_DATA_DIR = "data";
	public static final int MIN_PASSWORD_LENGTH = 12;

	/**
	 * Reads the configuration from the given environment variables.
	 *
	 * @throws IllegalArgumentException if a value is invalid or the password is too short
	 */
	public static AdminConfig fromEnvironment(Map<String, String> env) {
		Path dataDir = Path.of(blankToDefault(env.get(ENV_DATA_DIR), DEFAULT_DATA_DIR));
		String password = env.get(ENV_PASSWORD);
		if (password == null || password.isBlank()) {
			return new AdminConfig(false, null, 0, 0, 0, null, null, dataDir);
		}
		password = password.strip();
		if (password.length() < MIN_PASSWORD_LENGTH) {
			throw new IllegalArgumentException(
					ENV_PASSWORD + " must be at least " + MIN_PASSWORD_LENGTH + " characters long.");
		}
		String user = blankToDefault(env.get(ENV_USER), DEFAULT_USER);
		String bindAddress = blankToDefault(env.get(ENV_BIND_ADDRESS), DEFAULT_BIND_ADDRESS);
		int httpPort = parsePort(env, ENV_HTTP_PORT, DEFAULT_HTTP_PORT);
		int httpsPort = parsePort(env, ENV_HTTPS_PORT, DEFAULT_HTTPS_PORT);
		int publicHttpsPort = parsePort(env, ENV_PUBLIC_HTTPS_PORT, httpsPort);
		if (httpPort == httpsPort) {
			throw new IllegalArgumentException(ENV_HTTP_PORT + " and " + ENV_HTTPS_PORT + " must differ.");
		}
		return new AdminConfig(true, bindAddress, httpPort, httpsPort, publicHttpsPort, user, password, dataDir);
	}

	/** Directory with the TLS certificate and key. */
	public Path tlsDirectory() {
		return dataDir.resolve("tls");
	}

	private static int parsePort(Map<String, String> env, String name, int defaultValue) {
		String value = env.get(name);
		if (value == null || value.isBlank()) {
			return defaultValue;
		}
		int port;
		try {
			port = Integer.parseInt(value.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + " must be a number, not '" + value.strip() + "'.");
		}
		if (port < 1 || port > 65535) {
			throw new IllegalArgumentException(name + " must be between 1 and 65535.");
		}
		return port;
	}

	private static String blankToDefault(String value, String defaultValue) {
		return value == null || value.isBlank() ? defaultValue : value.strip();
	}

	/** Never print the password in logs or error messages. */
	@Override
	public String toString() {
		if (!enabled) {
			return "AdminConfig[disabled]";
		}
		return "AdminConfig[bindAddress=" + bindAddress + ", httpPort=" + httpPort + ", httpsPort=" + httpsPort
				+ ", publicHttpsPort=" + publicHttpsPort + ", user=" + user + ", password=***, dataDir=" + dataDir
				+ "]";
	}

}
