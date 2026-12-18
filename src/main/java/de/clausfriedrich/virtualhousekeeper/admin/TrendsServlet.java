package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile;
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
		TrendTile.Source source = TrendTile.Source.of(nonNull(r.getParameter("source")));
		Long historianId = null;
		if (source == TrendTile.Source.HISTORIAN) {
			historianId = historianId(r.getParameter("historianId"));
		}
		return new TrendTile(id, r.getParameter("title"), source, historianId,
				TrendTile.Chart.of(nonNull(r.getParameter("chart"))), r.getParameter("range"),
				r.getParameter("interval"), TrendTile.Aggregate.of(nonNull(r.getParameter("aggregate"))),
				r.getParameter("unit"), integer(r.getParameter("decimals"), "Decimals"),
				integer(r.getParameter("order"), "Order"));
	}

	/**
	 * The id from the field of the data point: a number, or an entry of the list, which starts with
	 * the number ({@code "30 – Aussen (TEMPERATURE, °C)"}). {@code null} if empty.
	 */
	static Long historianId(String field) {
		String text = nonNull(field).strip();
		if (text.isEmpty()) {
			return null;
		}
		Matcher m = LEADING_ID.matcher(text);
		if (!m.find()) {
			throw new IllegalArgumentException("Choose a data point of the CCU-Historian from the list or enter its id.");
		}
		try {
			return Long.parseLong(m.group(1));
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("The CCU-Historian id must be a whole number.");
		}
	}

	private static final Pattern LEADING_ID = Pattern.compile("^(-?\\d+)(\\s|$)");

	/** The entry of the list for a data point; starts with the id. */
	static String entry(HistorianClient.DataPoint d) {
		String iseName = d.iseName();
		String parameter = iseName.substring(iseName.lastIndexOf('.') + 1);
		StringBuilder details = new StringBuilder(parameter);
		if (d.unit() != null) {
			details.append(", ").append(d.unit());
		}
		if (d.room() != null) {
			details.append(", ").append(d.room());
		}
		return d.id() + " – " + TrendService.label(d) + " (" + details + ")";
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
		StringBuilder html = new StringBuilder("<h2>Tiles</h2>\n<table><tr><th>Order</th><th>Title</th><th>Source</th>"
				+ "<th>Chart</th><th>Period</th><th>Interval</th><th>Value</th><th></th></tr>");
		for (TrendTile t : trends.list()) {
			html.append("<tr><td>").append(t.order())
				.append("</td><td>").append(Html.escape(t.title()))
				.append("</td><td>").append(Html.escape(t.source() == TrendTile.Source.HISTORIAN
						? "CCU-Historian " + t.historianId() : "Open-Meteo rain"))
				.append("</td><td>").append(t.chart().id())
				.append("</td><td>").append(Html.escape(t.range()))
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

	private static String form(TrendService trends, TrendTile t, String editId) {
		boolean edit = editId != null && trends.get(editId).isPresent();
		TrendService.DataPoints points = trends.historianConfigured() ? trends.dataPoints()
				: new TrendService.DataPoints(List.of(), null);
		TrendTile.Source source = t == null ? TrendTile.Source.HISTORIAN : t.source();
		TrendTile.Chart chart = t == null ? TrendTile.Chart.LINE : t.chart();
		TrendTile.Aggregate aggregate = t == null ? TrendTile.Aggregate.MEAN : t.aggregate();
		StringBuilder sources = new StringBuilder();
		for (TrendTile.Source s : TrendTile.Source.values()) {
			sources.append(option(s.id(), s == TrendTile.Source.HISTORIAN ? "CCU-Historian" : "Open-Meteo rain forecast",
					s == source));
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
				case MEAN -> "mean (CCU-Historian)";
				case MIN -> "min (CCU-Historian)";
				case MAX -> "max (CCU-Historian)";
				case DELTA -> "increase of a meter, e.g. rain counter (CCU-Historian)";
				case SUM -> "sum (Open-Meteo)";
			}, a == aggregate));
		}
		return """
				<h2>%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="id" value="%s">
				<div class="row">
				<label>Title<input name="title" value="%s" maxlength="40" required></label>
				<label>Source<select name="source">%s</select></label>
				<label>CCU-Historian data point<input name="historianId" value="%s" list="historian-data-points" \
				placeholder="type a name or id" autocomplete="off"></label>
				</div>
				%s
				<div class="row">
				<label>Chart<select name="chart">%s</select></label>
				<label>Period<input name="range" value="%s" placeholder="48h"></label>
				<label>Interval<input name="interval" value="%s" placeholder="1h"></label>
				<label>Value<select name="aggregate">%s</select></label>
				</div>
				<div class="row">
				<label>Unit<input name="unit" value="%s" maxlength="10"></label>
				<label>Decimals<input name="decimals" value="%s" inputmode="numeric"></label>
				<label>Order<input name="order" value="%s" inputmode="numeric"></label>
				</div>
				<p class="muted">Period: <code>48h</code> or <code>7d</code> back from now (CCU-Historian), \
				<code>next48h</code> ahead (Open-Meteo, at most 48 h). Interval: width of one value, e.g. \
				<code>15m</code>, <code>1h</code>, <code>1d</code>; at most 400 values. The CCU-Historian id is the \
				number of the data point in the CCU-Historian: type part of its name, room or id and choose it \
				from the list. Rain from a weather station: its rain counter with \
				value "increase" and bars. The big number shows the latest value, for increase and sum the total \
				of the period.</p>
				<button type="submit">%s</button>%s
				</form>""".formatted(edit ? "Edit tile" : "New tile", PATH, Html.escape(edit ? editId : ""),
				Html.escape(t == null ? "" : t.title()), sources,
				Html.escape(historianField(t, points)), dataList(points), charts,
				Html.escape(t == null ? "48h" : t.range()), Html.escape(t == null ? "1h" : t.interval()), aggregates,
				Html.escape(t == null ? "" : t.unit()), t == null ? "1" : Integer.toString(t.decimals()),
				t == null ? Integer.toString(trends.list().size() + 1) : Integer.toString(t.order()),
				edit ? "Save" : "Add", edit ? " <a href=\"" + PATH + "\">Cancel</a>" : "");
	}

	/** The field shows the entry of the list if the data point is known, otherwise the id. */
	private static String historianField(TrendTile t, TrendService.DataPoints points) {
		if (t == null || t.historianId() == null) {
			return "";
		}
		long id = t.historianId();
		return points.list().stream().filter(d -> d.id() == id).findFirst().map(TrendsServlet::entry)
			.orElse(Long.toString(id));
	}

	private static String dataList(TrendService.DataPoints points) {
		StringBuilder html = new StringBuilder();
		if (points.error() != null) {
			html.append("<p class=\"warning\">").append(Html.escape(points.error()))
				.append(" Enter the id of the data point by hand.</p>\n");
		}
		html.append("<datalist id=\"historian-data-points\">");
		for (HistorianClient.DataPoint d : points.list()) {
			html.append("<option value=\"").append(Html.escape(entry(d))).append("\"></option>");
		}
		return html.append("</datalist>").toString();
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
