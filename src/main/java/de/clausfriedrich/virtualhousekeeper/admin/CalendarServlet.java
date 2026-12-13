package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarException;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /calendar}: the entries of the calendar from yesterday to the day after tomorrow with what
 * each means, the warnings, and a form to create entries from the presets (calendar triggers, day
 * status names, the planned marker). Entries that do not repeat can be deleted.
 */
class CalendarServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(CalendarServlet.class);

	static final String PATH = "/calendar";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEE dd.MM. HH:mm", Locale.ENGLISH);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE dd.MM.", Locale.ENGLISH);

	private final String serverName;

	private final transient Housekeeper housekeeper;

	CalendarServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		send(request, response, HttpServletResponse.SC_OK, request.getParameter("saved") != null ? "Saved." : null,
				null);
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		CalendarService calendar = housekeeper.calendar();
		String action = request.getParameter("action");
		String user = AdminFilter.loggedInUser(request);
		try {
			if ("delete".equals(action)) {
				calendar.delete(request.getParameter("uid"));
			}
			else if ("refresh".equals(action)) {
				calendar.refresh();
			}
			else {
				String note = request.getParameter("note");
				calendar.create(request.getParameter("name"), dateTime(request, "start"), dateTime(request, "end"),
						date(request, "firstDay"), date(request, "lastDay"),
						"Entered by " + user + " in the housekeeper" + (note == null || note.isBlank() ? "." : ": " + note));
			}
		}
		catch (IllegalArgumentException | IllegalStateException | CalendarException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage());
			return;
		}
		log.info("Calendar {} by '{}'", action == null ? "create" : action, user);
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private static LocalDateTime dateTime(HttpServletRequest r, String name) {
		String v = r.getParameter(name);
		try {
			return v == null || v.isBlank() ? null : LocalDateTime.parse(v.strip());
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("'" + v + "' is not a date and time.");
		}
	}

	private static LocalDate date(HttpServletRequest r, String name) {
		String v = r.getParameter(name);
		try {
			return v == null || v.isBlank() ? null : LocalDate.parse(v.strip());
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("'" + v + "' is not a date.");
		}
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error)
			throws IOException {
		CalendarService calendar = housekeeper.calendar();
		String body;
		if (calendar == null || !calendar.enabled()) {
			body = """
					<p class="muted">No calendar is configured. Set CALENDAR_USER (Apple ID), CALENDAR_PASSWORD \
					(app-specific password) and CALENDAR_NAME (e.g. Family) and restart the housekeeper.</p>""";
		}
		else {
			body = state(calendar) + entries(calendar) + form(calendar);
		}
		Html.send(response, status, serverName + " – Calendar", """
				<h1>Calendar</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String state(CalendarService calendar) {
		CalendarService.Status s = calendar.status();
		ZoneId zone = housekeeper.zone();
		StringBuilder html = new StringBuilder("<p>Calendar <strong>").append(Html.escape(s.calendarName()))
			.append("</strong> · ")
			.append(s.error() != null ? "not readable"
					: s.lastSuccess() == null ? "not read yet"
							: "read " + Html.escape(TIME.format(s.lastSuccess().atZone(zone))))
			.append(" · read every 15 minutes</p>\n")
			.append("<form method=\"post\" action=\"").append(PATH)
			.append("\"><input type=\"hidden\" name=\"action\" value=\"refresh\"><button type=\"submit\">Read now"
					+ "</button></form>\n");
		for (String w : s.warnings()) {
			html.append(Html.message("warning", w));
		}
		return html.toString();
	}

	private String entries(CalendarService calendar) {
		ZoneId zone = housekeeper.zone();
		StringBuilder rows = new StringBuilder();
		for (CalendarEntry e : calendar.entries()) {
			CalendarService.Classified c = calendar.classify(e);
			String when = e.allDay()
					? DAY.format(e.firstDay()) + (e.lastDay().equals(e.firstDay()) ? "" : " – " + DAY.format(e.lastDay()))
					: TIME.format(e.start().atZone(zone)) + " – " + TIME.format(e.end().atZone(zone));
			String meaning = switch (c.kind()) {
				case DAY_STATUS -> "day status: " + c.target() + " on";
				case TRIGGER -> "plays trigger " + housekeeper.triggers().get(c.target()).map(Trigger::name).orElse("?");
				case PLANNED -> "day is planned";
				case INFO -> "information";
				case IGNORED -> "ignored: " + c.problem();
			};
			String delete = e.recurring() ? "<span class=\"muted\">repeats</span>" : """
					<form method="post" action="%s" class="inline"><input type="hidden" name="action" value="delete">\
					<input type="hidden" name="uid" value="%s"><button type="submit">Delete</button></form>"""
				.formatted(PATH, Html.escape(e.uid()));
			rows.append("<tr><td>").append(Html.escape(when)).append("</td><td>").append(Html.escape(e.title()))
				.append("</td><td>").append(Html.escape(meaning)).append("</td><td>")
				.append(Html.escape(e.description())).append("</td><td>").append(delete).append("</td></tr>\n");
		}
		return "<h2>Entries from yesterday to the day after tomorrow</h2>\n" + (rows.isEmpty()
				? "<p class=\"muted\">No entries.</p>"
				: """
						<table>
						<tr><th>When</th><th>Title</th><th>Meaning</th><th>Description</th><th></th></tr>
						%s</table>""".formatted(rows));
	}

	private String form(CalendarService calendar) {
		StringBuilder options = new StringBuilder();
		for (Trigger t : housekeeper.triggers().list()) {
			if (t.calendar()) {
				options.append("<option value=\"").append(Html.escape(t.name())).append("\">Trigger: ")
					.append(Html.escape(t.name())).append("</option>");
			}
		}
		for (String name : calendar.settings().dayStatus().keySet()) {
			options.append("<option value=\"").append(Html.escape(name)).append("\">Day status: ")
				.append(Html.escape(name)).append("</option>");
		}
		String planned = calendar.settings().plannedName();
		options.append("<option value=\"").append(Html.escape(planned)).append("\">Planned marker: ")
			.append(Html.escape(planned)).append("</option>");
		return """
				<h2>New entry</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="create">
				<label>What<select name="name">%s</select></label>
				<fieldset><legend>Trigger: start and end</legend><div class="row">
				<label>Start<input type="datetime-local" name="start"></label>
				<label>End<input type="datetime-local" name="end"></label>
				</div></fieldset>
				<fieldset><legend>Day status or planned marker: days</legend><div class="row">
				<label>First day<input type="date" name="firstDay"></label>
				<label>Last day<input type="date" name="lastDay"></label>
				</div></fieldset>
				<label>Note<input name="note"></label>
				<p class="muted">The housekeeper writes the title (TR: and the trigger's name for a trigger). \
				Calendar triggers are marked on the Triggers page, day status names in the Settings. Entries \
				can also be made in the calendar app.</p>
				<button type="submit">Create entry</button>
				</form>""".formatted(PATH, options);
	}

}
