package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.DataPoint;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.LatestValue;
import de.clausfriedrich.virtualhousekeeper.presence.AutomaticSimulation;
import de.clausfriedrich.virtualhousekeeper.presence.MacAddress;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceService;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Phone;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Sensor;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /presence}: whether anybody is at home and why, the watched phones with their MAC addresses,
 * the motion sensors and outer doors chosen from the CCU-Historian, the times, and the automatic start
 * of the presence simulation.
 */
class PresenceServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(PresenceServlet.class);

	static final String PATH = "/presence";

	/** A sensor without a message for this long is marked. */
	static final Duration SILENT = Duration.ofDays(7);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss");

	private final String serverName;

	private final transient Housekeeper housekeeper;

	PresenceServlet(String serverName, Housekeeper housekeeper) {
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
		PresenceService presence = housekeeper.presence();
		if (presence == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		String action = p(request, "action");
		try {
			if (action.equals("automatic") && presence.automatic() != null) {
				presence.automatic().saveSettings(new AutomaticSimulation.Settings(request.getParameter("enabled") != null,
						minutes(p(request, "waitHours")), request.getParameter("notifyPhone") != null));
			}
			else {
				presence.saveSettings(apply(presence.settings(), action, request));
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage());
			return;
		}
		catch (RuntimeException e) {
			log.error("Could not save the presence settings: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
					"Could not save: " + e.getMessage());
			return;
		}
		log.info("Presence settings changed ({}) by '{}'", action, AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	/** The settings after one form; further checks follow in the service. */
	private PresenceSettings apply(PresenceSettings s, String action, HttpServletRequest r) {
		List<Phone> phones = new ArrayList<>(s.phones());
		switch (action) {
			case "addPhone" -> {
				phones.add(new Phone(p(r, "name").strip(), null, macs(p(r, "macs"))));
				return s.withPhones(phones);
			}
			case "savePhone", "deletePhone" -> {
				int index = -1;
				for (int i = 0; i < phones.size(); i++) {
					if (phones.get(i).variable().equals(p(r, "variable"))) {
						index = i;
					}
				}
				if (index < 0) {
					throw new IllegalArgumentException("This phone no longer exists.");
				}
				if (action.equals("deletePhone")) {
					phones.remove(index);
				}
				else {
					phones.set(index, new Phone(p(r, "name").strip(), phones.get(index).variable(), macs(p(r, "macs"))));
				}
				return s.withPhones(phones);
			}
			case "sensors" -> {
				return s.withSensors(sensors(r, "motion", s.motion()), sensors(r, "door", s.doors()));
			}
			case "times" -> {
				return s.withTimes(number(r, "interval", "The interval"), number(r, "phoneAway", "The time"),
						number(r, "quiet", "The quiet time"));
			}
			default -> throw new IllegalArgumentException("Unknown action '" + action + "'.");
		}
	}

	private static List<String> macs(String text) {
		List<String> result = new ArrayList<>();
		for (String part : text.strip().split("[\\s,;]+")) {
			if (!part.isEmpty()) {
				result.add(MacAddress.parse(part).orElseThrow(() -> new IllegalArgumentException(
						"'" + part + "' is not a MAC address like AA-BB-CC-DD-EE-FF.")));
			}
		}
		return result;
	}

	/** The ticked data points and the one typed or chosen in the field below. */
	private List<Sensor> sensors(HttpServletRequest r, String field, List<Sensor> before) {
		List<Long> ids = new ArrayList<>();
		String[] ticked = r.getParameterValues(field);
		for (String id : ticked == null ? new String[0] : ticked) {
			ids.add(HistorianDataPoints.id(id));
		}
		Long other = HistorianDataPoints.id(p(r, field + "Other"));
		if (other != null && !ids.contains(other)) {
			ids.add(other);
		}
		Map<Long, DataPoint> known = new LinkedHashMap<>();
		if (!ids.isEmpty()) {
			HistorianDataPoints.of(housekeeper.trends()).list().forEach(d -> known.put(d.id(), d));
		}
		List<Sensor> result = new ArrayList<>();
		for (Long id : ids) {
			DataPoint d = known.get(id);
			if (d != null && d.iseName().startsWith("SysVar.")) {
				throw new IllegalArgumentException("'" + TrendService.label(d) + "' is a system variable, not a sensor: "
						+ "programs or the housekeeper itself may set it, which would feign presence.");
			}
			if (id < 0) {
				throw new IllegalArgumentException("The data point " + id + " is computed, not a sensor.");
			}
			String name = d != null ? TrendService.label(d)
					: before.stream().filter(s -> s.id() == id).map(Sensor::name).findFirst().orElse("Data point " + id);
			result.add(new Sensor(id, name));
		}
		return result;
	}

	/** Hours like {@code 2} or {@code 1.5} in minutes; {@code 1,5} is understood, too. */
	private static int minutes(String hours) {
		try {
			return new BigDecimal(hours.strip().replace(',', '.')).multiply(BigDecimal.valueOf(60))
				.setScale(0, RoundingMode.HALF_UP)
				.intValueExact();
		}
		catch (ArithmeticException | NumberFormatException e) {
			throw new IllegalArgumentException("The time until the simulation starts must be a number of hours, e.g. 2 or 1.5.");
		}
	}

	private static int number(HttpServletRequest r, String field, String what) {
		try {
			return Integer.parseInt(p(r, field).strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(what + " must be a whole number.");
		}
	}

	private static String p(HttpServletRequest r, String name) {
		String value = r.getParameter(name);
		return value == null ? "" : value;
	}

	// --- page ------------------------------------------------------------------------------------

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error)
			throws IOException {
		PresenceService presence = housekeeper.presence();
		String body = presence == null ? "<p class=\"muted\">Not available.</p>"
				: now(presence.status()) + automatic(presence.automatic()) + phones(presence) + sensors(presence) + times(presence.settings());
		Html.send(response, status, serverName + " – Presence", """
				<h1>Presence</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String now(PresenceService.Status s) {
		StringBuilder html = new StringBuilder("<h2>Now</h2>\n");
		if (!s.active()) {
			return html.append("<p class=\"muted\">Off: add a phone, or choose motion sensors and outer doors. The result "
					+ "goes to the variable <code>" + PresenceService.TARGET + "</code>.</p>\n").toString();
		}
		if (s.problem() != null) {
			html.append(Html.message("warning", "The result is not written: " + s.problem() + "."));
		}
		source(html, "Omada controller", "OMADA_URL", s.phones());
		source(html, "CCU-Historian", "HISTORIAN_MCP_URL", s.sensors());
		if (s.atHome() == null) {
			html.append("<p>").append(Html.dot("off")).append("<strong>Not known yet</strong></p>\n");
		}
		else {
			html.append("<p>").append(Html.dot(s.atHome() ? "ok" : "warn")).append("<strong>")
				.append(s.atHome() ? "Somebody is at home" : "Nobody is at home").append("</strong> since ")
				.append(time(s.since())).append("<br>").append(Html.escape(s.reason())).append("</p>\n");
		}
		if (s.checkUntil() != null) {
			html.append("<p class=\"muted\">An outer door was closed: without new motion, sensors and doors say \"nobody\" at ")
				.append(time(s.checkUntil())).append(".</p>\n");
		}
		if (!s.otherHolders().isEmpty()) {
			html.append("<p class=\"muted\"><code>" + PresenceService.TARGET + "</code> is also held by ")
				.append(Html.escape(String.join(", ", s.otherHolders()))).append(".</p>\n");
		}
		return html.toString();
	}

	private String automatic(AutomaticSimulation automatic) {
		if (automatic == null) {
			return "";
		}
		AutomaticSimulation.Settings s = automatic.settings();
		AutomaticSimulation.Status now = automatic.status();
		String dot = switch (now.state()) {
			case RUNNING, RUNNING_OTHERWISE -> "ok";
			case INCOMPLETE, UNREADABLE -> "warn";
			default -> "off";
		};
		String away = now.awaySince() == null ? "" : "Nobody at home since " + time(now.awaySince());
		String text = switch (now.state()) {
			case OFF -> "Off";
			case INCOMPLETE -> "Cannot start: it needs at least one phone as well as motion sensors and outer doors";
			case UNKNOWN -> "Not known yet whether somebody is at home";
			case AT_HOME -> "Somebody is at home";
			case WAITING -> away + ", start at " + time(now.startAt());
			case UNREADABLE -> away + ". No start while the Omada controller or the CCU-Historian cannot be read";
			case SUPPRESSED -> away + ". Switched off by hand, so it stays off until somebody has been back";
			case RUNNING -> "The simulation runs, started by itself. " + away;
			case RUNNING_OTHERWISE -> "The simulation was switched on by hand or by the calendar and is not ended by itself";
		};
		return """
				<h2>Automatic simulation</h2>
				<p>%s%s</p>
				<form method="post" action="%s"><input type="hidden" name="action" value="automatic">
				<label class="check"><input type="checkbox" name="enabled"%s> Start the presence simulation when nobody is at home</label>
				<div class="row"><label>Start after nobody has been at home for (hours)<input name="waitHours" value="%s" \
				inputmode="decimal" required></label></div>
				<label class="check"><input type="checkbox" name="notifyPhone"%s> Message to the phone at start and end</label>%s
				<p class="muted">It ends as soon as somebody comes home; lights that are on stay on. A simulation \
				switched on by hand or by the calendar is left alone.</p>
				<button type="submit">Save automatic simulation</button></form>
				""".formatted(Html.dot(dot), text, PATH, Html.checked(s.enabled()),
				BigDecimal.valueOf(s.waitMinutes()).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP)
					.stripTrailingZeros()
					.toPlainString(),
				Html.checked(s.notifyPhone()), automatic.phoneConfigured() ? ""
						: "\n<p class=\"muted\">Messages are not set up yet, see Settings.</p>");
	}

	private static void source(StringBuilder html, String name, String variable, PresenceService.SourceStatus s) {
		if (s.inUse() && !s.configured()) {
			html.append(Html.message("warning", name + " not configured: set " + variable + "."));
		}
		else if (s.inUse() && s.error() != null) {
			html.append(Html.message("warning", name + " not readable, the last state stays: " + s.error()));
		}
	}

	private String phones(PresenceService presence) {
		StringBuilder rows = new StringBuilder();
		for (PresenceService.PhoneStatus x : presence.phones()) {
			Phone phone = x.phone();
			String variable = "<input type=\"hidden\" name=\"variable\" value=\"" + Html.escape(phone.variable()) + "\">";
			rows.append("<tr><td>").append(Html.escape(phone.name())).append("</td><td>")
				.append(Html.dot(x.atHome() == null ? "off" : x.atHome() ? "ok" : "warn"))
				.append(x.atHome() == null ? "not known yet" : x.atHome() ? "at home" : "away").append("</td><td>")
				.append(x.lastSeen() == null ? "<span class=\"muted\">not since the start</span>" : time(x.lastSeen()))
				.append("</td><td><code>").append(Html.escape(phone.variable())).append("</code></td><td>")
				.append("<details><summary>Change</summary><form method=\"post\" action=\"" + PATH
						+ "\"><input type=\"hidden\" name=\"action\" value=\"savePhone\">")
				.append(variable).append(phoneFields(phone.name(), String.join(", ", phone.macs())))
				.append("<button type=\"submit\">Save phone</button></form></details></td><td>")
				.append("<form class=\"inline\" method=\"post\" action=\"" + PATH
						+ "\"><input type=\"hidden\" name=\"action\" value=\"deletePhone\">")
				.append(variable).append("<button type=\"submit\">Delete</button></form></td></tr>\n");
		}
		return """
				<h2>Phones</h2>
				%s
				<form method="post" action="%s"><input type="hidden" name="action" value="addPhone">
				%s
				<p class="muted">An iPhone uses a "private WLAN address" of its own in every WLAN: enter all of them, \
				separated by commas. Each phone gets an on/off variable; it can be sent to the CCU on the page Variables. \
				Deleting the phone deletes its variable.</p>
				<button type="submit">Add phone</button></form>
				""".formatted(rows.isEmpty() ? "<p class=\"muted\">No phones yet.</p>" : """
				<div class="scroll"><table>
				<tr><th>Phone</th><th>State</th><th>Last seen</th><th>Variable</th><th></th><th></th></tr>
				%s</table></div>""".formatted(rows), PATH, phoneFields("", ""));
	}

	private static String phoneFields(String name, String macs) {
		return """
				<div class="row"><label>Name<input name="name" value="%s" maxlength="64" required></label>
				<label>MAC addresses<input name="macs" value="%s" placeholder="AA-BB-CC-DD-EE-FF" required></label></div>
				""".formatted(Html.escape(name), Html.escape(macs));
	}

	private String sensors(PresenceService presence) {
		StringBuilder html = new StringBuilder("<h2>Motion sensors and outer doors</h2>\n");
		Map<Long, LatestValue> found = new LinkedHashMap<>();
		try {
			presence.candidates().forEach(l -> found.put(l.dataPoint().id(), l));
		}
		catch (RuntimeException e) {
			log.warn("Sensors not readable from the CCU-Historian: {}", e.getMessage());
			html.append(Html.message("warning", "The CCU-Historian cannot be read; only the chosen sensors are shown."));
		}
		List<LatestValue> motion = new ArrayList<>();
		List<LatestValue> doors = new ArrayList<>();
		for (LatestValue l : found.values()) {
			if (!l.dataPoint().iseName().endsWith(".STATE")) {
				motion.add(l);
			}
			else if (looksLikeDoor(l.dataPoint())) {
				doors.add(l);
			}
		}
		PresenceSettings s = presence.settings();
		Map<Long, PresenceService.SensorStatus> states = presence.sensors();
		return html.append("""
				<form method="post" action="%s"><input type="hidden" name="action" value="sensors">
				<h3>Motion and presence sensors</h3>
				%s
				<h3>Outer doors</h3>
				%s
				%s
				<p class="muted">Tick the sensors to use. Contacts are suggested by their name; choose any other data \
				point in the field. Only doors through which somebody can leave the house belong here, no windows. System \
				variables are refused, because programs can set them without anybody being there.</p>
				<button type="submit">Save sensors</button></form>
				""".formatted(PATH, table("motion", motion, s.motion(), found, states, "motion", "quiet"),
				table("door", doors, s.doors(), found, states, "open", "closed"),
				HistorianDataPoints.dataList(HistorianDataPoints.of(housekeeper.trends())))).toString();
	}

	/** Contacts and switches share the data point STATE; only names like a door are suggested. */
	static boolean looksLikeDoor(DataPoint d) {
		String name = d.displayName() == null ? "" : d.displayName().toLowerCase(Locale.ROOT);
		return name.contains("tür") || name.contains("tuer") || name.contains("door") || name.startsWith("tk ");
	}

	private String table(String field, List<LatestValue> suggested, List<Sensor> chosen, Map<Long, LatestValue> found,
			Map<Long, PresenceService.SensorStatus> states, String on, String off) {
		StringBuilder rows = new StringBuilder();
		List<Long> shown = new ArrayList<>();
		for (Sensor x : chosen) {
			LatestValue l = found.get(x.id());
			PresenceService.SensorStatus state = states.get(x.id());
			Instant last = state == null ? null : state.lastMessage();
			boolean active = state != null && state.on();
			if (l != null && l.time() != null && (last == null || !l.time().isBefore(last))) {
				last = l.time();
				active = isOn(l);
			}
			rows.append(row(field, x.id(), x.name(), true, last, active ? on : off, l != null));
			shown.add(x.id());
		}
		for (LatestValue l : suggested) {
			if (!shown.contains(l.dataPoint().id())) {
				rows.append(row(field, l.dataPoint().id(), TrendService.label(l.dataPoint()), false, l.time(),
						isOn(l) ? on : off, true));
			}
		}
		return (rows.isEmpty() ? "<p class=\"muted\">None found.</p>" : """
				<div class="scroll"><table>
				<tr><th>Use</th><th>Sensor</th><th>Id</th><th>State</th><th>Last message</th></tr>
				%s</table></div>""".formatted(rows)) + """

				<label>Other data point<input name="%sOther" list="%s" placeholder="id or name"></label>""".formatted(field,
				HistorianDataPoints.LIST);
	}

	private static boolean isOn(LatestValue l) {
		return l.value() != null && l.value().signum() != 0;
	}

	private String row(String field, long id, String name, boolean chosen, Instant last, String state,
			boolean readable) {
		// Without an answer of the CCU-Historian nothing is known, so nothing is claimed.
		boolean silent = last == null ? readable : last.isBefore(Instant.now().minus(SILENT));
		return "<tr><td><input type=\"checkbox\" name=\"" + field + "\" value=\"" + id + "\" aria-label=\"Use "
				+ Html.escape(name) + "\"" + Html.checked(chosen) + "></td><td>" + Html.escape(name) + "</td><td>" + id
				+ "</td><td>" + (last == null ? "–" : state) + "</td><td>" + (last == null ? "" : time(last))
				+ (silent ? " <span class=\"error\">silent for more than " + SILENT.toDays() + " days</span>" : "")
				+ "</td></tr>\n";
	}

	private static String times(PresenceSettings s) {
		return """
				<h2>Times</h2>
				<form method="post" action="%s"><input type="hidden" name="action" value="times">
				<div class="row">
				<label>Ask every (s)<input name="interval" value="%d" inputmode="numeric" required></label>
				<label>Phone away after (min)<input name="phoneAway" value="%d" inputmode="numeric" required></label>
				<label>Nobody after a door and quiet for (min)<input name="quiet" value="%d" inputmode="numeric" \
				required></label>
				</div>
				<button type="submit">Save times</button></form>""".formatted(PATH, s.intervalSeconds(),
				s.phoneAwayMinutes(), s.quietMinutes());
	}

	private String time(Instant t) {
		return Html.escape(TIME.format(t.atZone(housekeeper.zone())));
	}

}
