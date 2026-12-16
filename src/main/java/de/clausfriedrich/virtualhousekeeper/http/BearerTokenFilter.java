package de.clausfriedrich.virtualhousekeeper.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Lets a request through only if it carries {@code Authorization: Bearer <token>}
 * with the configured token. Otherwise responds with 401.
 * <p>
 * The comparison takes the same time no matter where the tokens differ, so the
 * token cannot be guessed character by character from response times.
 * <p>
 * With a {@link TokenLockout}, an address that sent too many wrong tokens is answered with 429
 * until its lock ends, whatever token it sends. The address is the one Cloudflare names in
 * {@code CF-Connecting-IP} (the real client behind the Cloudflare Tunnel), else the address of the
 * connection.
 */
public class BearerTokenFilter implements Filter {

	private static final Logger log = LoggerFactory.getLogger(BearerTokenFilter.class);

	private static final String PREFIX = "Bearer ";

	/** Header in which Cloudflare passes the address of the client. */
	static final String CLIENT_IP_HEADER = "CF-Connecting-IP";

	/** An IPv4 or IPv6 address; anything else in the header is ignored. */
	private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f.:]{2,45}");

	private final byte[] expected;

	private final TokenLockout lockout;

	/** Without lockout. */
	public BearerTokenFilter(String token) {
		this(token, null);
	}

	/**
	 * @param lockout locks addresses after wrong tokens, {@code null} for none
	 */
	public BearerTokenFilter(String token, TokenLockout lockout) {
		if (token == null || token.isBlank()) {
			throw new IllegalArgumentException("The token must not be empty.");
		}
		this.expected = token.getBytes(StandardCharsets.UTF_8);
		this.lockout = lockout;
	}

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest httpRequest = (HttpServletRequest) request;
		HttpServletResponse httpResponse = (HttpServletResponse) response;
		String address = clientAddress(httpRequest.getHeader(CLIENT_IP_HEADER), httpRequest.getRemoteAddr());
		if (lockout != null) {
			Duration locked = lockout.lockedFor(address);
			if (locked != null) {
				log.debug("Refused {} {} from {}: locked out after wrong tokens", httpRequest.getMethod(),
						httpRequest.getRequestURI(), address);
				httpResponse.setHeader("Retry-After", Long.toString(Math.max(1, (locked.toMillis() + 999) / 1000)));
				httpResponse.sendError(429, "Locked out after too many wrong tokens");
				return;
			}
		}
		if (isAuthorized(httpRequest.getHeader("Authorization"))) {
			if (lockout != null) {
				lockout.success(address);
			}
			chain.doFilter(request, response);
			return;
		}
		log.warn("Rejected {} {} from {}: missing or wrong bearer token", httpRequest.getMethod(),
				httpRequest.getRequestURI(), address);
		if (lockout != null && lockout.failure(address)) {
			log.warn("Address {} is locked out of the MCP endpoint after too many wrong tokens.", address);
		}
		httpResponse.setHeader("WWW-Authenticate", "Bearer realm=\"virtual-housekeeper\"");
		httpResponse.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing or wrong bearer token");
	}

	/** The address from {@code CF-Connecting-IP} if it holds one, else that of the connection. */
	static String clientAddress(String header, String remote) {
		if (header != null) {
			String h = header.strip();
			if (ADDRESS.matcher(h).matches()) {
				return h;
			}
		}
		return remote == null ? "unknown" : remote;
	}

	boolean isAuthorized(String header) {
		if (header == null || header.length() <= PREFIX.length()
				|| !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
			return false;
		}
		byte[] given = header.substring(PREFIX.length()).strip().getBytes(StandardCharsets.UTF_8);
		return MessageDigest.isEqual(expected, given);
	}

}
