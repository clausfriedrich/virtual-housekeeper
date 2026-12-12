package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader.Entry;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader.Page;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /changes}: the event log of one day, chosen with a date field, newest first and in
 * pages of {@value #PAGE_SIZE}. Parameters: {@code day} (YYYY-MM-DD, default today), {@code group}
 * (one of the event groups, default all), {@code page} (from 1).
 */
class EventLogServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(EventLogServlet.class);

	static final String PATH = "/changes";

	static final int PAGE_SIZE = 200;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

	private final String serverName;

	private final transient EventLogReader reader;

	private final ZoneId zone;

	/** @param logDirectory directory of the daily files, {@code null} if there is none */
	EventLogServlet(String serverName, Path logDirectory, ZoneId zone) {
		this.serverName = serverName;
		this.reader = logDirectory == null ? null : new EventLogReader(logDirectory);
		this.zone = zone;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String error = null;
		LocalDate today = LocalDate.now(zone);
		LocalDate day = today;
		String dayParameter = request.getParameter("day");
		if (dayParameter != null && !dayParameter.isBlank()) {
			try {
				day = LocalDate.parse(dayParameter.strip());
			}
			catch (DateTimeParseException e) {
				error = "Invalid date '" + dayParameter + "', showing today.";
			}
		}
		EventGroup group = EventGroup.fromId(request.getParameter("group"));
		int pageNumber = 1;
		try {
			String p = request.getParameter("page");
			pageNumber = p == null || p.isBlank() ? 1 : Integer.parseInt(p.strip());
		}
		catch (NumberFormatException e) {
			// first page
		}

		String content;
		if (reader == null) {
			content = "<p class=\"muted\">No log directory configured.</p>";
		}
		else {
			try {
				List<LocalDate> days = reader.days();
				Page page = reader.read(day, group, pageNumber, PAGE_SIZE);
				content = dayLinks(days, day, group) + table(page, group);
			}
			catch (RuntimeException e) {
				log.warn("Cannot read the event log of {}: {}", day, e.getMessage());
				content = "";
				error = "Cannot read the event log: " + e.getMessage();
			}
		}

		StringBuilder options = new StringBuilder("<option value=\"\">All groups</option>");
		for (EventGroup g : EventGroup.values()) {
			options.append("<option value=\"").append(g.id()).append('"').append(g == group ? " selected" : "")
				.append('>').append(g.id()).append("</option>");
		}
		Html.send(response, error != null && content.isEmpty() ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR
				: HttpServletResponse.SC_OK, serverName + " – Event log", """
				<h1>Event log</h1>
				%s
				%s<form method="get" action="%s" class="row">
				<div><label for="day">Day</label><input type="date" id="day" name="day" value="%s" max="%s"></div>
				<div><label for="group">Group</label><select id="group" name="group">%s</select></div>
				<div><button type="submit">Show</button></div>
				</form>
				%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("error", error), PATH, day,
				today, options, content), true);
	}

	private static String dayLinks(List<LocalDate> days, LocalDate day, EventGroup group) {
		LocalDate previous = null;
		LocalDate next = null;
		for (LocalDate d : days) {
			if (d.isBefore(day)) {
				previous = d;
			}
			else if (d.isAfter(day) && next == null) {
				next = d;
			}
		}
		StringBuilder links = new StringBuilder("<p>");
		if (previous != null) {
			links.append("<a href=\"").append(Html.escape(url(previous, group, 1))).append("\">&larr; ")
				.append(previous).append("</a> ");
		}
		if (next != null) {
			links.append("<a href=\"").append(Html.escape(url(next, group, 1))).append("\">").append(next)
				.append(" &rarr;</a>");
		}
		return previous == null && next == null ? "" : links.append("</p>\n").toString();
	}

	private static String table(Page page, EventGroup group) {
		if (!page.fileExists()) {
			return "<p class=\"muted\">No event log for " + page.day() + ".</p>";
		}
		StringBuilder html = new StringBuilder();
		if (page.truncated()) {
			html.append("<p class=\"muted\">The file is very large; only its end was read.</p>\n");
		}
		if (page.skippedLines() > 0) {
			html.append("<p class=\"muted\">").append(page.skippedLines())
				.append(" line(s) skipped: unknown format version or not readable.</p>\n");
		}
		if (page.total() == 0) {
			return html.append("<p class=\"muted\">No events.</p>").toString();
		}
		html.append("<p class=\"muted\">").append(page.total()).append(" event(s), newest first");
		if (page.pageCount() > 1) {
			html.append(", page ").append(page.page()).append(" of ").append(page.pageCount());
		}
		html.append(".</p>\n<table>\n<tr><th>Time</th><th>Group</th><th>Event</th><th>By</th><th>Trigger</th>")
			.append("<th>Variable</th><th>Old value</th><th>New value</th><th>Details</th></tr>\n");
		for (Entry e : page.entries()) {
			html.append("<tr><td>").append(Html.escape(time(e.time())))
				.append("</td><td>").append(Html.escape(e.group()))
				.append("</td><td>").append(Html.escape(e.type()))
				.append("</td><td>").append(Html.escape(e.by()))
				.append("</td><td>").append(Html.escape(e.trigger()))
				.append("</td><td>").append(Html.escape(e.variable()))
				.append("</td><td>").append(Html.escape(e.oldValue()))
				.append("</td><td>").append(Html.escape(e.newValue()))
				.append("</td><td>").append(Html.escape(details(e)))
				.append("</td></tr>\n");
		}
		html.append("</table>\n");
		if (page.pageCount() > 1) {
			html.append("<p>");
			if (page.page() > 1) {
				html.append("<a href=\"").append(Html.escape(url(page.day(), group, page.page() - 1)))
					.append("\">&larr; Newer</a> ");
			}
			if (page.page() < page.pageCount()) {
				html.append("<a href=\"").append(Html.escape(url(page.day(), group, page.page() + 1)))
					.append("\">Older &rarr;</a>");
			}
			html.append("</p>\n");
		}
		return html.toString();
	}

	/** Clock time of the stamp as written (it carries its offset); the raw text if it cannot be read. */
	private static String time(String stamp) {
		if (stamp == null) {
			return "";
		}
		try {
			return TIME.format(OffsetDateTime.parse(stamp));
		}
		catch (DateTimeParseException e) {
			return stamp;
		}
	}

	private static String details(Entry e) {
		StringBuilder text = new StringBuilder();
		append(text, "camera", e.camera());
		append(text, "category", e.category());
		append(text, null, e.note());
		append(text, "operation", e.operationId());
		return text.toString();
	}

	private static void append(StringBuilder text, String label, String value) {
		if (value == null) {
			return;
		}
		if (!text.isEmpty()) {
			text.append("; ");
		}
		text.append(label == null ? value : label + " " + value);
	}

	private static String url(LocalDate day, EventGroup group, int page) {
		StringBuilder url = new StringBuilder(PATH).append("?day=").append(day);
		if (group != null) {
			url.append("&group=").append(URLEncoder.encode(group.id(), StandardCharsets.UTF_8));
		}
		if (page > 1) {
			url.append("&page=").append(page);
		}
		return url.toString();
	}

}
