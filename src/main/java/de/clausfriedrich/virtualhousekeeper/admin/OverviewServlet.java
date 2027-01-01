package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.astro.MoonCalculator;
import de.clausfriedrich.virtualhousekeeper.astro.MoonTimes;
import de.clausfriedrich.virtualhousekeeper.astro.SunCalculator;
import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.climate.AirConditioner;
import de.clausfriedrich.virtualhousekeeper.climate.ClimateService;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceService;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import de.clausfriedrich.virtualhousekeeper.weather.Forecast;
import de.clausfriedrich.virtualhousekeeper.weather.WeatherService;
import de.clausfriedrich.virtualhousekeeper.status.StatusServlet;
import de.clausfriedrich.virtualhousekeeper.status.SystemStatus;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /}: overview readable without login, meant for the home network only (never route
 * this port through the Cloudflare Tunnel). On top tiles for presence, simulation, weather
 * forecast, weather station and air conditioners, for logged-in users the trigger switches ({@link OverviewTriggerServlet}),
 * below them the trend tiles (configured on {@code /trends}), the
 * calendar of yesterday, today and tomorrow (controlling calendar only), the next dates of the calendar
 * feeds marked for it ({@link UpcomingDates}), then today's plan (public variables only), the warnings, the
 * public variables grouped with their state towards the CCU, at the bottom the state of the parts
 * (as {@code /status}). Reloads itself every {@value #REFRESH_SECONDS} seconds. Links to the admin login.
 */
class OverviewServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/";

	static final int REFRESH_SECONDS = 10;

	/** Newest warnings shown on the overview. */
	static final int SHOWN_WARNINGS = 10;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");

	/** Presence at home, set by the presence detection or e.g. a switch at the CCU; shown if it exists. */
	static final String PRESENCE_HOME = PresenceService.TARGET;

	private final String serverName;

	private final transient Housekeeper housekeeper;

	private final transient VariableRegistry registry;

	private final transient CcuStatus ccu;

	private final transient SystemStatus status;

	private final ZoneId zone;

	OverviewServlet(String serverName, Housekeeper housekeeper, SystemStatus status) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
		this.registry = housekeeper.registry();
		this.ccu = housekeeper.ccu();
		this.status = status;
		this.zone = housekeeper.zone();
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		List<Variable> visible = registry.list()
			.stream()
			.filter(v -> v.definition().visibility() == Visibility.PUBLIC)
			.toList();
		String user = AdminFilter.loggedInUser(request);
		String account = user == null
				? "<p><a href=\"/login\">Sign in</a> · <a href=\"" + HelpServlet.PATH + "\">Help</a></p>"
				: "<p class=\"muted\">Logged in as " + Html.escape(user) + " · <a href=\"" + StartPageServlet.PATH
						+ "\">Admin</a> · <a href=\"" + HelpServlet.PATH + "\">Help</a></p>";
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – Overview", """
				<h1 class="brand-title">%s%s</h1>
				%s
				%s%s%s
				%s
				%s
				%s%s
				%s""".formatted(Icons.svg("house"), Html.escape(serverName), account, tiles(),
				OverviewTriggerServlet.section(user, registry, housekeeper.triggers()), TrendTiles.section(housekeeper.trends(), zone),
				CalendarDays.section(housekeeper.calendar(), Instant.now(), zone) + UpcomingDates.section(housekeeper.calendarFeeds()), dayPlan(), warnings(visible),
				variables(visible), system()), true, REFRESH_SECONDS);
	}

	// --- tiles --------------------------------------------------------------------------------------

	/** Presence, simulation, weather forecast, weather station and one tile per air conditioner. */
	private String tiles() {
		LocalDate today = LocalDate.now(zone);
		StringBuilder html = new StringBuilder("<section class=\"tiles\">\n");
		// Presence: presence.home and the day status of the calendar, shown together, not merged
		String home = value(PRESENCE_HOME);
		String presence = home == null ? "not set" : Boolean.parseBoolean(home) ? "At home" : "Away";
		String dot = home == null ? "off" : Boolean.parseBoolean(home) ? "ok" : "warn";
		List<String> dayStatus = housekeeper.calendar() == null ? List.of()
				: housekeeper.calendar().activeDayStatus(today);
		html.append(tile("Presence", "user-round", Html.dot(dot) + Html.escape(presence),
				dayStatus.isEmpty() ? "No day status today" : "Today: " + String.join(", ", dayStatus)));
		String simulation = value(Variables.PRESENCE_SIMULATION);
		boolean running = Boolean.parseBoolean(simulation);
		html.append(tile("Simulation", "lightbulb", Html.dot(running ? "ok" : "off") + (running ? "On" : "Off"),
				running ? simulationText(dayStatus) : "The presence simulation is off"));
		html.append(forecastTile(today));
		html.append(stationTile());
		html.append(climateTiles());
		return html.append("</section>").toString();
	}

	/** Who switched the simulation on: the housekeeper itself, the calendar or somebody by hand. */
	private String simulationText(List<String> dayStatus) {
		ChangeSource source = registry.get(Variables.PRESENCE_SIMULATION).map(v -> v.value().source()).orElse(null);
		return switch (source) {
			case PRESENCE -> "Started by itself: nobody is at home";
			case CALENDAR -> "Switched on by the calendar"
					+ (dayStatus.isEmpty() ? "" : ": " + String.join(", ", dayStatus));
			case ADMIN, AI, CCU -> "Switched on by hand (" + (source == ChangeSource.ADMIN ? "admin" : source) + ")";
			case null, default -> "The presence simulation runs";
		};
	}

	private String forecastTile(LocalDate today) {
		WeatherService weather = housekeeper.weather();
		WeatherService.Status s = weather == null ? null : weather.status();
		Forecast.Day day = s == null || s.forecast() == null ? null : s.forecast().day(today);
		String big;
		String text;
		if (day == null) {
			big = Html.dot("off") + "–";
			text = s != null && s.error() != null ? "Open-Meteo not readable" : "No forecast";
		}
		else {
			big = "<span class=\"lbl\">Min</span>" + Html.escape(degrees(day.minC()))
					+ " <span class=\"lbl\">Max</span>" + Html.escape(degrees(day.maxC()));
			String rain = day.rainMm() == null ? "rain unknown" : number(day.rainMm()) + " mm rain";
			String code = Forecast.describe(day.weatherCode());
			text = (code.isEmpty() ? "" : code + " · ") + rain + " today";
		}
		return "<article>" + Html.tileHead("Weather forecast", "cloud-sun") + "<span class=\"big\">" + big
				+ "</span><small class=\"muted\">" + Html.escape(text) + "</small>" + astro(today) + "</article>\n";
	}

	private static String degrees(BigDecimal celsius) {
		return celsius == null ? "–" : number(celsius) + "°";
	}

	/** Sunrise, sunset, moonrise, moonset and moon phase of today; empty without a location. */
	private String astro(LocalDate today) {
		Location location = housekeeper.location();
		if (location == null) {
			return "";
		}
		SunTimes sun = new SunCalculator(location).calculate(today, zone);
		MoonTimes moon = new MoonCalculator(location).calculate(today, zone, Instant.now());
		return "<div class=\"astro\"><small class=\"muted\">Sun " + riseSet(sun.sunrise(), sun.sunset())
				+ "</small><small class=\"muted\">Moon " + riseSet(moon.moonrise(), moon.moonset())
				+ "</small><small class=\"muted\">" + moon.phase().symbol() + " "
				+ Html.escape(moon.phase().name()) + " · " + moon.phase().percent() + "&nbsp;%</small></div>";
	}

	private String riseSet(Optional<ZonedDateTime> rise, Optional<ZonedDateTime> set) {
		return "<span title=\"rise\">↑ " + rise.map(t -> HOUR.format(t)).orElse("–")
				+ "</span> · <span title=\"set\">↓ " + set.map(t -> HOUR.format(t)).orElse("–") + "</span>";
	}

	private String stationTile() {
		WeatherService weather = housekeeper.weather();
		String station = weather == null ? null : weather.settings().stationVariable();
		if (station == null) {
			return tile("Weather station", "gauge", Html.dot("off") + "–", "No weather station set");
		}
		BigDecimal rain = weather.status().rain().todayMeasured() ? weather.status().rain().todayMm() : null;
		return tile("Weather station", "gauge", Html.escape(rain == null ? "–" : number(rain) + " mm"),
				"Rain measured today");
	}

	/** One tile per air conditioner; nothing if Sensibo is not configured. */
	private String climateTiles() {
		ClimateService.Status s = housekeeper.climate() == null ? null : housekeeper.climate().status();
		if (s == null || !s.configured()) {
			return "";
		}
		if (s.devices().isEmpty()) {
			return tile("Air conditioning", "air-vent", Html.dot("off") + "–", s.error() != null ? "Sensibo not readable"
					: s.lastSuccess() == null ? "Not read yet" : "No device in the Sensibo account");
		}
		StringBuilder html = new StringBuilder();
		for (AirConditioner d : s.devices()) {
			html.append(d.online()
					? tile(d.name(), "air-vent", Html.dot(Boolean.TRUE.equals(d.on()) ? "ok" : "off")
							+ Html.escape(d.temperature() == null ? "–" : number(d.temperature()) + "°"), climateText(d))
					: tile(d.name(), "air-vent", Html.dot("warn") + "–", "Offline"));
		}
		return html.toString();
	}

	/** E.g. {@code On · cool to 22 °C · 48 % humidity}. */
	private static String climateText(AirConditioner d) {
		List<String> parts = new ArrayList<>();
		parts.add(d.on() == null ? "State unknown" : d.on() ? "On" : "Off");
		if (Boolean.TRUE.equals(d.on()) && d.mode() != null) {
			parts.add(d.mode() + (d.targetTemperature() == null ? "" : " to " + number(d.targetTemperature()) + " °"
					+ (d.targetUnit() == null ? "" : d.targetUnit())));
		}
		if (d.humidity() != null) {
			parts.add(number(d.humidity()) + " % humidity");
		}
		return String.join(" · ", parts);
	}

	private static String tile(String title, String icon, String bigHtml, String text) {
		return "<article>" + Html.tileHead(title, icon) + "<span class=\"big\">" + bigHtml
				+ "</span><small class=\"muted\">" + Html.escape(text) + "</small></article>\n";
	}

	private String value(String key) {
		return registry.get(key).map(v -> v.value().value()).filter(v -> v != null && !v.isBlank()).orElse(null);
	}

	private static String number(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	/** Today's upcoming switching times of public variables and of the air conditioners. */
	private String dayPlan() {
		if (housekeeper.scheduler() == null) {
			return "";
		}
		Set<String> keys = registry.list()
			.stream()
			.filter(v -> v.definition().visibility() == Visibility.PUBLIC)
			.map(v -> v.definition().key())
			.collect(Collectors.toSet());
		LocalDate today = LocalDate.now(zone);
		List<TriggerScheduler.PlannedAction> plan = housekeeper.scheduler()
			.status()
			.plan()
			.stream()
			.filter(a -> !a.done() && (a.device() != null || keys.contains(a.variable()))
					&& LocalDate.ofInstant(a.time(), zone).equals(today))
			.sorted(Comparator.comparing(TriggerScheduler.PlannedAction::time))
			.toList();
		StringBuilder html = new StringBuilder("<h2>Today's plan</h2>\n");
		if (plan.isEmpty()) {
			return html.append("<p class=\"muted\">Nothing more planned today.</p>\n").toString();
		}
		html.append("<table><tr><th>Time</th><th>Trigger</th><th>Switches</th><th>Value</th></tr>");
		for (TriggerScheduler.PlannedAction a : plan) {
			html.append("<tr><td>")
				.append(Html.escape(HOUR.format(a.time().atZone(zone))))
				.append("</td><td>")
				.append(Html.escape(a.triggerName()))
				.append("</td><td>")
				.append(Html.escape(a.device() == null ? a.variable() : a.device()))
				.append("</td><td>")
				.append(Html.escape(a.device() == null ? a.value() : ""))
				.append("</td></tr>");
		}
		return html.append("</table>\n").toString();
	}

	/** CCU outage and the warnings about public variables, newest first. */
	private String warnings(List<Variable> visible) {
		StringBuilder html = new StringBuilder("<h2>Warnings</h2>\n");
		int empty = html.length();
		if (ccu.enabled() && !ccu.reachable()) {
			html.append("<p class=\"warning\">The CCU is not reachable")
				.append(ccu.lastContact() == null ? ""
						: " (last contact " + Html.escape(TIME.format(ccu.lastContact().atZone(zone))) + ")")
				.append(".</p>\n");
		}
		for (SystemStatus.Check check : status.report().checks()) {
			if (check.level() != SystemStatus.Level.OK && !"ccu".equals(check.name())) {
				html.append("<p class=\"warning\">")
					.append(Html.escape(PART_NAMES.getOrDefault(check.name(), check.name())))
					.append(": ")
					.append(Html.escape(check.message()))
					.append("</p>\n");
			}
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
		if (html.length() == empty) {
			html.append("<p class=\"muted\">No warnings.</p>\n");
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
				.append("><td>")
				.append(Html.escape(PART_NAMES.getOrDefault(check.name(), check.name())))
				.append("</td><td>")
				.append(Html.dot(check))
				.append(Html.escape(check.level().id()))
				.append("</td><td>")
				.append(Html.escape(check.message()))
				.append("</td></tr>");
		}
		html.append("</table>\n");
		return html.toString();
	}

	private static final Map<String, String> PART_NAMES = Map.ofEntries(Map.entry("scheduler", "Trigger scheduler"),
			Map.entry("ccu", "CCU"),
			Map.entry("webhook", "Camera webhook"),
			Map.entry("dataDirectory", "Data directory"),
			Map.entry("historian", "CCU-Historian"),
			Map.entry("calendar", "Calendar"),
			Map.entry("calendarFeeds", "Calendar feeds"),
			Map.entry("openMeteo", "Open-Meteo"),
			Map.entry("presence", "Presence detection"),
			Map.entry("sensibo", "Sensibo"),
			Map.entry("cameraWatch", "Camera monitoring"),
			Map.entry("cameraPictures", "Camera pictures"));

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
