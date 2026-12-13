package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import de.clausfriedrich.virtualhousekeeper.status.StatusServlet;
import de.clausfriedrich.virtualhousekeeper.status.SystemStatus;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /}: overview readable without login, meant for the home network only (never route
 * this port through the Cloudflare Tunnel). Shows only public variables, grouped, with their
 * state towards the CCU, and on top the warnings about public variables and whether the CCU is
 * reachable, at the bottom the state of the parts (as {@code /status}). Reloads itself every {@value #REFRESH_SECONDS} seconds. Links to the admin login.
 */
class OverviewServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/";

	static final int REFRESH_SECONDS = 10;

	/** Newest warnings shown on the overview. */
	static final int SHOWN_WARNINGS = 10;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final String serverName;

	private final transient VariableRegistry registry;

	private final transient CcuStatus ccu;

	private final transient SystemStatus status;

	private final ZoneId zone;

	OverviewServlet(String serverName, VariableRegistry registry, CcuStatus ccu, SystemStatus status) {
		this.serverName = serverName;
		this.registry = registry;
		this.ccu = ccu;
		this.status = status;
		this.zone = ZoneId.systemDefault();
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		List<Variable> visible = registry.list()
			.stream()
			.filter(v -> v.definition().visibility() == Visibility.PUBLIC)
			.toList();
		String user = AdminFilter.loggedInUser(request);
		String account = user == null ? "<p><a href=\"/login\">Sign in</a></p>"
				: "<p class=\"muted\">Logged in as " + Html.escape(user) + " · <a href=\"" + StartPageServlet.PATH
						+ "\">Admin</a></p>";
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Overview", """
				<h1>%s</h1>
				%s
				%s%s
				%s""".formatted(Html.escape(serverName), account, warnings(visible), variables(visible), system()), true,
				REFRESH_SECONDS);
	}

	/** CCU outage and the warnings about public variables, newest first. */
	private String warnings(List<Variable> visible) {
		StringBuilder html = new StringBuilder();
		if (ccu.enabled() && !ccu.reachable()) {
			html.append("<p class=\"warning\">The CCU is not reachable")
				.append(ccu.lastContact() == null ? ""
						: " (last contact " + Html.escape(TIME.format(ccu.lastContact().atZone(zone))) + ")")
				.append(".</p>\n");
		}
		Set<String> keys = visible.stream().map(v -> v.definition().key()).collect(Collectors.toSet());
		List<CcuSync.Warning> shown = ccu.warnings()
			.stream()
			.filter(w -> keys.contains(w.key()))
			.limit(SHOWN_WARNINGS)
			.toList();
		if (!shown.isEmpty()) {
			html.append("<table class=\"warning\"><tr><th>Time</th><th>Variable</th><th>Warning</th></tr>");
			for (CcuSync.Warning w : shown) {
				html.append("<tr><td>")
					.append(Html.escape(TIME.format(w.time().atZone(zone))))
					.append("</td><td>")
					.append(Html.escape(w.key()))
					.append("</td><td>")
					.append(Html.escape(w.message()))
					.append("</td></tr>");
			}
			html.append("</table>\n");
		}
		return html.toString();
	}

	/** One table per group, groups and variables sorted by name. */
	private String variables(List<Variable> visible) {
		if (visible.isEmpty()) {
			return "<p class=\"muted\">No public variables.</p>";
		}
		Map<String, List<Variable>> groups = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		for (Variable v : visible) {
			groups.computeIfAbsent(v.definition().group(), g -> new ArrayList<>()).add(v);
		}
		StringBuilder html = new StringBuilder();
		groups.forEach((group, list) -> {
			list.sort(Comparator.comparing(v -> v.definition().key()));
			html.append("<h2>").append(Html.escape(group.isEmpty() ? "Other" : group)).append("</h2>\n");
			// Same column widths in every group
			html.append("<table style=\"table-layout:fixed\"><tr><th style=\"width:25%\">Variable</th>"
					+ "<th style=\"width:15%\">Value</th><th style=\"width:15%\">CCU</th><th>Description</th></tr>");
			for (Variable v : list) {
				VariableDefinition d = v.definition();
				String value = v.displayValue() + (d.unit().isEmpty() || v.displayValue().isEmpty() ? "" : " " + d.unit());
				html.append("<tr><td>")
					.append(Html.escape(d.key()))
					.append("</td><td>")
					.append(Html.escape(value))
					.append("</td><td>")
					.append(Html.escape(ccuState(v)))
					.append("</td><td>")
					.append(Html.escape(d.description()))
					.append("</td></tr>");
			}
			html.append("</table>\n");
		});
		return html.toString();
	}

	/** The checks of {@code /status}, one row per part, below the variables. */
	private String system() {
		SystemStatus.Report report = status.report();
		StringBuilder html = new StringBuilder("<h2>System</h2>\n<p>Overall: <strong>")
			.append(Html.escape(report.level().id()))
			.append("</strong> · started ")
			.append(Html.escape(TIME.format(report.startedAt().atZone(zone))))
			.append(" · <a href=\"")
			.append(StatusServlet.PATH)
			.append("\">JSON</a></p>\n");
		html.append("<table style=\"table-layout:fixed\"><tr><th style=\"width:25%\">Part</th>"
				+ "<th style=\"width:15%\">State</th><th>Details</th></tr>");
		for (SystemStatus.Check check : report.checks()) {
			html.append("<tr")
				.append(check.level() == SystemStatus.Level.OK ? "" : " class=\"warning\"")
				.append("><td>")
				.append(Html.escape(PART_NAMES.getOrDefault(check.name(), check.name())))
				.append("</td><td>")
				.append(Html.escape(check.level().id()))
				.append("</td><td>")
				.append(Html.escape(check.message()))
				.append("</td></tr>");
		}
		html.append("</table>\n");
		return html.toString();
	}

	private static final Map<String, String> PART_NAMES = Map.of("scheduler", "Trigger scheduler", "ccu", "CCU",
			"webhook", "Camera webhook", "dataDirectory", "Data directory", "historian", "CCU-Historian", "calendar",
			"Calendar", "openMeteo", "Open-Meteo");

	/** State towards the CCU: empty if the variable is not sent to the CCU. */
	private String ccuState(Variable v) {
		if (!v.settings().sendToCcu() || !ccu.enabled()) {
			return "";
		}
		return ccu.status(v.definition().key())
			.map(s -> switch (s.state()) {
				case SYNCHRONIZED -> "in sync";
				case NOT_SYNCHRONIZED -> "not in sync";
				case ERROR -> "error";
			})
			.orElse("not checked yet");
	}

}
