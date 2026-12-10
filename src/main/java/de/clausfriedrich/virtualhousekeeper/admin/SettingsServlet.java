package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** {@code /settings}: global settings of the housekeeper. */
class SettingsServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(SettingsServlet.class);

	static final String PATH = "/settings";

	private final String serverName;

	private final transient VariableRegistry registry;

	SettingsServlet(String serverName, VariableRegistry registry) {
		this.serverName = serverName;
		this.registry = registry;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		send(request, response, HttpServletResponse.SC_OK,
				request.getParameter("saved") != null ? "Saved." : null, null);
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		GlobalSettings settings = new GlobalSettings(request.getParameter("mcpEnabled") != null,
				request.getParameter("mcpMayChangeConfiguration") != null);
		try {
			registry.updateGlobal(settings);
		}
		catch (RuntimeException e) {
			log.error("Could not save the global settings: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
					"Could not save: " + e.getMessage());
			return;
		}
		log.info("Global settings changed by '{}'", AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error)
			throws IOException {
		GlobalSettings global = registry.global();
		Html.send(response, status, serverName + " – Settings", """
				<h1>Settings</h1>
				%s
				%s%s<form method="post" action="%s">
				<h2>AI access (MCP)</h2>
				<label class="check"><input type="checkbox" name="mcpEnabled"%s> \
				The AI may use the variable tools over MCP</label>
				<p class="muted">Off: list_variables, get_variable and set_variable answer with an error. \
				Which variables the AI may set is decided per variable on the Variables page.</p>
				<label class="check"><input type="checkbox" name="mcpMayChangeConfiguration"%s> \
				The AI may change the configuration over MCP</label>
				<p class="muted">No MCP tool changes the configuration yet; this switch is stored for later.</p>
				<button type="submit">Save</button>
				</form>""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), PATH, Html.checked(global.mcpEnabled()),
				Html.checked(global.mcpMayChangeConfiguration())));
	}

}
