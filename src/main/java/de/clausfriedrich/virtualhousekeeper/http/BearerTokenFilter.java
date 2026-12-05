package de.clausfriedrich.virtualhousekeeper.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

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
 */
public class BearerTokenFilter implements Filter {

	private static final Logger log = LoggerFactory.getLogger(BearerTokenFilter.class);

	private static final String PREFIX = "Bearer ";

	private final byte[] expected;

	public BearerTokenFilter(String token) {
		if (token == null || token.isBlank()) {
			throw new IllegalArgumentException("The token must not be empty.");
		}
		this.expected = token.getBytes(StandardCharsets.UTF_8);
	}

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest httpRequest = (HttpServletRequest) request;
		HttpServletResponse httpResponse = (HttpServletResponse) response;
		if (isAuthorized(httpRequest.getHeader("Authorization"))) {
			chain.doFilter(request, response);
			return;
		}
		log.warn("Rejected {} {} from {}: missing or wrong bearer token", httpRequest.getMethod(),
				httpRequest.getRequestURI(), httpRequest.getRemoteAddr());
		httpResponse.setHeader("WWW-Authenticate", "Bearer realm=\"virtual-housekeeper\"");
		httpResponse.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing or wrong bearer token");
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
