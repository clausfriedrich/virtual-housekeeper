package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.Duration;

import org.slf4j.Logger;

import de.clausfriedrich.virtualhousekeeper.http.TokenLockout;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * {@code /login}: GET shows the form, POST checks user and password. On success the old
 * session is discarded and a new one is created (new session ID, against session fixation).
 * A failed attempt is answered only after a delay, which slows down guessing. With a
 * {@link TokenLockout}, an address with too many failed logins gets 429 until its lock ends, without
 * its user and password being checked. The address is that of the connection: the admin interface
 * is not published through the Cloudflare Tunnel.
 */
class LoginServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(LoginServlet.class);

	private final transient Credentials credentials;

	private final String serverName;

	private final Duration failureDelay;

	private final transient TokenLockout lockout;

	LoginServlet(Credentials credentials, String serverName, Duration failureDelay) {
		this(credentials, serverName, failureDelay, null);
	}

	/** @param lockout locks addresses after failed logins, {@code null} for none */
	LoginServlet(Credentials credentials, String serverName, Duration failureDelay, TokenLockout lockout) {
		this.credentials = credentials;
		this.serverName = serverName;
		this.failureDelay = failureDelay;
		this.lockout = lockout;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		if (AdminFilter.loggedInUser(request) != null) {
			response.sendRedirect(StartPageServlet.PATH, HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		sendForm(response, HttpServletResponse.SC_OK, null);
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String address = request.getRemoteAddr();
		Duration locked = lockout == null ? null : lockout.lockedFor(address);
		if (locked != null) {
			long minutes = Math.max(1, (locked.toSeconds() + 59) / 60);
			log.warn("Refused admin login from {}: locked out after failed logins", address);
			response.setHeader("Retry-After", Long.toString(Math.max(1, locked.toSeconds())));
			sendForm(response, 429, "Too many failed logins from this address. Try again in " + minutes
					+ (minutes == 1 ? " minute." : " minutes."));
			return;
		}
		String user = request.getParameter("user");
		String password = request.getParameter("password");
		if (credentials.matches(user, password)) {
			if (lockout != null) {
				lockout.success(address);
			}
			HttpSession old = request.getSession(false);
			if (old != null) {
				old.invalidate();
			}
			request.getSession(true).setAttribute(AdminFilter.SESSION_USER, user);
			log.info("Admin login of '{}' from {}", user, address);
			response.sendRedirect(StartPageServlet.PATH, HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		log.warn("Failed admin login from {}", address);
		if (lockout != null && lockout.failure(address)) {
			log.warn("Address {} is locked out of the admin login after too many failed logins.", address);
		}
		try {
			Thread.sleep(failureDelay);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		sendForm(response, HttpServletResponse.SC_UNAUTHORIZED, "Wrong user name or password.");
	}

	private void sendForm(HttpServletResponse response, int status, String error) throws IOException {
		String errorHtml = error == null ? "" : "<p class=\"error\">" + Html.escape(error) + "</p>\n";
		Html.send(response, status, serverName + " – Login", """
				<h1>%s</h1>
				%s<form method="post" action="/login">
				<label for="user">User</label>
				<input id="user" name="user" autocomplete="username" required autofocus>
				<label for="password">Password</label>
				<input id="password" name="password" type="password" autocomplete="current-password" required>
				<button type="submit">Log in</button>
				</form>
				<p><a href="/">Back to the overview</a></p>""".formatted(Html.escape(serverName), errorHtml));
	}

}
