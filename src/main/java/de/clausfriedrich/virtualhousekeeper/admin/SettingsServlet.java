package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.TimeZoneSetting;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarSettings;
import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.phone.Pushover;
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

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private final String serverName;

	private final transient VariableRegistry registry;

	/** The time zone in effect since the start. */
	private final ZoneId zone;

	/** {@code null} without calendar support (tests). */
	private final transient CalendarService calendar;

	/** {@code null} if Pushover is not configured. */
	private final transient Pushover phone;

	SettingsServlet(String serverName, VariableRegistry registry, ZoneId zone, CalendarService calendar,
			Pushover phone) {
		this.serverName = serverName;
		this.registry = registry;
		this.zone = zone;
		this.calendar = calendar;
		this.phone = phone;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		send(request, response, HttpServletResponse.SC_OK, registry.global().timeZone(),
				request.getParameter("saved") != null ? "Saved."
						: request.getParameter("sent") != null ? "Test message sent." : null, null, null);
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String aiWrite = request.getParameter("aiWrite");
		if (aiWrite != null) {
			changeAiWrite(request, response, aiWrite);
			return;
		}
		if (request.getParameter("phoneTest") != null) {
			sendTestMessage(request, response);
			return;
		}
		String enteredZone = request.getParameter("timeZone");
		String timeZone;
		try {
			timeZone = normalizeTimeZone(enteredZone);
		}
		catch (DateTimeException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, enteredZone, null,
					"Unknown time zone '" + enteredZone + "'. Use an ID such as Europe/Berlin, or leave it empty.",
					request);
			return;
		}
		if (calendar != null) {
			try {
				calendar.saveSettings(new CalendarSettings(
						CalendarSettings.parseDayStatus(request.getParameter("dayStatus")),
						request.getParameter("plannedName"), request.getParameter("aiMayWriteCalendar") != null));
			}
			catch (IllegalArgumentException e) {
				send(request, response, HttpServletResponse.SC_BAD_REQUEST, enteredZone, null,
						"Not saved: " + e.getMessage(), request);
				return;
			}
		}
		GlobalSettings old = registry.global();
		boolean mcpEnabled = request.getParameter("mcpEnabled") != null;
		// without MCP access the write access ends, so that switching MCP on again does not revive it
		GlobalSettings settings = new GlobalSettings(mcpEnabled,
				request.getParameter("mcpMayChangeConfiguration") != null, timeZone,
				request.getParameter("mcpMayReadLogs") != null, mcpEnabled ? old.aiWriteUntil() : null,
				request.getParameter("overviewTriggerSwitches") != null);
		try {
			registry.updateGlobal(settings);
		}
		catch (RuntimeException e) {
			log.error("Could not save the global settings: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, enteredZone, null,
					"Could not save: " + e.getMessage(), request);
			return;
		}
		String user = AdminFilter.loggedInUser(request);
		log.info("Global settings changed by '{}'", user);
		if (!Objects.equals(old.timeZone(), timeZone)) {
			registry.events().write(Event.of(EventGroup.ADMIN, "time_zone_changed")
				.withBy("admin")
				.withValues(old.timeZone(), timeZone)
				.withNote("takes effect after a restart"));
		}
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	/** Switches the write access of the AI on for 24 hours ({@code on}) or off at once ({@code off}). */
	private void changeAiWrite(HttpServletRequest request, HttpServletResponse response, String aiWrite)
			throws IOException {
		String user = AdminFilter.loggedInUser(request);
		try {
			switch (aiWrite) {
				case "on" -> {
					Instant until = registry.grantAiWrite("admin");
					log.info("Write access for the AI switched on by '{}' until {}", user, until);
				}
				case "off" -> {
					registry.revokeAiWrite("admin");
					log.info("Write access for the AI switched off by '{}'", user);
				}
				default -> {
					send(request, response, HttpServletResponse.SC_BAD_REQUEST, registry.global().timeZone(), null,
							"Unknown action.", null);
					return;
				}
			}
		}
		catch (RuntimeException e) {
			log.error("Could not change the write access of the AI: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, registry.global().timeZone(), null,
					"Could not save: " + e.getMessage(), null);
			return;
		}
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private void sendTestMessage(HttpServletRequest request, HttpServletResponse response) throws IOException {
		try {
			if (phone == null) {
				throw new IOException("Pushover is not configured.");
			}
			phone.sendNow(Instant.now(), "Testnachricht vom Housekeeper");
		}
		catch (IOException e) {
			log.warn("Test message to the phone not sent: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_BAD_GATEWAY, registry.global().timeZone(), null,
					"Test message not sent: " + e.getMessage(), null);
			return;
		}
		response.sendRedirect(PATH + "?sent", HttpServletResponse.SC_SEE_OTHER);
	}

	/** The section with the state of the messages to the phone and the test button. */
	private String phoneSection() {
		if (phone == null) {
			return """
					<h2>Messages to the phone</h2>
					<p>%s <strong>Not configured</strong>: set <code>PUSHOVER_TOKEN</code> and \
					<code>PUSHOVER_USER</code> and restart, see the help.</p>""".formatted(Html.dot("off"));
		}
		return """
				<h2>Messages to the phone</h2>
				<p>%s <strong>Pushover is configured.</strong> Which triggers send messages is set per trigger on \
				the Triggers page.</p>
				<form method="post" action="%s"><button type="submit" name="phoneTest" value="1">\
				Send a test message</button></form>""".formatted(Html.dot("ok"), PATH);
	}

	/** The section with the state of the write access and the button to change it. */
	private String aiWriteSection() {
		Instant until = registry.aiWriteUntil();
		String state;
		String button;
		if (until != null) {
			state = "<p>" + Html.dot("ok") + " <strong>On</strong> until " + Html.escape(TIME.format(until.atZone(zone)))
					+ ". Then it switches off by itself.</p>";
			button = """
					<button type="submit" name="aiWrite" value="off">Switch off now</button> 					<button type="submit" name="aiWrite" value="on" class="secondary">Again 24 hours from now</button>""";
		}
		else {
			state = "<p>" + Html.dot("off") + " <strong>Off</strong>: the AI may only read.</p>";
			button = "<button type=\"submit\" name=\"aiWrite\" value=\"on\">Switch on for 24 hours</button>";
		}
		String needsMcp = registry.global().mcpEnabled() ? ""
				: "\n<p class=\"error\">Has no effect while the first switch below (MCP access) is off.</p>";
		return """
				<h2>Write access for the AI</h2>
				%s%s
				<p class="muted">On: the AI may set variables (only those with "AI may set"), start and stop the \
				simulation and write calendars (only where that is allowed below or in the configuration). \
				After 24 hours it switches off by itself, also across a restart. Reading is not affected.</p>
				<form method="post" action="%s">%s</form>""".formatted(state, needsMcp, PATH, button);
	}

	/** The time zone ID to store, {@code null} for an empty field. */
	static String normalizeTimeZone(String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		return ZoneId.of(value.strip()).getId();
	}

	/** @param entered the request with the entered calendar fields, {@code null} for the stored ones */
	private void send(HttpServletRequest request, HttpServletResponse response, int status, String timeZoneField,
			String ok, String error, HttpServletRequest entered) throws IOException {
		GlobalSettings global = registry.global();
		ZoneId afterRestart = TimeZoneSetting.resolve(global.timeZone(), System.getenv(TimeZoneSetting.ENV_TZ), List.of())
			.zone();
		String pending = afterRestart.equals(zone) ? ""
				: "\n<p class=\"error\">After the next restart: " + Html.escape(afterRestart.getId()) + ".</p>";
		Html.send(response, status, serverName + " – Settings", """
				<h1>Settings</h1>
				%s
				%s%s%s
				%s
				<form method="post" action="%s">
				<h2>AI access (MCP)</h2>
				<label class="check"><input type="checkbox" name="mcpEnabled"%s> \
				The AI may use the variable tools over MCP</label>
				<p class="muted">Off: list_variables, get_variable and set_variable answer with an error. \
				Which variables the AI may set is decided per variable on the Variables page.</p>
				<label class="check"><input type="checkbox" name="mcpMayChangeConfiguration"%s> \
				The AI may change the configuration over MCP</label>
				<p class="muted">No MCP tool changes the configuration yet; this switch is stored for later.</p>
				<label class="check"><input type="checkbox" name="mcpMayReadLogs"%s> \
				The AI may read the log files over MCP</label>
				<p class="muted">The tool get_logs reads the operations log, the event log and the raw camera \
				log, so that errors can be discussed with the AI. Read-only; needs the first switch as well.</p>
				%s
				<h2>Overview</h2>
				<label class="check"><input type="checkbox" name="overviewTriggerSwitches"%s> \
				Trigger switches on the overview</label>
				<p class="muted">On: logged-in users see the triggers marked "Can be switched on the overview" \
				on the overview and can set them active or inactive there. An active trigger then runs as usual \
				by its times and conditions.</p>
				<h2>Time zone</h2>
				<label for="timeZone">Time zone of the triggers, the pages and the log files</label>
				<input id="timeZone" name="timeZone" value="%s" placeholder="e.g. Europe/Berlin">
				<p class="muted">In effect now: %s. A change takes effect after a restart of the housekeeper. \
				Empty: the environment variable TZ, otherwise Europe/Berlin.</p>%s
				<button type="submit">Save</button>
				</form>""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), aiWriteSection(), phoneSection(), PATH, Html.checked(global.mcpEnabled()),
				Html.checked(global.mcpMayChangeConfiguration()), Html.checked(global.mcpMayReadLogs()),
				calendarFields(entered), Html.checked(global.overviewTriggerSwitches()), Html.escape(timeZoneField == null ? "" : timeZoneField),
				Html.escape(zone.getId()), pending));
	}

	private String calendarFields(HttpServletRequest entered) {
		if (calendar == null) {
			return "";
		}
		CalendarSettings c = calendar.settings();
		String dayStatus = entered == null ? c.dayStatusText() : entered.getParameter("dayStatus");
		String planned = entered == null ? c.plannedName() : entered.getParameter("plannedName");
		boolean aiMayWrite = entered == null ? c.aiMayWrite() : entered.getParameter("aiMayWriteCalendar") != null;
		return """
				<label class="check"><input type="checkbox" name="aiMayWriteCalendar"%s> \
				The AI may write to the calendar</label>
				<p class="muted">The tools create_calendar_entry, update_calendar_entry and delete_calendar_entry \
				change the calendar (list_calendar_entries reads it with the first switch alone).</p>
				<h2>Calendar</h2>
				<label for="dayStatus">Day status: all-day entries and the variable they switch on for their days, \
				one per line as <code>Name = variable</code></label>
				<textarea id="dayStatus" name="dayStatus" rows="4" placeholder="Urlaub = presence.simulation">%s</textarea>
				<p class="muted">The variable is switched on at 00:00 of each day of the entry and off at 00:00 \
				after its last day. Switched off by hand (e.g. at the CCU), it stays off until midnight. Names \
				ignore upper and lower case. Only writable boolean variables.</p>
				<label for="plannedName">Name of the all-day entry that marks a day as planned</label>
				<input id="plannedName" name="plannedName" value="%s">
				<p class="muted">At 18:00 the housekeeper plans the next day from the own times of the calendar \
				triggers, unless that day has this entry (e.g. because the AI planned it); then it adds the \
				entry itself.</p>""".formatted(Html.checked(aiMayWrite), Html.escape(dayStatus), Html.escape(planned));
	}

}
