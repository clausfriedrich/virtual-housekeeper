package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** {@code GET /}: start page of the admin interface after login: version and a short status. */
class StartPageServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private final String serverName;

	private final String version;

	private final transient VariableRegistry registry;

	StartPageServlet(String serverName, String version, VariableRegistry registry) {
		this.serverName = serverName;
		this.version = version;
		this.registry = registry;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		GlobalSettings global = registry.global();
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Configuration", """
				<h1>%s</h1>
				%s
				<p>Version %s</p>
				<p>%d variable(s). MCP access to the variables: %s.</p>""".formatted(Html.escape(serverName),
				Html.nav(AdminFilter.loggedInUser(request)), Html.escape(version), registry.list().size(),
				global.mcpEnabled() ? "on" : "off"));
	}

}
