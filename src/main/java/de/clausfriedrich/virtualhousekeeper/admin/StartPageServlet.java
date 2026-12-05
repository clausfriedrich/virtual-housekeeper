package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /}: start page of the admin interface after login. Placeholder until there are
 * settings to configure.
 */
class StartPageServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private final String serverName;

	private final String version;

	StartPageServlet(String serverName, String version) {
		this.serverName = serverName;
		this.version = version;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Configuration", """
				<h1>%s</h1>
				<p>Version %s</p>
				<p class="muted">There are no settings yet.</p>
				<form method="post" action="/logout">
				<p class="muted">Logged in as %s</p>
				<button type="submit">Log out</button>
				</form>""".formatted(Html.escape(serverName), Html.escape(version),
				Html.escape(AdminFilter.loggedInUser(request))));
	}

}
