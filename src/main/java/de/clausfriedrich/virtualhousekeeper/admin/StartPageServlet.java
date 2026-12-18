package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** {@code GET /admin}: start page of the admin interface after login: version and a short status. */
class StartPageServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/admin";

	private final String serverName;

	private final String version;

	/** Newest CCU warnings shown on the start page. */
	static final int SHOWN_WARNINGS = 10;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final transient VariableRegistry registry;

	private final transient CcuStatus ccu;

	private final ZoneId zone;

	StartPageServlet(String serverName, String version, VariableRegistry registry, CcuStatus ccu) {
		this.serverName = serverName;
		this.version = version;
		this.registry = registry;
		this.ccu = ccu;
		this.zone = ZoneId.systemDefault();
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		GlobalSettings global = registry.global();
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Configuration", """
				<h1>%s</h1>
				%s
				<p>Version %s</p>
				<p>%d variable(s). MCP access to the variables: %s. Write access for the AI: %s.</p>
				%s""".formatted(Html.escape(serverName),
				Html.nav(AdminFilter.loggedInUser(request)), Html.escape(version), registry.list().size(),
				global.mcpEnabled() ? "on" : "off", aiWrite(), ccuSection()));
	}

	private String aiWrite() {
		Instant until = registry.aiWriteUntil();
		return until == null ? "off" : "on until " + TIME.format(until.atZone(zone));
	}

	private String ccuSection() {
		if (!ccu.enabled()) {
			return "<h2>CCU</h2><p class=\"muted\">Off: CCU_URL is not set.</p>";
		}
		String state;
		if (ccu.lastContact() == null) {
			state = ccu.reachable() ? "connected" : "not reached yet";
		}
		else {
			state = (ccu.reachable() ? "connected, last contact " : "not reachable, last contact ")
					+ TIME.format(ccu.lastContact().atZone(zone));
		}
		StringBuilder html = new StringBuilder("<h2>CCU</h2><p>").append(Html.escape(state)).append("</p>");
		List<CcuSync.Warning> warnings = ccu.warnings();
		if (warnings.isEmpty()) {
			html.append("<p class=\"muted\">No warnings.</p>");
		}
		else {
			html.append("<table><tr><th>Time</th><th>Variable</th><th>Warning</th></tr>");
			for (CcuSync.Warning w : warnings.subList(0, Math.min(SHOWN_WARNINGS, warnings.size()))) {
				html.append("<tr><td>").append(Html.escape(TIME.format(w.time().atZone(zone))))
					.append("</td><td>").append(Html.escape(w.key()))
					.append("</td><td>").append(Html.escape(w.message())).append("</td></tr>");
			}
			html.append("</table>");
		}
		return html.toString();
	}

}
