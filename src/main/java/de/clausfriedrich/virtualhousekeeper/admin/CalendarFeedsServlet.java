package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeed;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeeds;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /calendar-feeds}: the calendars read from an address with their state, and the form that says per
 * calendar what happens with its entries. The list shows only the server of an address, the form all of it.
 */
class CalendarFeedsServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(CalendarFeedsServlet.class);

	static final String PATH = "/calendar-feeds";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	/** What the form shows; as typed, so that nothing is lost after an error. */
	private record Form(String id, String name, String url, boolean onOverview, boolean aiMayRead, boolean remind,
			String remindDaysBefore, String remindTime) {

		static final Form EMPTY = new Form(null, "", "", false, false, false, "1",
				CalendarFeeds.DEFAULT_REMIND_TIME.toString());
	}

	private final String serverName;

	private final transient Housekeeper housekeeper;

	CalendarFeedsServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		CalendarFeeds feeds = housekeeper.calendarFeeds();
		String edit = request.getParameter("edit");
		CalendarFeed f = edit == null || feeds == null ? null : feeds.feed(edit);
		String ok = request.getParameter("saved") != null ? "Saved. A new address is read within half a minute."
				: request.getParameter("deleted") != null ? "Deleted."
						: request.getParameter("fetching") != null
								? "The calendars are read within half a minute, then reload the page." : null;
		send(request, response, HttpServletResponse.SC_OK, ok, null, f == null ? Form.EMPTY
				: new Form(f.id(), f.name(), f.url(), f.onOverview(), f.aiMayRead(), f.remind(),
						String.valueOf(f.remindDaysBefore()), f.remindTime().toString()));
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		CalendarFeeds feeds = housekeeper.calendarFeeds();
		if (feeds == null) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not available.", Form.EMPTY);
			return;
		}
		String action = request.getParameter("action");
		String result = "saved";
		Form form = Form.EMPTY;
		try {
			if ("fetch".equals(action)) {
				feeds.requestFetch();
				result = "fetching";
			}
			else if ("delete".equals(action)) {
				feeds.delete(request.getParameter("id"));
				result = "deleted";
			}
			else {
				String id = request.getParameter("id");
				form = new Form(id == null || id.isBlank() ? null : id, request.getParameter("name"),
						request.getParameter("url"), request.getParameter("onOverview") != null,
						request.getParameter("aiMayRead") != null, request.getParameter("remind") != null,
						request.getParameter("remindDaysBefore"), request.getParameter("remindTime"));
				if (form.id() != null && feeds.feed(form.id()) == null) {
					throw new IllegalArgumentException("The calendar does not exist any more.");
				}
				feeds.save(new CalendarFeed(form.id() == null ? UUID.randomUUID().toString() : form.id(), form.name(),
						form.url(), form.onOverview(), form.aiMayRead(), form.remind(), days(form.remindDaysBefore()),
						time(form.remindTime())));
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage(), form);
			return;
		}
		log.info("Calendar feeds: {} by '{}'", result, AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?" + result, HttpServletResponse.SC_SEE_OTHER);
	}

	private static int days(String text) {
		try {
			return Integer.parseInt(text == null ? "" : text.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("The days before must be a whole number.");
		}
	}

	private static LocalTime time(String text) {
		try {
			return LocalTime.parse(text == null ? "" : text.strip());
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("The time must look like 18:00.");
		}
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			Form form) throws IOException {
		CalendarFeeds feeds = housekeeper.calendarFeeds();
		Html.send(response, status, serverName + " – Calendar feeds", """
				<h1>Calendar feeds</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error),
				feeds == null ? "<p class=\"muted\">Not available.</p>" : list(feeds) + form(feeds, form)), true);
	}

	private static String list(CalendarFeeds feeds) {
		StringBuilder html = new StringBuilder("<p class=\"muted\">Calendars that are offered under an address (ICS), "
				+ "e.g. waste collection or school holidays. They are read every 6 hours and switch nothing.</p>\n");
		if (feeds.feeds().isEmpty()) {
			return html.append("<p>No calendars yet.</p>\n").toString();
		}
		html.append("<form method=\"post\" action=\"")
			.append(PATH)
			.append("\"><input type=\"hidden\" name=\"action\" value=\"fetch\"><button type=\"submit\" "
					+ "class=\"secondary outline\" style=\"width:auto\">Read now</button></form>\n"
					+ "<div class=\"scroll\"><table><tr><th>Calendar</th><th>Server</th><th>State</th>"
					+ "<th>Next entry</th><th>Used for</th><th></th></tr>");
		for (CalendarFeed f : feeds.feeds()) {
			html.append("<tr><td>").append(Html.escape(f.name()))
				.append("</td><td>").append(Html.escape(f.host()))
				.append("</td><td>").append(state(feeds, feeds.state(f.id())))
				.append("</td><td>").append(next(feeds, f))
				.append("</td><td>").append(Html.escape(uses(f)))
				.append("</td><td><a href=\"").append(PATH).append("?edit=").append(Html.escape(f.id()))
				.append("#feed\">Edit</a> <form class=\"inline\" method=\"post\" action=\"").append(PATH)
				.append("\"><input type=\"hidden\" name=\"action\" value=\"delete\"><input type=\"hidden\" name=\"id\" value=\"")
				.append(Html.escape(f.id()))
				.append("\"><button type=\"submit\" class=\"secondary outline\" style=\"padding:.1rem .5rem;width:auto\">"
						+ "Delete</button></form></td></tr>");
		}
		return html.append("</table></div>\n").toString();
	}

	private static String state(CalendarFeeds feeds, CalendarFeeds.State s) {
		if (s.error() != null) {
			return Html.dot("warn") + "not readable: " + Html.escape(s.error()) + "<br><small class=\"muted\">"
					+ (s.lastSuccess() == null ? "never read since the start"
							: "last read " + time(feeds, s.lastSuccess()) + ", its entries stay in use") + "</small>";
		}
		if (s.lastSuccess() == null) {
			return Html.dot("off") + "not read yet";
		}
		return Html.dot("ok") + s.entries().size() + (s.entries().size() == 1 ? " entry" : " entries") + "<br><small class=\"muted\">read "
				+ time(feeds, s.lastSuccess())
				+ (s.skipped() == 0 ? "" : ", " + s.skipped() + " event(s) could not be read") + "</small>";
	}

	private static String time(CalendarFeeds feeds, Instant t) {
		return TIME.format(t.atZone(feeds.zone()));
	}

	private static String next(CalendarFeeds feeds, CalendarFeed f) {
		return feeds.entries(x -> x.id().equals(f.id()), feeds.today(), feeds.today().plusDays(CalendarFeeds.DAYS_AHEAD))
			.stream()
			.filter(d -> !feeds.firstDay(d.entry()).isBefore(feeds.today()))
			.findFirst()
			.map(d -> feeds.firstDay(d.entry()) + " " + Html.escape(d.entry().title()))
			.orElse("");
	}

	private static String uses(CalendarFeed f) {
		List<String> uses = new ArrayList<>();
		if (f.onOverview()) {
			uses.add("overview");
		}
		if (f.remind()) {
			uses.add("reminder " + (f.remindDaysBefore() == 0 ? "on the day" : f.remindDaysBefore() == 1 ? "the day before"
					: f.remindDaysBefore() + " days before") + " at " + f.remindTime());
		}
		if (f.aiMayRead()) {
			uses.add("AI");
		}
		return uses.isEmpty() ? "nothing" : String.join(", ", uses);
	}

	private static String form(CalendarFeeds feeds, Form f) {
		boolean edit = f.id() != null;
		StringBuilder days = new StringBuilder();
		for (int d = 0; d <= CalendarFeed.MAX_DAYS_BEFORE; d++) {
			days.append("<option value=\"").append(d).append('"')
				.append(String.valueOf(d).equals(f.remindDaysBefore()) ? " selected" : "").append('>')
				.append(d == 0 ? "On the day" : d == 1 ? "The day before" : d + " days before").append("</option>");
		}
		return """
				<h2 id="feed">%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="save">
				<input type="hidden" name="id" value="%s">
				<label>Name<input name="name" value="%s" maxlength="60" placeholder="Abfall" required></label>
				<label>Address<input name="url" value="%s" placeholder="https:// or webcal://" autocomplete="off" required></label>
				<p class="muted">Anyone who knows the address can read the calendar. It is kept in the data directory and \
				shown only in this form.</p>
				<label class="check"><input type="checkbox" name="onOverview" value="true"%s> Show the next dates on the \
				overview (readable without login in the home network)</label>
				<label class="check"><input type="checkbox" name="aiMayRead" value="true"%s> The AI may read the entries</label>
				<label class="check"><input type="checkbox" name="remind" value="true"%s> Send a reminder to the phone</label>
				%s<div class="row">
				<label>When<select name="remindDaysBefore">%s</select></label>
				<label>Time<input name="remindTime" type="time" value="%s" required></label>
				</div>
				<button type="submit">%s</button>%s
				</form>""".formatted(edit ? "Edit calendar" : "New calendar", PATH, Html.escape(edit ? f.id() : ""),
				Html.escape(f.name()), Html.escape(f.url()), Html.checked(f.onOverview()), Html.checked(f.aiMayRead()),
				Html.checked(f.remind()),
				feeds.phoneConfigured() ? ""
						: "<p class=\"warning\">Pushover is not configured, so no reminders are sent. See <a href=\"/help/phone-messages\">"
								+ "Messages to the phone</a>.</p>\n",
				days, Html.escape(f.remindTime()), edit ? "Save" : "Add",
				edit ? " <a href=\"" + PATH + "\">Cancel</a>" : "");
	}

}
