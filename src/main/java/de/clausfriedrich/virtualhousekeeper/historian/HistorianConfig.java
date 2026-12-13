package de.clausfriedrich.virtualhousekeeper.historian;

import java.net.URI;
import java.util.Map;

/**
 * Access to the MCP server of the CCU-Historian, read from environment variables:
 * <ul>
 * <li>{@code HISTORIAN_MCP_URL}: address of its MCP endpoint, e.g. {@code https://historian.example/mcp};
 * without it trigger conditions on historian values count as fulfilled</li>
 * <li>{@code HISTORIAN_MCP_TOKEN}: bearer token, if the server requires one</li>
 * </ul>
 */
public record HistorianConfig(URI url, String token) {

	public static final String ENV_URL = "HISTORIAN_MCP_URL";

	public static final String ENV_TOKEN = "HISTORIAN_MCP_TOKEN";

	/** @throws IllegalArgumentException if the address is invalid */
	public static HistorianConfig fromEnvironment(Map<String, String> env) {
		String url = blank(env.get(ENV_URL));
		if (url == null) {
			return new HistorianConfig(null, null);
		}
		URI uri;
		try {
			uri = URI.create(url);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(ENV_URL + " is not a valid address: " + url);
		}
		if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()) || uri.getHost() == null) {
			throw new IllegalArgumentException(ENV_URL + " must start with http:// or https:// and name a host.");
		}
		return new HistorianConfig(uri, blank(env.get(ENV_TOKEN)));
	}

	public boolean enabled() {
		return url != null;
	}

	/** Scheme, host and port, e.g. {@code https://historian.example}. */
	String base() {
		return url.getScheme() + "://" + url.getHost() + (url.getPort() < 0 ? "" : ":" + url.getPort());
	}

	/** The path of the endpoint, {@code /mcp} if the address has none. */
	String endpoint() {
		String path = url.getRawPath();
		return path == null || path.isEmpty() || path.equals("/") ? "/mcp" : path;
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
