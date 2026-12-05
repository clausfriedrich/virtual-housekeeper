package de.clausfriedrich.virtualhousekeeper.http;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.ServerConfig;

/**
 * Health check for the container image. Calls {@code /health} of the server running in the
 * same container and exits with 0 (healthy) or 1 (unhealthy).
 * <p>
 * The Temurin runtime image contains neither curl nor wget, so Docker's {@code HEALTHCHECK}
 * starts this class from the JAR that is in the image anyway:
 * {@code java -cp app.jar de.clausfriedrich.virtualhousekeeper.http.HealthCheck}.
 * Port and bind address come from the same environment variables as the server
 * (see {@link ServerConfig}). Prints nothing on success, a short reason on stderr otherwise.
 */
public final class HealthCheck {

	private static final int TIMEOUT_MILLIS = 3000;

	private HealthCheck() {
	}

	public static void main(String[] args) {
		System.exit(check(System.getenv()) ? 0 : 1);
	}

	/** {@code true} if {@code /health} answers 200 with the body {@code ok}. */
	static boolean check(Map<String, String> env) {
		URI uri;
		try {
			uri = healthUri(ServerConfig.fromEnvironment(env));
		}
		catch (IllegalArgumentException | URISyntaxException e) {
			System.err.println("Health check: invalid configuration: " + e.getMessage());
			return false;
		}
		try {
			HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
			connection.setConnectTimeout(TIMEOUT_MILLIS);
			connection.setReadTimeout(TIMEOUT_MILLIS);
			int status = connection.getResponseCode();
			String body;
			try (InputStream in = status == 200 ? connection.getInputStream() : connection.getErrorStream()) {
				body = in == null ? "" : new String(in.readNBytes(100), StandardCharsets.UTF_8).strip();
			}
			if (status == 200 && "ok".equals(body)) {
				return true;
			}
			System.err.println("Health check: " + uri + " answered HTTP " + status);
			return false;
		}
		catch (IOException e) {
			System.err.println("Health check: " + uri + " not reachable: " + e.getMessage());
			return false;
		}
	}

	/**
	 * URL of {@code /health}. If the server listens on all interfaces, the loopback address is
	 * used, otherwise the configured address.
	 */
	static URI healthUri(ServerConfig config) throws URISyntaxException {
		if (config.transport() != ServerConfig.Transport.HTTP) {
			throw new IllegalArgumentException(ServerConfig.ENV_TRANSPORT + " is not 'http'.");
		}
		String host = switch (config.bindAddress()) {
			case "0.0.0.0" -> "127.0.0.1";
			case "::", "[::]" -> "::1";
			default -> config.bindAddress();
		};
		// This URI constructor adds the square brackets around IPv6 addresses.
		return new URI("http", null, host, config.port(), HttpTransportServer.HEALTH_ENDPOINT, null, null);
	}

}
