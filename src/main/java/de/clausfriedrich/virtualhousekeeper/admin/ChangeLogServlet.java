package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import de.clausfriedrich.virtualhousekeeper.variables.ChangeLogEntry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** {@code GET /changes}: the newest entries of the change log. */
class ChangeLogServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/changes";

	static final int LIMIT = 200;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z");

	private final String serverName;

	private final transient VariableRegistry registry;

	private final ZoneId zone;

	ChangeLogServlet(String serverName, VariableRegistry registry, ZoneId zone) {
		this.serverName = serverName;
		this.registry = registry;
		this.zone = zone;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		List<ChangeLogEntry> entries = registry.changeLog().newest(LIMIT);
		StringBuilder rows = new StringBuilder();
		for (ChangeLogEntry e : entries) {
			rows.append("<tr><td>").append(Html.escape(TIME.format(e.time().atZone(zone))))
				.append("</td><td>").append(Html.escape(e.key()))
				.append("</td><td>").append(Html.escape(e.source().name()))
				.append("</td><td>").append(Html.escape(e.oldValue()))
				.append("</td><td>").append(Html.escape(e.newValue()))
				.append("</td></tr>\n");
		}
		String table = entries.isEmpty() ? "<p class=\"muted\">No changes yet.</p>" : """
				<p class="muted">The newest %d entries, newest first.</p>
				<table>
				<tr><th>Time</th><th>Variable</th><th>Source</th><th>Old value</th><th>New value</th></tr>
				%s</table>""".formatted(LIMIT, rows);
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Change log", """
				<h1>Change log</h1>
				%s
				%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), table), true);
	}

}
