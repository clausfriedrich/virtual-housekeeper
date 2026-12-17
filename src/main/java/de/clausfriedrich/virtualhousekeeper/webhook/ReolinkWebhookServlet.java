package de.clausfriedrich.virtualhousekeeper.webhook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraDetection;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code POST /hooks/reolink/<camera>}: receives the webhook of a Reolink camera. The camera is
 * identified by the path, not by the body. Every request is answered with 200 at once, also when the
 * body is not valid JSON. The request goes unchanged to the {@link RawWebhookLog} (if switched on)
 * and, if the body can be read, as a {@link CameraDetection} to the pipeline, which works on its own
 * thread.
 * <p>
 * Camera names consist of {@code a-z}, {@code 0-9} and {@code -} (at most
 * {@value #MAX_CAMERA_NAME_LENGTH} characters); other paths get 404, so that no arbitrary characters
 * end up in the log. Bodies are kept up to {@value #MAX_BODY_BYTES} bytes, the rest is read and dropped.
 * <p>
 * Every request must carry the camera's key as query parameter {@value #KEY_PARAMETER}
 * ({@code /hooks/reolink/keller?key=...}); the cameras cannot send a header of their own. A request
 * of an unknown camera or with a missing or wrong key gets {@value #REJECTED_STATUS}, is not logged in
 * the raw log and not handed on. The key never appears in a log: in the raw log the query shows
 * {@value #MASK} instead.
 */
public class ReolinkWebhookServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	public static final int MAX_BODY_BYTES = 1024 * 1024;

	public static final int MAX_CAMERA_NAME_LENGTH = 64;

	public static final String KEY_PARAMETER = "key";

	public static final int REJECTED_STATUS = HttpServletResponse.SC_FORBIDDEN;

	static final String MASK = "***";

	private static final Pattern CAMERA_NAME = Pattern.compile("[a-z0-9-]{1," + MAX_CAMERA_NAME_LENGTH + "}");

	private static final Logger log = LoggerFactory.getLogger(ReolinkWebhookServlet.class);

	private final transient RawWebhookLog rawLog;

	private final transient Clock clock;

	private final transient Consumer<CameraDetection> sink;

	private final transient BooleanSupplier rawLogEnabled;

	private final transient WebhookActivity activity;

	private final transient WebhookKeys keys;

	/**
	 * @param sink          receives the detections; must not block
	 * @param rawLogEnabled whether a request goes to the raw log
	 * @param activity      notes the time of each accepted request
	 * @param keys          checks the key of each request
	 */
	public ReolinkWebhookServlet(RawWebhookLog rawLog, Clock clock, Consumer<CameraDetection> sink,
			BooleanSupplier rawLogEnabled, WebhookActivity activity, WebhookKeys keys) {
		this.rawLog = rawLog;
		this.clock = clock;
		this.sink = sink;
		this.rawLogEnabled = rawLogEnabled;
		this.activity = activity;
		this.keys = keys;
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		Instant receivedAt = clock.instant();
		String camera = cameraName(request.getPathInfo());
		if (camera == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		// From the query string only: getParameter would read a form body, and the cameras declare
		// their JSON body as form data.
		String key = queryParameter(request.getQueryString(), KEY_PARAMETER);
		if (!keys.matches(camera, key)) {
			log.warn("Webhook of camera '{}' rejected: {} key (from {}).", camera, key == null ? "missing" : "wrong",
					request.getRemoteAddr());
			response.sendError(REJECTED_STATUS);
			return;
		}
		activity.requestReceived(receivedAt);
		List<List<String>> headers = new ArrayList<>();
		for (String name : Collections.list(request.getHeaderNames())) {
			for (String value : Collections.list(request.getHeaders(name))) {
				headers.add(List.of(name, value));
			}
		}
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		long total = readBody(request.getInputStream(), body);

		byte[] bytes = body.toByteArray();
		if (rawLogEnabled.getAsBoolean()) {
			rawLog.submit(new RawWebhookRequest(receivedAt, camera, request.getRemoteAddr(), request.getMethod(),
					request.getRequestURI(), maskKey(request.getQueryString()), List.copyOf(headers), bytes, total));
		}
		if (total > bytes.length) {
			log.warn("Webhook of camera '{}' ignored: body larger than {} bytes.", camera, MAX_BODY_BYTES);
		}
		else {
			try {
				ReolinkPayload payload = ReolinkPayload.parse(bytes);
				sink.accept(new CameraDetection(camera, payload.type(), receivedAt, payload.cameraTime()));
			}
			catch (IllegalArgumentException e) {
				log.warn("Webhook of camera '{}' ignored: {}.", camera, e.getMessage());
			}
			catch (RuntimeException e) {
				log.error("Webhook of camera '{}' could not be handed on", camera, e);
			}
		}

		response.setStatus(HttpServletResponse.SC_OK);
		response.setContentType("text/plain");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("ok");
	}

	/** First value of a parameter in a query string, decoded; {@code null} if missing or not decodable. */
	static String queryParameter(String query, String name) {
		if (query == null || query.isEmpty()) {
			return null;
		}
		for (String part : query.split("&")) {
			int eq = part.indexOf('=');
			try {
				if (URLDecoder.decode(eq < 0 ? part : part.substring(0, eq), StandardCharsets.UTF_8).equals(name)) {
					return eq < 0 ? "" : URLDecoder.decode(part.substring(eq + 1), StandardCharsets.UTF_8);
				}
			}
			catch (IllegalArgumentException e) {
				return null;
			}
		}
		return null;
	}

	/** The query with the value of every {@value #KEY_PARAMETER} parameter replaced by {@value #MASK}. */
	static String maskKey(String query) {
		if (query == null || query.isEmpty()) {
			return query;
		}
		StringBuilder sb = new StringBuilder();
		for (String part : query.split("&", -1)) {
			if (!sb.isEmpty()) {
				sb.append('&');
			}
			int eq = part.indexOf('=');
			String name = eq < 0 ? part : part.substring(0, eq);
			boolean isKey;
			try {
				isKey = URLDecoder.decode(name, StandardCharsets.UTF_8).equals(KEY_PARAMETER);
			}
			catch (IllegalArgumentException e) {
				isKey = false;
			}
			sb.append(isKey ? name + "=" + MASK : part);
		}
		return sb.toString();
	}

	/** Camera from the path info {@code /<camera>}, or {@code null} if it is missing or not allowed. */
	static String cameraName(String pathInfo) {
		if (pathInfo == null || pathInfo.length() < 2) {
			return null;
		}
		String name = pathInfo.substring(1);
		return CAMERA_NAME.matcher(name).matches() ? name : null;
	}

	/** Copies up to {@link #MAX_BODY_BYTES} bytes, reads the rest away and returns the total size. */
	private static long readBody(InputStream in, ByteArrayOutputStream out) throws IOException {
		byte[] buffer = new byte[8192];
		long total = 0;
		int read;
		while ((read = in.read(buffer)) != -1) {
			int keep = (int) Math.max(0, Math.min(read, MAX_BODY_BYTES - total));
			if (keep > 0) {
				out.write(buffer, 0, keep);
			}
			total += read;
		}
		return total;
	}

}
