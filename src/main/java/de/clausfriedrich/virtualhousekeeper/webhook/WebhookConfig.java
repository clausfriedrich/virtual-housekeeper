package de.clausfriedrich.virtualhousekeeper.webhook;

import java.nio.file.Path;
import java.util.Map;

/**
 * Settings of the webhook endpoint for camera events, read from environment variables:
 * <ul>
 * <li>{@code REOLINK_WEBHOOK_PORT}: plain HTTP port of the endpoint. Without it the endpoint does
 * not start.</li>
 * <li>{@code REOLINK_WEBHOOK_BIND_ADDRESS}: address to listen on, default
 * {@value #DEFAULT_BIND_ADDRESS}</li>
 * </ul>
 * The endpoint has its own port so that it is never served through the Cloudflare Tunnel, which
 * only forwards the MCP and admin ports. It is meant for the home network only.
 *
 * @param enabled     whether the endpoint starts at all
 * @param bindAddress address to listen on
 * @param port        HTTP port; 0 picks a free port (for tests)
 * @param logFile     raw log of all requests; rotation appends a generation number
 */
public record WebhookConfig(boolean enabled, String bindAddress, int port, Path logFile) {

	public static final String ENV_PORT = "REOLINK_WEBHOOK_PORT";
	public static final String ENV_BIND_ADDRESS = "REOLINK_WEBHOOK_BIND_ADDRESS";

	public static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";

	/**
	 * Reads the configuration from the given environment variables.
	 *
	 * @param dataDir directory for persistent data; the raw log goes to {@code logs/} below it
	 * @throws IllegalArgumentException if a value is invalid
	 */
	public static WebhookConfig fromEnvironment(Map<String, String> env, Path dataDir) {
		Path logFile = dataDir.resolve("logs").resolve("reolink-raw.log");
		String portValue = env.get(ENV_PORT);
		if (portValue == null || portValue.isBlank()) {
			return new WebhookConfig(false, null, 0, logFile);
		}
		int port;
		try {
			port = Integer.parseInt(portValue.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(ENV_PORT + " must be a number, not '" + portValue.strip() + "'.");
		}
		if (port < 1 || port > 65535) {
			throw new IllegalArgumentException(ENV_PORT + " must be between 1 and 65535.");
		}
		String bindAddress = env.get(ENV_BIND_ADDRESS);
		bindAddress = bindAddress == null || bindAddress.isBlank() ? DEFAULT_BIND_ADDRESS : bindAddress.strip();
		return new WebhookConfig(true, bindAddress, port, logFile);
	}

	@Override
	public String toString() {
		if (!enabled) {
			return "WebhookConfig[disabled]";
		}
		return "WebhookConfig[bindAddress=" + bindAddress + ", port=" + port + ", logFile=" + logFile + "]";
	}

}
