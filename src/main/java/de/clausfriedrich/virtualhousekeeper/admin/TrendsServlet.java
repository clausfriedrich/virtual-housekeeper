package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /trends}: the trend tiles of the overview. A preview of all tiles, a list with edit and
 * delete, and the form for a new or changed tile. Saved in {@code trends.json}.
 */
class TrendsServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(TrendsServlet.class);

	static final String PATH = "/trends";

	private final String serverName;

	private final transient Housekeeper housekeeper;

	TrendsServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		TrendService trends = housekeeper.trends();
		String edit = request.getParameter("edit");
		TrendTile tile = edit == null || trends == null ? null : trends.get(edit).orElse(null);
		String ok = request.getParameter("saved") != null ? "Saved."
				: request.getParameter("deleted") != null ? "Deleted." : null;
		send(request, response, HttpServletResponse.SC_OK, ok, null, tile, tile == null ? null : tile.id());
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		TrendService trends = housekeeper.trends();
		if (trends == null) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not available.", null, null);
			return;
		}
		String user = AdminFilter.loggedInUser(request);
		if ("delete".equals(request.getParameter("action"))) {
			String id = request.getParameter("id");
			trends.delete(id);
			log.info("Trend tile '{}' deleted by '{}'", id, user);
			response.sendRedirect(PATH + "?deleted", HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		String id = blankToNull(request.getParameter("id"));
		TrendTile tile = null;
		try {
			tile = fromForm(request, id);
			TrendTile saved = trends.save(tile);
			log.info("Trend tile '{}' saved by '{}'", saved.id(), user);
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage(), tile, id);
			return;
		}
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private static TrendTile fromForm(HttpServletRequest r, String id) {
		// "historian" or "openmeteo:<forecast>"
		String[] choice = nonNull(r.getParameter("source")).split(":", 2);
		TrendTile.Source source = TrendTile.Source.of(choice[0]);
		HourlyValue forecast = choice.length == 2 ? HourlyValue.of(choice[1]) : null;
		String unit = nonNull(r.getParameter("unit"));
		if (unit.isBlank() && forecast != null) {
			unit = forecast.unit();
		}
		Long historianId = null;
		if (source == TrendTile.Source.HISTORIAN) {
			historianId = HistorianDataPoints.id(r.getParameter("historianId"));
		}
		return new TrendTile(id, r.getParameter("title"), source, historianId,
				TrendTile.Chart.of(nonNull(r.getParameter("chart"))), range(r),
				r.getParameter("interval"), TrendTile.Aggregate.of(nonNull(r.getParameter("aggregate"))),
				unit, integer(r.getParameter("decimals"), "Decimals"),
				integer(r.getParameter("order"), "Order"), r.getParameter("group"), forecast);
	}

	private static String range(HttpServletRequest r) {
		return TrendTile.range(r.getParameter("past"), r.getParameter("ahead"));
	}

	private static int integer(String text, String name) {
		try {
			return text == null || text.isBlank() ? 0 : Integer.parseInt(text.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + " must be a whole number.");
		}
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			TrendTile form, String editId) throws IOException {
		TrendService trends = housekeeper.trends();
		String body = trends == null ? "<p class=\"muted\">Not available.</p>"
				: preview(trends) + list(trends) + form(trends, form, editId);
		Html.send(response, status, serverName + " – Trends", """
				<h1>Trends</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String preview(TrendService trends) {
		StringBuilder html = new StringBuilder("<p class=\"muted\">Small charts on the overview, below the four tiles on "
				+ "top. Values of the CCU-Historian are fetched every 10 minutes and after saving.");
		if (!trends.historianConfigured()) {
			html.append(" The CCU-Historian is not configured (HISTORIAN_MCP_URL): only forecast tiles show values.");
		}
		html.append("</p>\n");
		String section = TrendTiles.section(trends, housekeeper.zone());
		return html.append(section.isEmpty() ? "<p class=\"muted\">No trend tiles yet.</p>\n" : section).toString();
	}

	private static String list(TrendService trends) {
		if (trends.list().isEmpty()) {
			return "";
		}
		StringBuilder html = new StringBuilder("<h2>Tiles</h2>\n<table><tr><th>Order</th><th>Title</th><th>Group</th><th>Source</th>"
				+ "<th>Chart</th><th>Past</th><th>Forecast</th><th>Interval</th><th>Value</th><th></th></tr>");
		for (TrendTile t : trends.list()) {
			html.append("<tr><td>").append(t.order())
				.append("</td><td>").append(Html.escape(t.title()))
				.append("</td><td>").append(Html.escape(t.group()))
				.append("</td><td>").append(Html.escape(t.source() == TrendTile.Source.HISTORIAN
						? "CCU-Historian " + t.historianId() : "Open-Meteo " + t.forecast().label()))
				.append("</td><td>").append(t.chart().id())
				.append("</td><td>").append(Html.escape(t.pastText()))
				.append("</td><td>").append(Html.escape(t.aheadText()))
				.append("</td><td>").append(Html.escape(t.interval()))
				.append("</td><td>").append(t.aggregate().id())
				.append("</td><td><a href=\"").append(PATH).append("?edit=").append(Html.escape(t.id()))
				.append("\">Edit</a> <form class=\"inline\" method=\"post\" action=\"").append(PATH)
				.append("\"><input type=\"hidden\" name=\"action\" value=\"delete\"><input type=\"hidden\" name=\"id\" value=\"")
				.append(Html.escape(t.id()))
				.append("\"><button type=\"submit\" class=\"secondary outline\" style=\"padding:.1rem .5rem;width:auto\">"
						+ "Delete</button></form></td></tr>");
		}
		return html.append("</table>\n").toString();
	}

	static String form(TrendService trends, TrendTile t, String editId) {
		boolean edit = editId != null && trends.get(editId).isPresent();
		TrendService.DataPoints points = HistorianDataPoints.of(trends);
		TrendTile.Source source = t == null ? TrendTile.Source.HISTORIAN : t.source();
		TrendTile.Chart chart = t == null ? TrendTile.Chart.LINE : t.chart();
		TrendTile.Aggregate aggregate = t == null ? TrendTile.Aggregate.MEAN : t.aggregate();
		StringBuilder sources = new StringBuilder();
		sources.append(option(TrendTile.Source.HISTORIAN.id(), "CCU-Historian", source == TrendTile.Source.HISTORIAN));
		for (HourlyValue v : HourlyValue.values()) {
			sources.append(option(TrendTile.Source.OPEN_METEO.id() + ":" + v.id(),
					"Open-Meteo " + v.label() + " forecast (" + v.unit() + ")", t != null && v == t.forecast()));
		}
		StringBuilder charts = new StringBuilder();
		for (TrendTile.Chart c : TrendTile.Chart.values()) {
			charts.append(option(c.id(), switch (c) {
				case LINE -> "Line";
				case BAND -> "Line with min/max band";
				case BAR -> "Bars";
			}, c == chart));
		}
		StringBuilder aggregates = new StringBuilder();
		for (TrendTile.Aggregate a : TrendTile.Aggregate.values()) {
			aggregates.append(option(a.id(), switch (a) {
				case MEAN -> "mean";
				case MIN -> "min";
				case MAX -> "max";
				case DELTA -> "increase of a meter, e.g. rain counter (CCU-Historian)";
				case SUM -> "sum (Open-Meteo rain and evapotranspiration)";
			}, a == aggregate));
		}
		StringBuilder groups = new StringBuilder();
		trends.list().stream().map(TrendTile::group).filter(g -> !g.isEmpty()).distinct()
			.forEach(g -> groups.append("<option value=\"").append(Html.escape(g)).append("\"></option>"));
		return """
				<h2>%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="id" value="%s">
				<div class="row">
				<label>Title<input name="title" value="%s" maxlength="40" required></label>
				<label>Source<select name="source">%s</select></label>
				<label>CCU-Historian data point<input name="historianId" value="%s" list="%s" \
				placeholder="type a name or id" autocomplete="off"></label>
				</div>
				%s
				<div class="row">
				<label>Chart<select name="chart">%s</select></label>
				<label>Past<input name="past" value="%s" placeholder="none"></label>
				<label>Forecast<input name="ahead" value="%s" placeholder="none"></label>
				<label>Interval<input name="interval" value="%s" placeholder="1h"></label>
				<label>Value<select name="aggregate">%s</select></label>
				</div>
				<div class="row">
				<label>Unit<input name="unit" value="%s" maxlength="10"></label>
				<label>Decimals<input name="decimals" value="%s" inputmode="numeric"></label>
				<label>Order<input name="order" value="%s" inputmode="numeric"></label>
				<label>Group<input name="group" value="%s" maxlength="40" list="trend-groups" \
				placeholder="own tile" autocomplete="off"></label>
				</div>
				<datalist id="trend-groups">%s</datalist>
				<p class="muted">Past: how far back from now, e.g. <code>48h</code> or \
				<code>7d</code> (Open-Meteo: at most 7 d). Forecast: how far ahead, e.g. <code>48h</code> \
				(only Open-Meteo, at most 48 h). Empty: this part is not shown. Interval: width of one value, e.g. \
				<code>15m</code>, <code>1h</code>, <code>1d</code>; at most 400 values. The CCU-Historian id is the \
				number of the data point in the CCU-Historian: type part of its name, room or id and choose it \
				from the list. Rain from a weather station: its rain counter with \
				value "increase" and bars. Forecasts: value "sum" for rain and evapotranspiration, "mean", "min" or "max" for the \
				others; without a unit they get their own. The big number shows the latest value (forecast: \
				the current one), for increase and sum the total of the period, separately for past and forecast. Group: trends with the same group share one tile that has the group as title; \
				empty: an own tile.</p>
				<button type="submit">%s</button>%s
				</form>""".formatted(edit ? "Edit tile" : "New tile", PATH, Html.escape(edit ? editId : ""),
				Html.escape(t == null ? "" : t.title()), sources,
				Html.escape(HistorianDataPoints.field(t == null ? null : t.historianId(), points)), HistorianDataPoints.LIST,
				HistorianDataPoints.dataList(points), charts,
				Html.escape(t == null ? "48h" : t.pastText()), Html.escape(t == null ? "" : t.aheadText()), Html.escape(t == null ? "1h" : t.interval()), aggregates,
				Html.escape(t == null ? "" : t.unit()), t == null ? "1" : Integer.toString(t.decimals()),
				t == null ? Integer.toString(trends.list().size() + 1) : Integer.toString(t.order()),
				Html.escape(t == null ? "" : t.group()), groups,
				edit ? "Save" : "Add", edit ? " <a href=\"" + PATH + "\">Cancel</a>" : "");
	}

	private static String option(String value, String label, boolean selected) {
		return "<option value=\"" + Html.escape(value) + "\"" + (selected ? " selected" : "") + ">" + Html.escape(label)
				+ "</option>";
	}

	private static String nonNull(String s) {
		return s == null ? "" : s;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
