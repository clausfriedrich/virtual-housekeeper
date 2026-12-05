package de.clausfriedrich.virtualhousekeeper;

import java.util.Locale;
import java.util.Map;

/**
 * How the MCP server is offered to clients, read from environment variables:
 * <ul>
 * <li>{@code MCP_TRANSPORT}: {@code stdio} (default, for Claude Desktop) or {@code http}
 * (for the container, e.g. Claude Code in the home network)</li>
 * <li>{@code MCP_PORT}: HTTP port, default {@value #DEFAULT_PORT}</li>
 * <li>{@code MCP_BIND_ADDRESS}: network address to listen on, default {@value #DEFAULT_BIND_ADDRESS}
 * (all interfaces, as needed inside a container)</li>
 * <li>{@code MCP_AUTH_TOKEN}: required for HTTP; clients must send
 * {@code Authorization: Bearer <token>}. At least {@value #MIN_TOKEN_LENGTH} characters.</li>
 * </ul>
 *
 * @param transport   STDIO or HTTP
 * @param bindAddress address the HTTP server listens on (unused for STDIO)
 * @param port        HTTP port (unused for STDIO)
 * @param authToken   bearer token for HTTP, {@code null} for STDIO
 */
public record ServerConfig(Transport transport, String bindAddress, int port, String authToken) {

	public enum Transport {
		STDIO, HTTP
	}

	public static final String ENV_TRANSPORT = "MCP_TRANSPORT";
	public static final String ENV_PORT = "MCP_PORT";
	public static final String ENV_BIND_ADDRESS = "MCP_BIND_ADDRESS";
	public static final String ENV_AUTH_TOKEN = "MCP_AUTH_TOKEN";

	public static final int DEFAULT_PORT = 8765;
	public static final String DEFAULT_BIND_ADDRESS = "0.0.0.0";
	public static final int MIN_TOKEN_LENGTH = 32;

	/**
	 * Reads the configuration from the given environment variables.
	 *
	 * @throws IllegalArgumentException if a value is invalid, or the token is missing or too short for HTTP
	 */
	public static ServerConfig fromEnvironment(Map<String, String> env) {
		Transport transport = parseTransport(env.get(ENV_TRANSPORT));
		if (transport == Transport.STDIO) {
			return new ServerConfig(Transport.STDIO, null, 0, null);
		}
		String bindAddress = blankToDefault(env.get(ENV_BIND_ADDRESS), DEFAULT_BIND_ADDRESS);
		int port = parsePort(env.get(ENV_PORT));
		String token = env.get(ENV_AUTH_TOKEN);
		if (token == null || token.isBlank()) {
			throw new IllegalArgumentException(ENV_AUTH_TOKEN + " must be set when " + ENV_TRANSPORT + "=http.");
		}
		token = token.strip();
		if (token.length() < MIN_TOKEN_LENGTH) {
			throw new IllegalArgumentException(
					ENV_AUTH_TOKEN + " must be at least " + MIN_TOKEN_LENGTH + " characters long.");
		}
		return new ServerConfig(Transport.HTTP, bindAddress, port, token);
	}

	private static Transport parseTransport(String value) {
		if (value == null || value.isBlank()) {
			return Transport.STDIO;
		}
		return switch (value.strip().toLowerCase(Locale.ROOT)) {
			case "stdio" -> Transport.STDIO;
			case "http" -> Transport.HTTP;
			default -> throw new IllegalArgumentException(
					ENV_TRANSPORT + " must be 'stdio' or 'http', not '" + value.strip() + "'.");
		};
	}

	private static int parsePort(String value) {
		if (value == null || value.isBlank()) {
			return DEFAULT_PORT;
		}
		int port;
		try {
			port = Integer.parseInt(value.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(ENV_PORT + " must be a number, not '" + value.strip() + "'.");
		}
		if (port < 1 || port > 65535) {
			throw new IllegalArgumentException(ENV_PORT + " must be between 1 and 65535.");
		}
		return port;
	}

	private static String blankToDefault(String value, String defaultValue) {
		return value == null || value.isBlank() ? defaultValue : value.strip();
	}

	/** Never print the token in logs or error messages. */
	@Override
	public String toString() {
		if (transport == Transport.STDIO) {
			return "ServerConfig[transport=stdio]";
		}
		return "ServerConfig[transport=http, bindAddress=" + bindAddress + ", port=" + port + ", authToken=***]";
	}

}
