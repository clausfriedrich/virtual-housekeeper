package de.clausfriedrich.virtualhousekeeper.webhook;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code POST /hooks/reolink/<camera>}: receives the webhook of a Reolink camera. The camera is
 * identified by the path, not by the body. Every request is answered with 200 at once, also when the
 * body is not valid JSON; the request goes unchanged to the {@link RawWebhookLog}.
 * <p>
 * Camera names consist of {@code a-z}, {@code 0-9} and {@code -} (at most
 * {@value #MAX_CAMERA_NAME_LENGTH} characters); other paths get 404, so that no arbitrary characters
 * end up in the log. Bodies are kept up to {@value #MAX_BODY_BYTES} bytes, the rest is read and dropped.
 */
public class ReolinkWebhookServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	public static final int MAX_BODY_BYTES = 1024 * 1024;

	public static final int MAX_CAMERA_NAME_LENGTH = 64;

	private static final Pattern CAMERA_NAME = Pattern.compile("[a-z0-9-]{1," + MAX_CAMERA_NAME_LENGTH + "}");

	private final transient RawWebhookLog rawLog;

	private final transient Clock clock;

	public ReolinkWebhookServlet(RawWebhookLog rawLog, Clock clock) {
		this.rawLog = rawLog;
		this.clock = clock;
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		Instant receivedAt = clock.instant();
		String camera = cameraName(request.getPathInfo());
		if (camera == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		List<List<String>> headers = new ArrayList<>();
		for (String name : Collections.list(request.getHeaderNames())) {
			for (String value : Collections.list(request.getHeaders(name))) {
				headers.add(List.of(name, value));
			}
		}
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		long total = readBody(request.getInputStream(), body);

		rawLog.submit(new RawWebhookRequest(receivedAt, camera, request.getRemoteAddr(), request.getMethod(),
				request.getRequestURI(), request.getQueryString(), List.copyOf(headers), body.toByteArray(), total));

		response.setStatus(HttpServletResponse.SC_OK);
		response.setContentType("text/plain");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("ok");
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
