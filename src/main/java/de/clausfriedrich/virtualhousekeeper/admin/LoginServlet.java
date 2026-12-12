package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

/**
 * {@code /login}: GET shows the form, POST checks user and password. On success the old
 * session is discarded and a new one is created (new session ID, against session fixation).
 * A failed attempt is answered only after a delay, which slows down guessing.
 */
class LoginServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(LoginServlet.class);

	private final transient Credentials credentials;

	private final String serverName;

	private final Duration failureDelay;

	LoginServlet(Credentials credentials, String serverName, Duration failureDelay) {
		this.credentials = credentials;
		this.serverName = serverName;
		this.failureDelay = failureDelay;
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
		String user = request.getParameter("user");
		String password = request.getParameter("password");
		if (credentials.matches(user, password)) {
			HttpSession old = request.getSession(false);
			if (old != null) {
				old.invalidate();
			}
			request.getSession(true).setAttribute(AdminFilter.SESSION_USER, user);
			log.info("Admin login of '{}' from {}", user, request.getRemoteAddr());
			response.sendRedirect(StartPageServlet.PATH, HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		log.warn("Failed admin login from {}", request.getRemoteAddr());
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
