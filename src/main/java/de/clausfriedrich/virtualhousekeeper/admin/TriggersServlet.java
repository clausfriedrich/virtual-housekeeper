package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.climate.AirConditioner;
import de.clausfriedrich.virtualhousekeeper.climate.SensiboDevice;
import de.clausfriedrich.virtualhousekeeper.radio.RadioConfig;
import de.clausfriedrich.virtualhousekeeper.radio.Speaker;
import de.clausfriedrich.virtualhousekeeper.radio.Station;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarSymbol;
import de.clausfriedrich.virtualhousekeeper.triggers.ClimateTarget;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.Pauses;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioTarget;
import de.clausfriedrich.virtualhousekeeper.triggers.TemperatureDuration;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /triggers}: the triggers with today's planned switching times, the last executed actions,
 * and a form to create a trigger. {@code /triggers?edit=<id>} opens the form to change or delete a
 * trigger right below its row in the list. If the form is invalid, nothing is saved and the form is
 * shown again as entered. If triggers have a group, each group is a section to open and close, closed
 * at first; {@code /triggers?show=<id>} opens the one of a trigger. Fragments ({@link #anchor}) keep the browser at the same place of the list.
 */
class TriggersServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(TriggersServlet.class);

	static final String PATH = "/triggers";

	/** The id of the form for a new trigger. */
	private static final String NEW = "new";

	/** Title of the triggers without a group. */
	private static final String OTHER = "Other";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEE HH:mm:ss", Locale.ENGLISH);

	/** The form as text, either from a stored trigger or as entered. */
	record Form(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, String startKind,
			String startTime, String startOffset, String startRandom, String endKind, String endTime, String endOffset,
			String endDuration, String endRandom, boolean pauses, String minOn, String maxOn, String minPause, String maxPause,
			String conditions, boolean calendar, boolean onOverview, String symbol,
			boolean byTemperature, String tempBase, String tempPercent, String tempMin, String tempMax,
			boolean notifyPhone, boolean ccu, boolean sensibo, String device, String mode, String fanLevel,
			String temperature, boolean runOn, String runOnMinutes, boolean sonos, Map<String, String> radioSpeakers,
			Map<String, String> radioVolumes, Set<String> radioStations, String radioPercent, String group) {

		static Form empty() {
			return new Form("", "", true, false, true, EnumSet.allOf(DayOfWeek.class), "", "true", "", "sunset",
					"", "0", "0", "time", "22:30", "0", "60", "0", false, "20", "60", "5", "15", "", false, false, "",
					false, "20", "5", "", "", false, true, false, "", "", "", "", false, "15", false, Map.of(),
					Map.of(), Set.of(), "100", "");
		}

		static Form of(Trigger t) {
			Pauses p = t.pauses();
			TemperatureDuration d = t.temperatureDuration();
			ClimateTarget c = t.climate();
			RadioTarget r = t.radio();
			Map<String, String> volumes = new LinkedHashMap<>();
			if (r != null) {
				r.speakers().forEach((id, volume) -> volumes.put(id, text(volume)));
			}
			return new Form(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
					t.variable() == null ? "" : t.variable(), t.variable() == null ? "true" : t.value(),
					t.variable() == null ? "" : t.endValue(), kind(t.start()), time(t.start()),
					Integer.toString(t.start().offsetMinutes()), Integer.toString(t.start().randomMinutes()),
					kind(t.end()), time(t.end()), t.end().duration() ? "0" : text(t.end().offsetMinutes()),
					t.end().duration() ? text(t.end().offsetMinutes()) : "60", text(t.end().randomMinutes()), p != null, p == null ? "20" : text(p.minOnMinutes()),
					p == null ? "60" : text(p.maxOnMinutes()), p == null ? "5" : text(p.minPauseMinutes()),
					p == null ? "15" : text(p.maxPauseMinutes()),
					String.join("\n", t.conditions().stream().map(Condition::toString).toList()), t.calendar(),
					t.onOverview(), t.symbol() == null ? "" : t.symbol().name(), d != null,
					d == null ? "20" : d.baseC().toPlainString(), d == null ? "5" : d.percentPerDegree().toPlainString(),
					d == null ? "" : text(d.minMinutes()), d == null ? "" : text(d.maxMinutes()),
					t.notifyPhone(), t.variable() != null, c != null, c == null ? "" : c.deviceId(),
					c == null ? "" : c.mode(), c == null || c.fanLevel() == null ? "" : c.fanLevel(),
					c == null || c.temperature() == null ? "" : c.temperature().toPlainString(),
					c != null && c.runOnMinutes() > 0,
					c == null || c.runOnMinutes() == 0 ? "15" : text(c.runOnMinutes()), r != null, volumes, volumes,
					r == null ? Set.of() : new LinkedHashSet<>(r.stations()), r == null ? "100" : text(r.percent()),
					t.group());
		}

		static Form of(HttpServletRequest r) {
			Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
			for (DayOfWeek day : DayOfWeek.values()) {
				if (r.getParameter("day:" + day.name()) != null) {
					days.add(day);
				}
			}
			return new Form(p(r, "id"), p(r, "name"), r.getParameter("active") != null,
					r.getParameter("aiMayEdit") != null, r.getParameter("onlyDuringSimulation") != null, days,
					p(r, "variable"), p(r, "value"), p(r, "endValue"), p(r, "startKind"), p(r, "startTime"),
					p(r, "startOffset"), p(r, "startRandom"), p(r, "endKind"), p(r, "endTime"), p(r, "endOffset"),
					p(r, "endDuration"), p(r, "endRandom"), r.getParameter("pauses") != null, p(r, "minOn"), p(r, "maxOn"),
					p(r, "minPause"), p(r, "maxPause"), withHistorianCondition(p(r, "conditions"), p(r, "hcPoint"),
							p(r, "hcStatistic"), p(r, "hcHours"), p(r, "hcOperator"), p(r, "hcValue")),
					r.getParameter("calendar") != null, r.getParameter("onOverview") != null,
					p(r, "symbol"), r.getParameter("byTemperature") != null, p(r, "tempBase"), p(r, "tempPercent"),
					p(r, "tempMin"), p(r, "tempMax"), r.getParameter("notifyPhone") != null,
					// Without the marker the form had no choice of the target: the CCU
					r.getParameter("targets") == null || r.getParameter("targetCcu") != null,
					r.getParameter("targetSensibo") != null, p(r, "acDevice"), p(r, "acMode"), p(r, "acFanLevel"),
					p(r, "acTemperature"), "runOn".equals(p(r, "acEnd")), p(r, "acRunOn"),
					r.getParameter("targetSonos") != null, entries(r, "radioSpeaker:"), entries(r, "radioVolume:"),
					entries(r, "radioStation:").keySet(), p(r, "radioPercent"), p(r, "group"));
		}

		/** The fields whose name starts with the prefix, by the rest of their name. */
		private static Map<String, String> entries(HttpServletRequest r, String prefix) {
			Map<String, String> entries = new LinkedHashMap<>();
			for (String name : Collections.list(r.getParameterNames())) {
				if (name.startsWith(prefix)) {
					entries.put(name.substring(prefix.length()), p(r, name));
				}
			}
			return entries;
		}

		/**
		 * Adds the condition of the fields "Add a CCU-Historian condition" as a line, if a data point
		 * was chosen. A wrong entry is added as typed, so the check of the conditions names it and the
		 * line can be corrected in the text field.
		 */
		static String withHistorianCondition(String conditions, String hcPoint, String statistic, String hours,
				String operator, String value) {
			String point = hcPoint.strip();
			if (point.isEmpty()) {
				return conditions;
			}
			String id;
			try {
				id = Long.toString(HistorianDataPoints.id(point));
			}
			catch (IllegalArgumentException e) {
				id = point;
			}
			String line = "historian:" + id + " " + statistic.strip() + " " + period(hours) + " "
					+ operator.strip() + " " + value.strip();
			String text = conditions.stripTrailing();
			return text.isEmpty() ? line : text + "\n" + line;
		}

		/** A number alone means hours; {@code 24h} and {@code 7d} stay as typed. */
		private static String period(String hours) {
			String s = hours.strip();
			return s.matches(".*[A-Za-z]") ? s : s + "h";
		}

		/** @param devices the known air conditioners, empty if Sensibo cannot be read right now */
		Trigger toTrigger(String newId, List<AirConditioner> devices, ClimateTarget before) {
			if (!ccu && !sensibo && !sonos) {
				throw new IllegalArgumentException("Choose at least one target.");
			}
			return new Trigger(id.isBlank() ? newId : id, name, active, aiMayEdit, onlyDuringSimulation, weekdays,
					ccu ? variable : null, value, endValue, timePoint("start", startKind, startTime, startOffset, startRandom),
					timePoint("end", endKind, endTime, "duration".equals(endKind) ? endDuration : endOffset, endRandom),
					pauses ? new Pauses(number("shortest on phase", minOn), number("longest on phase", maxOn),
							number("shortest pause", minPause), number("longest pause", maxPause)) : null,
					Condition.parseLines(conditions), calendar, onOverview, CalendarSymbol.parse(symbol),
					byTemperature ? new TemperatureDuration(decimal("base temperature", tempBase),
							decimal("percentage per degree", tempPercent), number("shortest duration", tempMin),
							number("longest duration", tempMax)) : null, notifyPhone,
					sensibo ? climate(devices, before) : null, sonos ? radio() : null, group);
		}

		private RadioTarget radio() {
			Map<String, Integer> speakers = new LinkedHashMap<>();
			for (String id : radioSpeakers.keySet()) {
				speakers.put(id, whole("volume of a speaker", radioVolumes.getOrDefault(id, "")));
			}
			return new RadioTarget(speakers, List.copyOf(radioStations), whole("probability", radioPercent));
		}

		private static int whole(String what, String text) {
			try {
				return Integer.parseInt(text.strip());
			}
			catch (NumberFormatException e) {
				throw new IllegalArgumentException("The " + what + " must be a whole number.");
			}
		}

		/** The settings, checked against what the device offers, as far as Sensibo says it. */
		private ClimateTarget climate(List<AirConditioner> devices, ClimateTarget before) {
			AirConditioner d = devices.stream().filter(a -> a.id().equals(device)).findFirst().orElse(null);
			String temp = temperature.strip();
			ClimateTarget target = new ClimateTarget(device,
					d != null ? d.name() : before != null && before.deviceId().equals(device) ? before.room() : null, mode,
					temp.isEmpty() ? null : decimal("target temperature", temp), fanLevel,
					runOn ? number("run-on time", runOnMinutes) : 0);
			if (runOn && target.runOnMinutes() == 0) {
				throw new IllegalArgumentException("The run-on time must be between 1 and "
						+ ClimateTarget.MAX_RUN_ON_MINUTES + " minutes.");
			}
			if (d == null) {
				if (target.equals(before)) {
					return target;
				}
				throw new IllegalArgumentException(devices.isEmpty()
						? "Sensibo is not readable right now, so the air conditioner cannot be checked. Try again later."
						: "This air conditioner is not in the Sensibo account.");
			}
			if (d.device().modes().isEmpty()) {
				throw new IllegalArgumentException("Sensibo does not say what '" + d.name() + "' offers.");
			}
			SensiboDevice.Mode offered = d.device().modes().get(mode);
			if (offered == null) {
				throw new IllegalArgumentException("'" + d.name() + "' offers these modes: "
						+ String.join(", ", d.device().modes().keySet()) + ".");
			}
			if (offered.temperatures().isEmpty()) {
				target = new ClimateTarget(target.deviceId(), target.room(), target.mode(), null, target.fanLevel(),
						target.runOnMinutes());
			}
			else if (target.temperature() == null || offered.temperatures()
				.stream()
				.noneMatch(t -> BigDecimal.valueOf(t).compareTo(new BigDecimal(temp.replace(',', '.'))) == 0)) {
				throw new IllegalArgumentException("'" + d.name() + "' offers these target temperatures in mode " + mode
						+ ": " + range(offered.temperatures()) + ".");
			}
			if (offered.fanLevels().isEmpty()) {
				target = new ClimateTarget(target.deviceId(), target.room(), target.mode(), target.temperature(), null,
						target.runOnMinutes());
			}
			else if (!offered.fanLevels().contains(fanLevel)) {
				throw new IllegalArgumentException("'" + d.name() + "' offers these fan levels in mode " + mode + ": "
						+ String.join(", ", offered.fanLevels()) + ".");
			}
			if (runOn && !d.device().modes().containsKey(ClimateTarget.FAN)) {
				throw new IllegalArgumentException("'" + d.name() + "' has no fan-only mode, so it cannot run on.");
			}
			return target;
		}

		/** A decimal number, with point or comma. */
		private static BigDecimal decimal(String what, String text) {
			try {
				return new BigDecimal(text.strip().replace(',', '.'));
			}
			catch (NumberFormatException e) {
				throw new IllegalArgumentException("The " + what + " must be a number.");
			}
		}

		/** For the end with kind {@code duration}, {@code offset} is the duration. */
		private static TimePoint timePoint(String what, String kind, String time, String offset, String random) {
			TimePoint.Kind k;
			try {
				k = TimePoint.Kind.valueOf(kind.toUpperCase(Locale.ROOT));
			}
			catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("Unknown kind of " + what + " '" + kind + "'.");
			}
			if (k == TimePoint.Kind.DURATION && !"end".equals(what)) {
				throw new IllegalArgumentException("Only the end can be a duration.");
			}
			LocalTime t = null;
			if (k == TimePoint.Kind.TIME) {
				try {
					t = LocalTime.parse(time.strip());
				}
				catch (DateTimeParseException e) {
					throw new IllegalArgumentException("The " + what + " time must look like 22:30.");
				}
			}
			try {
				return new TimePoint(k, t, number(what + (k == TimePoint.Kind.DURATION ? " duration" : " offset"), offset),
						number(what + " random scatter", random));
			}
			catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("The " + what + ": " + e.getMessage());
			}
		}

		private static int number(String what, String text) {
			if (text.isBlank()) {
				return 0;
			}
			try {
				return Integer.parseInt(text.strip());
			}
			catch (NumberFormatException e) {
				throw new IllegalArgumentException("The " + what + " must be a whole number of minutes.");
			}
		}

		private static String kind(TimePoint p) {
			return p.kind().name().toLowerCase(Locale.ROOT);
		}

		private static String time(TimePoint p) {
			return p.time() == null ? "" : p.time().toString();
		}

		private static String text(int value) {
			return Integer.toString(value);
		}

		private static String p(HttpServletRequest r, String name) {
			String value = r.getParameter(name);
			return value == null ? "" : value;
		}

	}

	private final String serverName;

	private final transient Housekeeper housekeeper;

	TriggersServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String edit = request.getParameter("edit");
		Form form = edit == null ? Form.empty() : stored(edit);
		String saved = request.getParameter("saved");
		// Next to the saved trigger, or above the list if it is gone by now
		boolean inList = saved != null && housekeeper.triggers().get(saved).isPresent();
		String ok = saved != null && !inList ? "Saved." : request.getParameter("deleted") != null ? "Deleted." : null;
		String show = request.getParameter("show");
		String openGroup = request.getParameter("deleted");
		if (inList || show != null) {
			openGroup = housekeeper.triggers().get(inList ? saved : show).map(Trigger::group).orElse(null);
		}
		send(request, response, HttpServletResponse.SC_OK, ok, null, form, inList ? saved : null, openGroup);
	}

	private Form stored(String id) {
		return housekeeper.triggers().get(id).map(Form::of).orElse(Form.empty());
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		boolean delete = "delete".equals(request.getParameter("action"));
		Form form = Form.of(request);
		String target;
		try {
			if (delete) {
				String group = housekeeper.triggers().get(form.id()).map(Trigger::group).orElse("");
				housekeeper.triggers().delete(form.id());
				target = PATH + "?deleted=" + URLEncoder.encode(group, StandardCharsets.UTF_8);
			}
			else {
				String id = housekeeper.triggers()
					.save(form.toTrigger(housekeeper.triggers().newId(form.name()), devices(),
							housekeeper.triggers().get(form.id()).map(Trigger::climate).orElse(null)))
					.id();
				target = PATH + "?saved=" + URLEncoder.encode(id, StandardCharsets.UTF_8) + "#" + anchor(id);
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage(),
					delete ? stored(form.id()) : form, null, null);
			return;
		}
		catch (RuntimeException e) {
			log.error("Could not save the triggers: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
					"Could not save: " + e.getMessage(), delete ? stored(form.id()) : form, null, null);
			return;
		}
		log.info("Trigger '{}' {} by '{}'", form.id().isBlank() ? form.name() : form.id(),
				delete ? "deleted" : "saved", AdminFilter.loggedInUser(request));
		response.sendRedirect(target, HttpServletResponse.SC_SEE_OTHER);
	}

	/** The page with the form closed, at the row of the trigger. */
	private static String closed(String triggerId) {
		return PATH + "?show=" + URLEncoder.encode(triggerId, StandardCharsets.UTF_8) + "#" + anchor(triggerId);
	}

	/** The id of a trigger's row, to which the browser scrolls. */
	private static String anchor(String triggerId) {
		return "trigger-" + URLEncoder.encode(triggerId, StandardCharsets.UTF_8);
	}

	/**
	 * @param saved id of the trigger that was just saved, {@code null} if none
	 * @param openGroup a group to show open, {@code null} if none
	 */
	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			Form form, String saved, String openGroup) throws IOException {
		TriggerScheduler.Status s = housekeeper.scheduler().status();
		// A trigger being edited has its form in the list, every other form stands at the end of the page
		boolean inList = housekeeper.triggers().get(form.id()).isPresent();
		Html.send(response, status, serverName + " – Triggers", """
				<h1>Triggers</h1>
				%s
				%s<p>Presence simulation: <strong>%s</strong> \
				<span class="muted">(variable presence.simulation, time zone %s)</span></p>
				%s
				<h2>Today</h2>
				%s
				<h2>Last actions</h2>
				%s
				<div id="%s">%s</div>""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				s.simulationRunning() ? "running" : "stopped", Html.escape(housekeeper.zone().getId()),
				triggerList(inList ? form : null, error, saved, openGroup, s.problems()), planTable(s), historyTable(s), NEW,
				inList ? "<h2>New trigger</h2>\n<p><a href=\"" + PATH + "#" + NEW + "\">Create a new trigger</a></p>"
						: form(form, error)),
				true);
	}

	/**
	 * @param open the form of the trigger being edited, shown below its row; {@code null} if none
	 * @param error why that form was not saved, or {@code null}
	 * @param saved id of the trigger that was just saved, or {@code null}
	 * @param openGroup a group to show open, or {@code null}
	 */
	private String triggerList(Form open, String error, String saved, String openGroup,
			List<TriggerScheduler.Problem> problems) {
		Comparator<String> byName = byName();
		List<Trigger> triggers = new ArrayList<>(housekeeper.triggers().list());
		if (triggers.isEmpty()) {
			return "<p class=\"muted\">No triggers yet.</p>";
		}
		triggers.sort(Comparator.comparing(Trigger::name, byName));
		Map<String, List<Trigger>> groups = new TreeMap<>(byName);
		List<Trigger> others = new ArrayList<>();
		for (Trigger t : triggers) {
			if (ungrouped(t.group())) {
				others.add(t);
			}
			else {
				groups.computeIfAbsent(t.group(), g -> new ArrayList<>()).add(t);
			}
		}
		if (groups.isEmpty()) {
			return triggerTable(others, open, error, saved);
		}
		Set<String> withProblem = new HashSet<>();
		problems.forEach(p -> withProblem.add(p.triggerId()));
		StringBuilder html = new StringBuilder();
		groups.forEach((group, members) -> html.append(group(group, members, open, error, saved,
				openGroup != null && byName.compare(group, openGroup) == 0, withProblem)));
		if (!others.isEmpty()) {
			html.append(group(OTHER, others, open, error, saved, openGroup != null && ungrouped(openGroup), withProblem));
		}
		return html.toString();
	}

	private static boolean ungrouped(String group) {
		return group.isEmpty() || group.equalsIgnoreCase(OTHER);
	}

	/** German order, umlauts next to their vowels; upper and lower case are the same. */
	private static Comparator<String> byName() {
		Collator collator = Collator.getInstance(Locale.GERMAN);
		collator.setStrength(Collator.SECONDARY);
		return collator::compare;
	}

	/** A group to open and close; open from the start if asked for, while editing in it or with a problem. */
	private String group(String title, List<Trigger> members, Form open, String error, String saved, boolean show,
			Set<String> withProblem) {
		long active = members.stream().filter(Trigger::active).count();
		long problems = members.stream().filter(t -> withProblem.contains(t.id())).count();
		boolean editing = open != null && members.stream().anyMatch(t -> t.id().equals(open.id()));
		return """
				<details class="group"%s><summary>%s <span class="muted">%d of %d active</span>%s</summary>
				%s
				</details>
				""".formatted(show || editing || problems > 0 ? " open" : "", Html.escape(title), active, members.size(),
				problems == 0 ? "" : " <span class=\"problems\">" + Html.dot("warn") + problems
						+ (problems == 1 ? " problem" : " problems") + "</span>",
				triggerTable(members, open, error, saved));
	}

	private String triggerTable(List<Trigger> triggers, Form open, String error, String saved) {
		StringBuilder rows = new StringBuilder();
		for (Trigger t : triggers) {
			boolean editing = open != null && open.id().equals(t.id());
			String link = Html.escape(editing ? closed(t.id())
					: PATH + "?edit=" + URLEncoder.encode(t.id(), StandardCharsets.UTF_8) + "#" + anchor(t.id()));
			rows.append("""
					<tr id="%s"%s><td>%s<a href="%s">%s</a>%s<br><a class="edit" href="%s" aria-label="%s">%s</a>%s</td>\
					<td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td><td>%s</td></tr>
					""".formatted(Html.escape(anchor(t.id())), editing ? " class=\"editing\"" : "",
					Html.dot(t.active() ? "ok" : "off"), link, Html.escape(t.name()),
					t.active() ? "" : " <span class=\"muted\">(inactive)</span>", link,
					Html.escape((editing ? "Close " : "Edit ") + t.name()), editing ? "Close" : "Edit",
					t.id().equals(saved) ? " <span class=\"ok\">Saved.</span>" : "", Html.escape(t.describeWeekdays()),
					targets(t), t.variable() == null ? "" : Html.escape(t.value()) + " → " + Html.escape(t.endValue()),
					Html.escape(t.start().describe()), Html.escape(t.end().describe()),
					t.pauses() == null ? "" : Html.escape(t.pauses().describe()),
					switches(t)));
			if (editing) {
				rows.append("<tr class=\"editor\"><td class=\"editor\" colspan=\"8\"><div class=\"panel\">")
					.append(form(open, error))
					.append("</div></td></tr>\n");
			}
		}
		return """
				<div class="scroll triggers"><table>
				<tr><th>Trigger</th><th>Days</th><th>Target</th><th>Value</th><th>Start</th><th>End</th>\
				<th>Pauses</th><th>Switches</th></tr>
				%s</table></div>""".formatted(rows);
	}

	private String targets(Trigger t) {
		List<String> parts = new ArrayList<>();
		if (t.variable() != null) {
			parts.add(Html.escape(t.variable()));
		}
		if (t.climate() != null) {
			parts.add(Html.escape(t.climate().room() + ": " + t.climate().describeSettings() + "; at the end "
					+ t.climate().describeEnd()));
		}
		if (t.radio() != null) {
			parts.add(housekeeper.radio() == null ? "radio (not available)"
					: Html.escape(housekeeper.radio().describe(t.radio(), t.calendar())));
		}
		return String.join("<br>", parts);
	}

	/** What an action sets: variable, air conditioner or both. */
	private static String sets(String variable, String value, String device) {
		String v = variable == null ? "" : Html.escape(variable) + " = " + Html.escape(value);
		return device == null ? v : Html.escape(device) + (v.isEmpty() ? "" : "<br>" + v);
	}

	private List<AirConditioner> devices() {
		return housekeeper.climate() == null ? List.of() : housekeeper.climate().status().devices();
	}

	private static String switches(Trigger t) {
		List<String> parts = new ArrayList<>();
		parts.add(t.calendar() ? "calendar entries '" + t.calendarTitle() + "'"
				: t.onlyDuringSimulation() ? "only during simulation" : "always");
		if (t.temperatureDuration() != null) {
			parts.add("duration by temperature: " + t.temperatureDuration().describe());
		}
		t.conditions().forEach(c -> parts.add("if " + c));
		if (t.notifyPhone()) {
			parts.add("messages to the phone");
		}
		return Html.escape(String.join(", ", parts));
	}

	private String planTable(TriggerScheduler.Status s) {
		StringBuilder sb = new StringBuilder();
		for (TriggerScheduler.Problem p : s.problems()) {
			sb.append(Html.message("error", p.triggerName() + ", " + p.date() + ": " + p.message()));
		}
		if (!s.resting().isEmpty()) {
			sb.append("<p class=\"muted\">No radio today, by the probability: ")
				.append(Html.escape(String.join(", ", s.resting()))).append("</p>\n");
		}
		StringBuilder rows = new StringBuilder();
		ZoneId zone = housekeeper.zone();
		for (TriggerScheduler.PlannedAction a : s.plan()) {
			rows.append("<tr><td>").append(TIME.format(a.time().atZone(zone))).append("</td><td>")
				.append(Html.escape(a.triggerName())).append("</td><td>").append(Html.escape(a.kind()))
				.append("</td><td>").append(sets(a.variable(), a.value(), a.device()))
				.append("</td><td>").append(a.done() ? "done" : "planned").append("</td></tr>\n");
		}
		sb.append(rows.isEmpty() ? "<p class=\"muted\">Nothing planned today.</p>" : """
				<div class="scroll"><table>
				<tr><th>Time</th><th>Trigger</th><th>Action</th><th>Sets</th><th>State</th></tr>
				%s</table></div>
				<p class="muted">Random times are drawn anew every day and after every change of a trigger; \
				those of a trigger with radio only every day.</p>"""
			.formatted(rows));
		return sb.toString();
	}

	private String historyTable(TriggerScheduler.Status s) {
		StringBuilder rows = new StringBuilder();
		ZoneId zone = housekeeper.zone();
		for (TriggerScheduler.ExecutedAction a : s.history()) {
			rows.append("<tr><td>").append(TIME.format(a.time().atZone(zone))).append("</td><td>")
				.append(Html.escape(a.triggerName())).append("</td><td>").append(Html.escape(a.kind()))
				.append("</td><td>").append(sets(a.variable(), a.value(), a.device()))
				.append("</td><td>").append(Html.escape(a.result())).append("</td></tr>\n");
		}
		return rows.isEmpty() ? "<p class=\"muted\">None since the start.</p>" : """
				<div class="scroll"><table>
				<tr><th>Time</th><th>Trigger</th><th>Action</th><th>Sets</th><th>Result</th></tr>
				%s</table></div>""".formatted(rows);
	}

	/** @param error why the form was not saved, shown above its fields; {@code null} if none */
	private String form(Form f, String error) {
		boolean existing = !f.id().isBlank();
		StringBuilder days = new StringBuilder();
		for (DayOfWeek day : DayOfWeek.values()) {
			String name = day.name().charAt(0) + day.name().substring(1, 3).toLowerCase(Locale.ROOT);
			days.append("<label class=\"check\"><input type=\"checkbox\" name=\"day:").append(day.name()).append('"')
				.append(Html.checked(f.weekdays().contains(day))).append("> ").append(name).append("</label>");
		}
		StringBuilder variables = new StringBuilder();
		for (Variable v : housekeeper.registry().list()) {
			if (v.definition().writable()) {
				String key = v.definition().key();
				variables.append("<option value=\"").append(Html.escape(key)).append('"')
					.append(key.equals(f.variable()) ? " selected" : "").append('>').append(Html.escape(key))
					.append("</option>");
			}
		}
		String delete = existing ? """
				<form method="post" action="%s"><input type="hidden" name="action" value="delete">\
				<input type="hidden" name="id" value="%s"><button type="submit" class="secondary outline">Delete trigger</button></form>"""
			.formatted(PATH, Html.escape(f.id())) : "";
		return """
				<h2>%s</h2>
				%s<form method="post" action="%s#%s">
				<input type="hidden" name="action" value="save">
				<input type="hidden" name="id" value="%s">
				<label>Name<input name="name" value="%s" required></label>
				<label>Group<input name="group" value="%s" maxlength="40" list="trigger-groups" \
				placeholder="optional, e.g. Light" autocomplete="off"></label>
				<datalist id="trigger-groups">%s</datalist>
				<label class="check"><input type="checkbox" name="active"%s> Active</label>
				<label class="check"><input type="checkbox" name="onlyDuringSimulation"%s> \
				Only during the presence simulation</label>
				<label class="check"><input type="checkbox" name="calendar"%s> \
				Calendar trigger: switches only at the times of its calendar entries</label>
				<label>Symbol in the calendar<select name="symbol">%s</select></label>
				<p class="muted">Stands before the name in the calendar instead of <code>TR:</code>, e.g. \
				"💧 Irrigation 1". <code>TR:</code> and the other symbols of this list are understood as well, so \
				entries that already exist still run.</p>
				<p class="muted">A calendar trigger needs a status variable as condition, e.g. \
				<code>presence.simulation on</code>. Its own times and weekdays below are the standard from which the \
				housekeeper plans the next day at 18:00; offset, random scatter, pauses and conditions also apply \
				to the times of an entry. Without an entry it rests.</p>
				<label class="check"><input type="checkbox" name="onOverview"%s> \
				Can be switched on the overview: logged-in users may set it active or inactive there</label>
				<p class="muted">Only while "Trigger switches on the overview" is on in the Settings.</p>
				<label class="check"><input type="checkbox" name="notifyPhone"%s> \
				Messages to the phone: when the trigger starts, does not start or stops early</label>
				<p class="muted">The name of the trigger and the reason go to the phone over Pushover, see Settings.</p>
				<label class="check"><input type="checkbox" name="aiMayEdit"%s> \
				The AI may edit times and values (stored for later; no MCP tool edits triggers yet)</label>
				<fieldset><legend>Weekdays (the day the window starts)</legend><div class="row">%s</div></fieldset>
				%s
				<fieldset class="target-ccu"><legend>Variable</legend><div class="row">
				<label>Variable<select name="variable">%s</select></label>
				<label>Value<input name="value" value="%s"></label>
				<label>End value<input name="endValue" value="%s" placeholder="boolean: opposite of the value">\
				</label>
				</div>
				<p class="muted target-sensibo">With the air conditioner the variable follows the air conditioner: it gets the \
				value once Sensibo has switched the device on, and the end value when the run-on starts or the device is \
				off, also if it was switched off by hand.</p></fieldset>
				%s
				%s
				%s
				<fieldset><legend>Random pauses</legend>
				<label class="check"><input type="checkbox" name="pauses"%s> \
				On phases and pauses of random length alternate within the window</label>
				<div class="row">
				<label>On phase from (min)<input name="minOn" value="%s" inputmode="numeric"></label>
				<label>to (min)<input name="maxOn" value="%s" inputmode="numeric"></label>
				<label>Pause from (min)<input name="minPause" value="%s" inputmode="numeric"></label>
				<label>to (min)<input name="maxPause" value="%s" inputmode="numeric"></label>
				</div></fieldset>
				<label>Conditions (one per line, all must be fulfilled)<textarea name="conditions" rows="3" 				placeholder="rain.enough off&#10;temperature.outside &lt; 5&#10;historian:32 min 24h &lt; 5&#10;historian:1293 delta 7d &lt; 10&#10;weather:temp_max &gt; 28&#10;climate:Wohnzimmer temp &gt; 26">%s</textarea>				</label>
				<p class="muted">Conditions are checked before switching on and while the window runs: if one is 				not fulfilled, the trigger does not switch on, or ends early and stays off for the rest of the 				window. Boolean variables take <code>on</code> or <code>off</code>, number variables 				<code>&lt;</code> or <code>&gt;</code> and a number. <code>historian:ID min|max|mean Nh</code> uses 				a data point of the CCU-Historian over the last N hours; <code>historian:ID delta 7d</code> 				is the increase of a counter over the last 7 days, e.g. the rain in mm of a rain counter. <code>weather:temp_max</code>, 				<code>temp_min</code> (today), <code>wind</code> and <code>gusts</code> (this hour, km/h) use the 				Open-Meteo forecast, see Weather. <code>climate:ROOM temp</code>, <code>humidity</code> (<code>&lt;</code> or <code>&gt;</code>) and <code>power</code> (<code>on</code> or <code>off</code>) use an air conditioner from Sensibo; ROOM is its room name in the Sensibo app. A value that is not known (no value, CCU-Historian, Open-Meteo or Sensibo 				not reachable) counts as fulfilled, so the trigger runs as planned.</p>
				%s
				<p class="muted">The end is either a time or a duration: with <em>duration</em> the window ends \
				the given minutes after the start (after its random scatter). If an end time lies before the \
				start, the window ends on the next day. The random scatter shifts a time by up to ± the given \
				minutes.</p>
				<fieldset><legend>Duration by temperature</legend>
				<label class="check"><input type="checkbox" name="byTemperature"%s> \
				Adjust the duration to the temperature (only for calendar triggers)</label>
				<div class="row">
				<label>Base (°C)<input name="tempBase" value="%s" inputmode="decimal"></label>
				<label>Percent per degree<input name="tempPercent" value="%s" inputmode="decimal"></label>
				<label>Shortest (min)<input name="tempMin" value="%s" inputmode="numeric"></label>
				<label>Longest (min)<input name="tempMax" value="%s" inputmode="numeric"></label>
				</div>
				<p class="muted">At 18:00 the entry for the next day gets longer for every degree above the base and \
				shorter for every degree below, by the highest temperature forecast for that day (Open-Meteo). At the \
				base temperature the normal duration (start to end) applies. In the cold it still runs for the shortest \
				duration; whether it runs at all is up to the conditions. Without a forecast the normal duration \
				applies. The reason is noted in the calendar entry.</p></fieldset>
				<button type="submit">Save trigger</button>
				%s</form>
				%s""".formatted(existing ? "Edit trigger " + Html.escape(f.name()) : "New trigger",
				Html.message("error", error), PATH, existing ? Html.escape(anchor(f.id())) : NEW, Html.escape(f.id()), Html.escape(f.name()), Html.escape(f.group()), groupOptions(), Html.checked(f.active()),
				Html.checked(f.onlyDuringSimulation()), Html.checked(f.calendar()), symbolOptions(f.symbol()), Html.checked(f.onOverview()),
				Html.checked(f.notifyPhone()), Html.checked(f.aiMayEdit()), days,
				targetChoice(f) + climateFields(f) + radioFields(f), variables,
				Html.escape(f.value()), Html.escape(f.endValue()),
				timeFields("start", "Start", f.startKind(), f.startTime(), f.startOffset(), null, f.startRandom()),
				timeFields("end", "End", f.endKind(), f.endTime(), f.endOffset(), f.endDuration(), f.endRandom()),
				climateEnd(f), Html.checked(f.pauses()), Html.escape(f.minOn()), Html.escape(f.maxOn()), Html.escape(f.minPause()),
				Html.escape(f.maxPause()), Html.escape(f.conditions()), historianCondition(f.conditions()),
				Html.checked(f.byTemperature()), Html.escape(f.tempBase()), Html.escape(f.tempPercent()),
				Html.escape(f.tempMin()), Html.escape(f.tempMax()),
				existing ? "<a class=\"cancel\" role=\"button\" href=\"" + Html.escape(closed(f.id()))
						+ "\">Cancel</a>\n" : "", delete);
	}

	/** The groups in use, to choose from. */
	private String groupOptions() {
		Set<String> groups = new TreeSet<>(byName());
		housekeeper.triggers().list().stream().map(Trigger::group).filter(g -> !g.isEmpty()).forEach(groups::add);
		StringBuilder options = new StringBuilder();
		groups.forEach(g -> options.append("<option value=\"").append(Html.escape(g)).append("\"></option>"));
		return options.toString();
	}

	private boolean sensiboShown(Form f) {
		return f.sensibo() || housekeeper.climate() != null && housekeeper.climate().status().configured();
	}

	private boolean sonosShown(Form f) {
		return f.sonos() || housekeeper.radio() != null && !housekeeper.radio().config().speakers().isEmpty();
	}

	/** The choice of the targets; nothing if there is only the CCU. */
	private String targetChoice(Form f) {
		if (!sensiboShown(f) && !sonosShown(f)) {
			return "";
		}
		return """
				<input type="hidden" name="targets" value="1">
				<fieldset><legend>Targets (one, or the CCU together with one of the others)</legend><div class="segments">
				<label><input type="checkbox" name="targetCcu"%s>CCU</label>
				%s%s</div></fieldset>
				""".formatted(Html.checked(f.ccu()),
				!sensiboShown(f) ? "" : "<label><input type=\"checkbox\" name=\"targetSensibo\"" + Html.checked(f.sensibo())
						+ ">Sensibo</label>\n",
				!sonosShown(f) ? "" : "<label><input type=\"checkbox\" name=\"targetSonos\"" + Html.checked(f.sonos())
						+ ">Sonos</label>\n");
	}

	/** Speakers, stations and probability; nothing without speakers. */
	private String radioFields(Form f) {
		if (!sonosShown(f)) {
			return "";
		}
		if (housekeeper.radio() == null) {
			return "<fieldset class=\"target-sonos\"><legend>Radio</legend><p class=\"warning\">The radio is not available."
					+ "</p></fieldset>\n";
		}
		RadioConfig c = housekeeper.radio().config();
		StringBuilder speakers = new StringBuilder();
		for (Speaker s : c.speakers()) {
			String id = Html.escape(s.id());
			speakers.append("<div class=\"row\"><label class=\"check\"><input type=\"checkbox\" name=\"radioSpeaker:")
				.append(id).append('"').append(Html.checked(f.radioSpeakers().containsKey(s.id()))).append("> ")
				.append(Html.escape(s.room())).append("</label><label>Volume<input name=\"radioVolume:").append(id)
				.append("\" value=\"")
				.append(Html.escape(f.radioVolumes().getOrDefault(s.id(), Integer.toString(s.volume()))))
				.append("\" inputmode=\"numeric\"></label></div>\n");
		}
		StringBuilder stations = new StringBuilder();
		for (Station s : c.stations()) {
			stations.append("<label class=\"check\"><input type=\"checkbox\" name=\"radioStation:").append(Html.escape(s.id()))
				.append('"').append(Html.checked(f.radioStations().contains(s.id()))).append("> ")
				.append(Html.escape(s.name())).append(s.active() ? "" : " (off)").append("</label>\n");
		}
		return """
				<fieldset class="target-sonos"><legend>Radio: speakers, one is drawn for each window</legend>
				%s</fieldset>
				<fieldset class="target-sonos"><legend>Radio: stations, one is drawn for each window</legend>
				%s</fieldset>
				<fieldset class="target-sonos"><legend>Radio: how often</legend>
				<label>Plays on this share of its days (%%)<input name="radioPercent" value="%s" inputmode="numeric"></label>
				<p class="muted">A calendar trigger plays at every entry. Without \
				"Only during the presence simulation" above, radio also plays while the simulation is off. It never plays in \
				the quiet hours, louder than volume %d or longer than %d \
				minutes (see Radio). If something else plays on the drawn speaker, the window is skipped; if the speaker \
				is not reachable, another one is taken. Random pauses are not possible. With the CCU as a second target \
				the variable has its value while the radio plays.</p></fieldset>
				""".formatted(speakers, stations.isEmpty()
				? "<p class=\"warning\">There are no stations yet, add them on the page Radio.</p>\n" : stations,
				Html.escape(f.radioPercent()), c.maxVolume(), c.maxMinutes());
	}

	/** The settings of the air conditioner; nothing without Sensibo. */
	private String climateFields(Form f) {
		if (!sensiboShown(f)) {
			return "";
		}
		List<AirConditioner> devices = devices();
		StringBuilder options = new StringBuilder();
		StringBuilder offers = new StringBuilder();
		Set<String> modes = new LinkedHashSet<>();
		Set<String> fanLevels = new LinkedHashSet<>();
		for (AirConditioner d : devices) {
			options.append(option(d.id(), d.name(), f.device()));
			d.device().modes().forEach((mode, offered) -> {
				modes.add(mode);
				fanLevels.addAll(offered.fanLevels());
				offers.append("<tr><td>").append(Html.escape(d.name())).append("</td><td>").append(Html.escape(mode))
					.append("</td><td>").append(Html.escape(range(offered.temperatures()))).append("</td><td>")
					.append(Html.escape(String.join(", ", offered.fanLevels()))).append("</td></tr>");
			});
		}
		if (!f.device().isEmpty() && devices.stream().noneMatch(d -> d.id().equals(f.device()))) {
			String room = housekeeper.triggers()
				.get(f.id())
				.map(Trigger::climate)
				.map(ClimateTarget::room)
				.orElse(f.device());
			options.append(option(f.device(), room, f.device()));
		}
		addIfMissing(modes, f.mode());
		addIfMissing(fanLevels, f.fanLevel());
		return """
				<fieldset class="target-sensibo"><legend>Air conditioner</legend>
				%s<div class="row">
				<label>Device<select name="acDevice">%s</select></label>
				<label>Mode<select name="acMode">%s</select></label>
				<label>Fan level<select name="acFanLevel">%s</select></label>
				<label>Target temperature (°C)<input name="acTemperature" value="%s" inputmode="decimal"></label>
				</div>
				%s</fieldset>
				""".formatted(devices.isEmpty() ? "<p class=\"warning\">Sensibo is not readable right now.</p>\n" : "", options,
				options(modes, f.mode()), options(fanLevels, f.fanLevel()), Html.escape(f.temperature()),
				offers.isEmpty() ? "" : """
						<details><summary>▸ What your devices offer</summary><div class="scroll"><table>\
						<tr><th>Device</th><th>Mode</th><th>Temperatures</th><th>Fan levels</th></tr>%s</table></div></details>
						""".formatted(offers));
	}

	private String climateEnd(Form f) {
		if (!sensiboShown(f)) {
			return "";
		}
		return """
				<fieldset class="target-sensibo"><legend>Air conditioner at the end</legend><div class="segments">
				<label><input type="radio" name="acEnd" value="off"%s>Switch off</label>
				<label><input type="radio" name="acEnd" value="runOn"%s>Run on</label>
				</div>
				<div class="run-on"><label>Run-on time (min)<input name="acRunOn" value="%s" inputmode="numeric"></label>
				<p class="muted">The device runs on in fan-only mode for this time and is then switched off. The run-on \
				does not count as running time: the variable gets its end value when the run-on starts.</p></div></fieldset>
				""".formatted(Html.checked(!f.runOn()), Html.checked(f.runOn()), Html.escape(f.runOnMinutes()));
	}

	private static void addIfMissing(Set<String> values, String value) {
		if (!value.isEmpty()) {
			values.add(value);
		}
	}

	private static String options(Set<String> values, String selected) {
		StringBuilder options = new StringBuilder();
		values.forEach(v -> options.append(option(v, v, selected)));
		return options.toString();
	}

	private static String option(String value, String label, String selected) {
		return "<option value=\"" + Html.escape(value) + "\"" + (value.equals(selected) ? " selected" : "") + ">"
				+ Html.escape(label) + "</option>";
	}

	/** E.g. {@code 16 to 30}, or all values if there are gaps. */
	private static String range(List<Integer> values) {
		if (values.isEmpty()) {
			return "–";
		}
		int first = values.getFirst();
		int last = values.getLast();
		return values.size() > 2 && last - first == values.size() - 1 ? first + " to " + last
				: String.join(", ", values.stream().map(String::valueOf).toList());
	}

	private static String symbolOptions(String selected) {
		StringBuilder options = new StringBuilder("<option value=\"\">none (TR:)</option>");
		for (CalendarSymbol s : CalendarSymbol.values()) {
			options.append("<option value=\"").append(s.name()).append('"')
				.append(s.name().equalsIgnoreCase(selected) ? " selected" : "").append('>').append(s.emoji()).append(' ')
				.append(Html.escape(s.label())).append("</option>");
		}
		return options.toString();
	}

	private static final Pattern HISTORIAN_ID = Pattern.compile("historian:(\\d+)", Pattern.CASE_INSENSITIVE);

	/**
	 * Names of the data points in the conditions, and fields to add a condition on a data point of
	 * the CCU-Historian, chosen from a list.
	 */
	private String historianCondition(String conditions) {
		TrendService.DataPoints points = HistorianDataPoints.of(housekeeper.trends());
		StringBuilder names = new StringBuilder();
		Matcher m = HISTORIAN_ID.matcher(conditions);
		Set<Long> seen = new LinkedHashSet<>();
		while (m.find()) {
			try {
				seen.add(Long.parseLong(m.group(1)));
			}
			catch (NumberFormatException e) {
				// too long; the check of the conditions reports it
			}
		}
		for (Long id : seen) {
			points.list().stream().filter(d -> d.id() == id).findFirst().ifPresent(d -> names
				.append(names.isEmpty() ? "" : "<br>").append("<code>historian:").append(id).append("</code> = ")
				.append(Html.escape(TrendService.label(d))).append(" (")
				.append(Html.escape(d.iseName().substring(d.iseName().lastIndexOf('.') + 1)))
				.append(d.unit() == null ? "" : ", " + Html.escape(d.unit())).append(')'));
		}
		return """
				%s<fieldset><legend>Add a CCU-Historian condition</legend><div class="row">
				<label>Data point<input name="hcPoint" list="%s" placeholder="type a name or id" autocomplete="off">\
				</label>
				<label>Value<select name="hcStatistic"><option value="min">min</option><option value="max">max</option>\
				<option value="mean">mean</option><option value="delta">increase of a counter, e.g. rain</option>\
				</select></label>
				<label>Period (24h, 7d)<input name="hcHours" value="24h"></label>
				<label>Compare<select name="hcOperator"><option value="&lt;">&lt;</option>\
				<option value="&gt;">&gt;</option></select></label>
				<label>Number<input name="hcValue" inputmode="decimal"></label>
				</div>
				<p class="muted">Type part of the name, room or id of the data point and choose it from the list. \
				On saving, the condition is added as a line to the conditions above.</p>
				%s</fieldset>""".formatted(names.isEmpty() ? "" : "<p class=\"muted\">" + names + "</p>\n",
				HistorianDataPoints.LIST, HistorianDataPoints.dataList(points));
	}

	/** Fields of start or end; {@code duration} is {@code null} for the start, which has none. */
	private static String timeFields(String prefix, String legend, String kind, String time, String offset,
			String duration, String random) {
		StringBuilder options = new StringBuilder();
		for (TimePoint.Kind k : TimePoint.Kind.values()) {
			if (k == TimePoint.Kind.DURATION && duration == null) {
				continue;
			}
			String name = k.name().toLowerCase(Locale.ROOT);
			options.append("<option value=\"").append(name).append('"').append(name.equals(kind) ? " selected" : "")
				.append('>').append(name).append("</option>");
		}
		return """
				<fieldset><legend>%s</legend><div class="row">
				<label>Based on<select name="%sKind">%s</select></label>
				<label>Clock time (for time)<input name="%sTime" value="%s" placeholder="22:30"></label>
				<label>Offset (min)<input name="%sOffset" value="%s" inputmode="numeric"></label>
				%s<label>Random ± (min)<input name="%sRandom" value="%s" inputmode="numeric"></label>
				</div></fieldset>""".formatted(legend, prefix, options, prefix, Html.escape(time), prefix,
				Html.escape(offset), duration == null ? "" : """
						<label>Duration (min, for duration)<input name="%sDuration" value="%s" inputmode="numeric">\
						</label>
						""".formatted(prefix, Html.escape(duration)), prefix, Html.escape(random));
	}

}
