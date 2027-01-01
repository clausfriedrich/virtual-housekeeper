package de.clausfriedrich.virtualhousekeeper.cameras;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Fetches still pictures over the HTTP API of Reolink cameras: {@code Login} gives a session token,
 * {@code Snap} the picture. The password goes only into the body of the login, never into an address;
 * neither it nor the token appears in a message or log.
 * <p>
 * Cameras have no certificate of a known authority. Over HTTPS exactly the certificate is accepted
 * whose fingerprint was stored at setup; redirects are not followed.
 * <p>
 * After a rejected login a camera is left alone for {@link #REJECTED_PAUSE}, because cameras lock a user
 * after several wrong passwords. Thread-safe, one request at a time.
 */
final class ReolinkPictures implements PictureSource {

	private static final Logger log = LoggerFactory.getLogger(ReolinkPictures.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Duration TIMEOUT = Duration.ofSeconds(10);

	static final Duration REJECTED_PAUSE = Duration.ofMinutes(30);

	/** The token is renewed this long before it ends. */
	private static final Duration RENEW_BEFORE = Duration.ofMinutes(5);

	private static final int MAX_BYTES = 20 * 1024 * 1024;

	private record Session(HttpClient http, String token, Instant renewAt) {
	}

	private record Rejection(String message, Instant until) {
	}

	private final ReolinkConfig config;

	private final Clock clock;

	private final int httpPort;

	private final int httpsPort;

	private final Map<Access, Session> sessions = new HashMap<>();

	private final Map<Access, Rejection> rejected = new HashMap<>();

	ReolinkPictures(ReolinkConfig config, Clock clock) {
		this(config, clock, 80, 443);
	}

	ReolinkPictures(ReolinkConfig config, Clock clock, int httpPort, int httpsPort) {
		this.config = config;
		this.clock = clock;
		this.httpPort = httpPort;
		this.httpsPort = httpsPort;
	}

	@Override
	public synchronized byte[] picture(Access access, boolean large) {
		Session session = sessions.get(access);
		boolean fresh = session == null || !clock.instant().isBefore(session.renewAt());
		if (fresh) {
			session = login(access);
		}
		HttpResponse<byte[]> response = snap(access, session, large);
		if (!isJpeg(response.body()) && !fresh) {
			// The session may have ended early, e.g. because the camera was restarted.
			session = login(access);
			response = snap(access, session, large);
		}
		if (!isJpeg(response.body())) {
			sessions.remove(access);
			logout(access, session);
			throw new PictureException("the camera sent no picture" + reason(response));
		}
		return response.body();
	}

	private HttpResponse<byte[]> snap(Access access, Session session, boolean large) {
		// "rs" is any text that changes, so that no old picture comes from a cache.
		return send(session.http(), HttpRequest.newBuilder(uri(access, "Snap", session.token(), "&channel=0&snapType="
				+ (large ? "main" : "sub") + "&rs=" + Long.toHexString(ThreadLocalRandom.current().nextLong())))
			.timeout(TIMEOUT)
			.GET()
			.build());
	}

	private Session login(Access access) {
		Instant now = clock.instant();
		Rejection old = rejected.get(access);
		if (old != null && now.isBefore(old.until())) {
			throw new PictureException(old.message());
		}
		Session previous = sessions.remove(access);
		if (previous != null) {
			// Cameras allow only a few sessions.
			logout(access, previous);
		}
		HttpClient http = previous == null ? client(access) : previous.http();
		String body = JSON.writeValueAsString(List.of(Map.of("cmd", "Login", "action", 0, "param",
				Map.of("User", Map.of("userName", config.user(), "password", config.password())))));
		HttpResponse<byte[]> response = send(http, HttpRequest.newBuilder(uri(access, "Login", null, ""))
			.timeout(TIMEOUT)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build());
		JsonNode answer = json(response).path(0);
		JsonNode token = answer.path("value").path("Token");
		String name = token.path("name").asString("");
		if (answer.path("code").asInt(-1) != 0 || name.isEmpty()) {
			String message = "login not accepted" + reason(response);
			if (response.statusCode() == 200 && answer.has("code")) {
				message += "; next try in " + REJECTED_PAUSE.toMinutes() + " minutes or after a restart";
				rejected.put(access, new Rejection(message, now.plus(REJECTED_PAUSE)));
			}
			throw new PictureException(message);
		}
		rejected.remove(access);
		Duration lease = Duration.ofSeconds(token.path("leaseTime").asLong(3600));
		Session session = new Session(http, name, now.plus(lease.compareTo(RENEW_BEFORE.multipliedBy(2)) > 0
				? lease.minus(RENEW_BEFORE) : lease.dividedBy(2)));
		sessions.put(access, session);
		return session;
	}

	private void logout(Access access, Session session) {
		try {
			send(session.http(), HttpRequest.newBuilder(uri(access, "Logout", session.token(), ""))
				.timeout(TIMEOUT)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString("[{\"cmd\":\"Logout\",\"action\":0,\"param\":{}}]"))
				.build());
		}
		catch (PictureException e) {
			log.debug("Logout at camera {} failed: {}", access.ip(), e.getMessage());
		}
	}

	private URI uri(Access access, String command, String token, String more) {
		return URI.create((access.https() ? "https://" + access.ip() + ":" + httpsPort
				: "http://" + access.ip() + ":" + httpPort) + "/cgi-bin/api.cgi?cmd=" + command
				+ (token == null ? "" : "&token=" + URLEncoder.encode(token, StandardCharsets.UTF_8)) + more);
	}

	private static HttpResponse<byte[]> send(HttpClient http, HttpRequest request) {
		CompletableFuture<HttpResponse<byte[]>> future = http.sendAsync(request,
				HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_BYTES));
		try {
			// The timeout of the request ends with the headers, this one covers the picture too.
			return future.get(TIMEOUT.multipliedBy(2).toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e) {
			future.cancel(true);
			Thread.currentThread().interrupt();
			throw new PictureException("interrupted");
		}
		catch (TimeoutException e) {
			future.cancel(true);
			throw new PictureException("no answer in time");
		}
		catch (ExecutionException e) {
			// Only the kind of the fault: its text could hold the address with the token.
			for (Throwable t = e.getCause(); t != null; t = t.getCause()) {
				if (t instanceof OtherCertificateException) {
					throw new PictureException("the camera shows another certificate than at setup");
				}
			}
			Throwable cause = e.getCause();
			throw new PictureException(cause instanceof SSLException ? "no secure connection ("
					+ cause.getClass().getSimpleName() + ")" : "not reachable (" + cause.getClass().getSimpleName() + ")");
		}
	}

	private static boolean isJpeg(byte[] b) {
		return b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8;
	}

	private static JsonNode json(HttpResponse<byte[]> response) {
		try {
			return JSON.readTree(response.body());
		}
		catch (JacksonException e) {
			return JSON.createArrayNode();
		}
	}

	/** HTTP status or the camera's own reason, e.g. {@code : password wrong}. */
	private static String reason(HttpResponse<byte[]> response) {
		if (response.statusCode() != 200) {
			return " (HTTP " + response.statusCode() + (response.statusCode() / 100 == 3 ? ", a redirect: try HTTPS" : "") + ")";
		}
		String detail = json(response).path(0).path("error").path("detail").asString("");
		return detail.isEmpty() ? "" : ": " + detail.substring(0, Math.min(100, detail.length()));
	}

	private static HttpClient client(Access access) {
		HttpClient.Builder builder = HttpClient.newBuilder()
			.version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(5))
			.followRedirects(HttpClient.Redirect.NEVER);
		if (access.https()) {
			builder.sslContext(context(new Pin(access.fingerprint())));
		}
		return builder.build();
	}

	@Override
	public String fingerprint(String ip) {
		Pin pin = new Pin(null);
		try (Socket plain = new Socket()) {
			plain.connect(new InetSocketAddress(ip, httpsPort), (int) TIMEOUT.toMillis());
			plain.setSoTimeout((int) TIMEOUT.toMillis());
			try (SSLSocket socket = (SSLSocket) context(pin).getSocketFactory().createSocket(plain, ip, httpsPort, true)) {
				socket.startHandshake();
			}
		}
		catch (IOException e) {
			if (pin.seen == null) {
				throw new PictureException("no HTTPS at " + ip + " (" + e.getClass().getSimpleName() + ")");
			}
		}
		return pin.seen;
	}

	private static SSLContext context(Pin pin) {
		try {
			SSLContext context = SSLContext.getInstance("TLS");
			context.init(null, new TrustManager[] { pin }, null);
			return context;
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	@Override
	public synchronized void close() {
		sessions.forEach(this::logout);
		sessions.clear();
	}

	private static final class OtherCertificateException extends CertificateException {

		private static final long serialVersionUID = 1L;

	}

	/**
	 * Accepts exactly one certificate. Without an expected fingerprint it only remembers what it was
	 * shown and then ends the connection.
	 */
	private static final class Pin extends X509ExtendedTrustManager {

		private final String expected;

		private volatile String seen;

		Pin(String expected) {
			this.expected = expected;
		}

		private void check(X509Certificate[] chain) throws CertificateException {
			try {
				seen = HexFormat.ofDelimiter(":").withUpperCase()
					.formatHex(MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()));
			}
			catch (GeneralSecurityException e) {
				throw new CertificateException(e);
			}
			if (!seen.equals(expected)) {
				throw new OtherCertificateException();
			}
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			check(chain);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			check(chain);
		}

		@Override
		public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
			check(chain);
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
				throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
				throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
			throw new CertificateException();
		}

		@Override
		public X509Certificate[] getAcceptedIssuers() {
			return new X509Certificate[0];
		}

	}

}
