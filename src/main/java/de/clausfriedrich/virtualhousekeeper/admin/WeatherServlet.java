package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.weather.Forecast;
import de.clausfriedrich.virtualhousekeeper.weather.RainBalance;
import de.clausfriedrich.virtualhousekeeper.weather.WeatherService;
import de.clausfriedrich.virtualhousekeeper.weather.WeatherSettings;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /weather}: the forecast of Open-Meteo, the weather station, the state of the rain logic and
 * its settings (rain variable, threshold in mm, station variables for today and yesterday).
 */
class WeatherServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(WeatherServlet.class);

	static final String PATH = "/weather";

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE dd.MM.", Locale.ENGLISH);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM. HH:mm");

	private final String serverName;

	private final transient Housekeeper housekeeper;

	WeatherServlet(String serverName, Housekeeper housekeeper) {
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
		WeatherService weather = housekeeper.weather();
		if (weather == null) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not available.");
			return;
		}
		try {
			if ("fetch".equals(request.getParameter("action"))) {
				weather.fetch();
			}
			else {
				String threshold = request.getParameter("thresholdMm");
				BigDecimal mm;
				try {
					mm = threshold == null || threshold.isBlank() ? null
							: new BigDecimal(threshold.strip().replace(',', '.'));
				}
				catch (NumberFormatException e) {
					throw new IllegalArgumentException("The threshold must be a number of millimetres.");
				}
				weather.saveSettings(new WeatherSettings(request.getParameter("rainVariable"), mm,
						request.getParameter("stationVariable"), request.getParameter("stationYesterdayVariable")));
				log.info("Weather settings changed by '{}'", AdminFilter.loggedInUser(request));
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage());
			return;
		}
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error)
			throws IOException {
		WeatherService weather = housekeeper.weather();
		String body = weather == null ? "<p class=\"muted\">Not available.</p>"
				: forecast(weather.status()) + conditions(weather.conditionValues()) + rainLogic(weather.status())
						+ form(weather.settings());
		Html.send(response, status, serverName + " – Weather", """
				<h1>Weather</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String forecast(WeatherService.Status s) {
		ZoneId zone = housekeeper.zone();
		if (!s.configured()) {
			return """
					<h2>Forecast (Open-Meteo)</h2>
					<p class="muted">No location: set LOCATION_LATITUDE and LOCATION_LONGITUDE. Without a forecast \
					only the weather station counts.</p>""";
		}
		StringBuilder html = new StringBuilder("<h2>Forecast (Open-Meteo)</h2>\n");
		if (s.error() != null) {
			html.append(Html.message("warning", "Open-Meteo not readable: " + s.error()));
		}
		Forecast f = s.forecast();
		if (f == null) {
			html.append("<p class=\"muted\">Not fetched yet.</p>");
		}
		else {
			html.append("<p class=\"muted\">Fetched ").append(Html.escape(TIME.format(f.fetchedAt().atZone(zone))))
				.append(", every hour.</p>\n<table><tr><th>Day</th><th>Rain</th><th>Max</th><th>Min</th><th>Wind max</th>"
						+ "<th>Gusts max</th><th>Weather</th></tr>");
			LocalDate today = LocalDate.now(zone);
			for (var e : f.days().entrySet()) {
				Forecast.Day d = e.getValue();
				String label = e.getKey().equals(today) ? "today" : e.getKey().equals(today.minusDays(1)) ? "yesterday"
						: e.getKey().equals(today.plusDays(1)) ? "tomorrow" : "";
				html.append("<tr><td>").append(Html.escape(DAY.format(e.getKey()) + " " + label)).append("</td><td>")
					.append(Html.escape(number(d.rainMm(), " mm"))).append("</td><td>")
					.append(Html.escape(number(d.maxC(), " °C"))).append("</td><td>")
					.append(Html.escape(number(d.minC(), " °C"))).append("</td><td>")
					.append(Html.escape(number(d.windMaxKmh(), " km/h"))).append("</td><td>")
					.append(Html.escape(number(d.gustsMaxKmh(), " km/h"))).append("</td><td>")
					.append(Html.escape(Forecast.describe(d.weatherCode()))).append("</td></tr>");
			}
			html.append("</table>\n");
		}
		html.append("<form method=\"post\" action=\"").append(PATH)
			.append("\"><input type=\"hidden\" name=\"action\" value=\"fetch\"><button type=\"submit\">Fetch now"
					+ "</button></form>\n");
		return html.toString();
	}

	/** The current values of the weather conditions of the triggers. */
	private static String conditions(Map<Condition.Weather, BigDecimal> values) {
		StringBuilder rows = new StringBuilder();
		for (Condition.Weather w : Condition.Weather.values()) {
			rows.append("<tr><td><code>weather:").append(w.key).append("</code></td><td>")
				.append(Html.escape(DESCRIPTION.get(w))).append("</td><td>")
				.append(Html.escape(number(values.get(w), " " + w.unit))).append("</td></tr>\n");
		}
		return """
				<h2>Weather conditions</h2>
				<p class="muted">Triggers can use these values as conditions, e.g. <code>weather:temp_max &gt; 28</code> \
				or <code>weather:wind &lt; 20</code>. A value that is not known (Open-Meteo not reachable) counts as \
				fulfilled: the trigger runs as planned.</p>
				<table><tr><th>Condition</th><th>Value</th><th>Now</th></tr>
				%s</table>""".formatted(rows);
	}

	private static final Map<Condition.Weather, String> DESCRIPTION = Map.of(Condition.Weather.TEMP_MAX,
			"highest temperature today", Condition.Weather.TEMP_MIN, "lowest temperature today",
			Condition.Weather.WIND, "wind speed this hour", Condition.Weather.GUSTS, "gusts this hour");

	private static String rainLogic(WeatherService.Status s) {
		WeatherSettings w = s.settings();
		if (!w.active()) {
			return """
					<h2>Rain logic</h2>
					<p class="muted">Off: choose a rain variable and a threshold below.</p>""";
		}
		RainBalance rain = s.rain();
		String today = rain.todayMeasured()
				? row("Rain today until now (measured)", rain.todayMm())
						+ row("Forecast for the rest of today (Open-Meteo)", rain.restOfTodayMm())
				: row("Forecast for the whole of today (Open-Meteo)", rain.todayMm());
		return """
				<h2>Rain logic</h2>
				<table>
				<tr><td>Rain yesterday (%s)</td><td>%s</td></tr>
				%s<tr><td>Sum</td><td>%s</td></tr>
				<tr><td>Threshold</td><td>%s</td></tr>
				<tr><td>%s</td><td><strong>%s</strong></td></tr>
				</table>""".formatted(rain.yesterdayMeasured() ? "measured" : "Open-Meteo",
				Html.escape(number(rain.yesterdayMm(), " mm")), today, Html.escape(number(rain.totalMm(), " mm")),
				Html.escape(number(w.thresholdMm(), " mm")), Html.escape(w.rainVariable()),
				Boolean.TRUE.equals(s.enough()) ? "true: enough rain" : "false: not enough rain");
	}

	private static String row(String label, BigDecimal mm) {
		return "<tr><td>" + label + "</td><td>" + Html.escape(number(mm, " mm")) + "</td></tr>\n";
	}

	private String form(WeatherSettings w) {
		StringBuilder booleans = new StringBuilder("<option value=\"\">(off)</option>");
		StringBuilder numbersToday = new StringBuilder("<option value=\"\">(no station)</option>");
		StringBuilder numbersYesterday = new StringBuilder("<option value=\"\">(no station)</option>");
		for (Variable v : housekeeper.registry().list()) {
			String key = v.definition().key();
			if (v.definition().type() == VariableType.BOOLEAN && v.definition().writable()) {
				booleans.append(option(key, key.equals(w.rainVariable())));
			}
			if (v.definition().type() == VariableType.NUMBER) {
				numbersToday.append(option(key, key.equals(w.stationVariable())));
				numbersYesterday.append(option(key, key.equals(w.stationYesterdayVariable())));
			}
		}
		return """
				<h2>Settings</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="save">
				<div class="row">
				<label>Rain variable (true = enough rain)<select name="rainVariable">%s</select></label>
				<label>Threshold (mm)<input name="thresholdMm" value="%s" inputmode="decimal"></label>
				<label>Weather station: rain today (mm)<select name="stationVariable">%s</select></label>
				<label>Weather station: rain yesterday (mm)<select name="stationYesterdayVariable">%s</select></label>
				</div>
				<p class="muted">The rain variable becomes true when the rain of yesterday and today reaches the \
				threshold. Irrigation triggers take it as condition, e.g. <code>regen.ausreichend off</code>: they do \
				not start, or stop, once it is true. Without a weather station both days come from Open-Meteo. With \
				one, measured rain counts first: measured yesterday, plus measured today until now, plus the forecast \
				only for the rest of today. A station value that is missing is replaced by Open-Meteo. If Open-Meteo \
				is not reachable only measured rain counts; without both the irrigation runs as planned. The station \
				variables are filled by the CCU and must change from today to yesterday at midnight.</p>
				<button type="submit">Save</button>
				</form>""".formatted(PATH, booleans,
				Html.escape(w.thresholdMm() == null ? "" : w.thresholdMm().toPlainString()), numbersToday,
				numbersYesterday);
	}

	private static String option(String key, boolean selected) {
		return "<option value=\"" + Html.escape(key) + "\"" + (selected ? " selected" : "") + ">" + Html.escape(key)
				+ "</option>";
	}

	private static String number(BigDecimal value, String unit) {
		return value == null ? "–" : value.stripTrailingZeros().toPlainString() + unit;
	}

}
