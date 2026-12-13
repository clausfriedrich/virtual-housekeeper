package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import de.clausfriedrich.virtualhousekeeper.status.StatusServlet;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * Runs before every request of the admin interface:
 * <ul>
 * <li>sets security headers (no framing, no scripts, no caching, no referrer)</li>
 * <li>lets only logged-in sessions through; everything except the overview ({@code /}) and
 * {@code /login} otherwise redirects to the login page</li>
 * </ul>
 */
class AdminFilter implements Filter {

	/** Session attribute with the name of the logged-in user. */
	static final String SESSION_USER = "user";

	static final String LOGIN_PATH = "/login";

	@Override
	public void doFilter(ServletRequest req, ServletResponse resp, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest request = (HttpServletRequest) req;
		HttpServletResponse response = (HttpServletResponse) resp;

		response.setHeader("Content-Security-Policy",
				"default-src 'none'; style-src 'self' 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
		response.setHeader("X-Frame-Options", "DENY");
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setHeader("Referrer-Policy", "no-referrer");
		response.setHeader("Cache-Control", "no-store");

		if (isPublic(request) || loggedInUser(request) != null) {
			chain.doFilter(req, resp);
			return;
		}
		response.sendRedirect(LOGIN_PATH, HttpServletResponse.SC_SEE_OTHER);
	}

	/**
	 * The overview (exactly {@code /}), the status for monitoring, the login page, the style
	 * sheets and the help are readable without login.
	 */
	private static boolean isPublic(HttpServletRequest request) {
		return LOGIN_PATH.equals(request.getServletPath()) || OverviewServlet.PATH.equals(request.getRequestURI())
				|| StatusServlet.PATH.equals(request.getRequestURI()) || "/assets".equals(request.getServletPath())
				|| HelpServlet.PATH.equals(request.getServletPath());
	}

	static String loggedInUser(HttpServletRequest request) {
		HttpSession session = request.getSession(false);
		return session == null ? null : (String) session.getAttribute(SESSION_USER);
	}

}
