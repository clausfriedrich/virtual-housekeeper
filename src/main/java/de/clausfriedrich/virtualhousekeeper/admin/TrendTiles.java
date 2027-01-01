package de.clausfriedrich.virtualhousekeeper.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.trends.TrendChart;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile;

/** The HTML of the trend tiles, for the overview and the preview on the admin page. */
final class TrendTiles {

	/** More series of a group start another chart: there are this many colours. */
	static final int MAX_SERIES = 4;

	private TrendTiles() {
	}

	/** All tiles in their own grid, or an empty string without tiles. */
	static String section(TrendService trends, ZoneId zone) {
		if (trends == null) {
			return "";
		}
		List<TrendTile> list = trends.list();
		if (list.isEmpty()) {
			return "";
		}
		StringBuilder html = new StringBuilder("<section class=\"tiles trends\">\n");
		for (List<TrendTile> group : groups(list)) {
			if (group.size() == 1) {
				html.append(tile(group.get(0), trends.series(group.get(0)), trends.now(), zone));
			}
			else {
				Map<TrendTile, TrendService.Series> series = new LinkedHashMap<>();
				group.forEach(t -> series.put(t, trends.series(t)));
				html.append(groupTile(series, trends.now(), zone));
			}
		}
		return html.append("</section>\n").toString();
	}

	/** One tile: title, big value, min/max and period, chart. */
	static String tile(TrendTile t, TrendService.Series s, Instant now, ZoneId zone) {
		StringBuilder html = new StringBuilder("<article>").append(Html.tileHead(t.title(), icon(t)));
		if (!s.hasValues()) {
			html.append("<span class=\"big\">").append(Html.dot("off")).append("–</span><small class=\"muted\">")
				.append(Html.escape(small(t, s)))
				.append("</small>");
			return html.append("</article>\n").toString();
		}
		html.append("<span class=\"big\">")
			.append(Html.escape(big(t, s)))
			.append("</span><small class=\"muted\">")
			.append(Html.escape(small(t, s)))
			.append("</small>");
		if (t.past() && t.ahead()) {
			plot(html, List.of(new TrendChart.Entry(t.chart(), s)), TrendChart.axis(List.of(s)), now, zone, label(t, s));
		}
		else {
			html.append(TrendChart.svg(t.chart(), s, zone, label(t, s)));
		}
		return html.append("</article>\n").toString();
	}

	/** Trends with the same group (upper and lower case are the same) at the place of the first one. */
	static List<List<TrendTile>> groups(List<TrendTile> list) {
		Map<String, List<TrendTile>> groups = new LinkedHashMap<>();
		for (TrendTile t : list) {
			// Ids have no space, so a trend without group never meets the name of a group.
			String key = t.group().isEmpty() ? "id " + t.id() : "group " + t.group().toLowerCase(Locale.ROOT);
			groups.computeIfAbsent(key, k -> new ArrayList<>()).add(t);
		}
		return List.copyOf(groups.values());
	}

	/**
	 * One tile for several trends: the group as title, then the charts with a line per trend. All
	 * charts show the same period, so that a time stands at the same place in each of them.
	 */
	static String groupTile(Map<TrendTile, TrendService.Series> series, Instant now, ZoneId zone) {
		List<TrendTile> tiles = List.copyOf(series.keySet());
		List<String> icons = tiles.stream().map(TrendTiles::icon).distinct().toList();
		StringBuilder html = new StringBuilder("<article class=\"group\">")
			.append(Html.tileHead(tiles.get(0).group(), icons.size() == 1 ? icons.get(0) : "chart-line"));
		TrendChart.Axis axis = TrendChart.axis(series.values());
		// Past and forecast in one tile: every chart marks the current time.
		boolean mark = tiles.stream().anyMatch(t -> t.ahead() && series.get(t).hasValues())
				&& tiles.stream().anyMatch(t -> t.past() && series.get(t).hasValues());
		for (List<TrendTile> chart : charts(tiles)) {
			List<TrendChart.Entry> entries = new ArrayList<>();
			List<String> labels = new ArrayList<>();
			// The descriptions of several trends stand side by side above their chart.
			html.append(chart.size() > 1 ? "<div class=\"legend\">" : "");
			for (TrendTile t : chart) {
				TrendService.Series s = series.get(t);
				entries.add(new TrendChart.Entry(t.chart(), s));
				html.append("<div class=\"trend s").append(entries.size()).append(chart.size() > 1 ? "\">" : " solo\">")
					.append(chart.size() > 1 ? "<span class=\"key\"></span>" : "")
					.append("<span class=\"name\">").append(Html.escape(t.title()))
					.append("</span><span class=\"value\">").append(Html.escape(s.hasValues() ? big(t, s) : "–"))
					.append("</span><small class=\"muted\">").append(Html.escape(small(t, s)))
					.append("</small></div>");
				if (s.hasValues()) {
					labels.add(label(t, s));
				}
			}
			html.append(chart.size() > 1 ? "</div>" : "");
			if (labels.isEmpty()) {
				continue;
			}
			plot(html, entries, axis, mark ? now : null, zone, String.join("; ", labels));
		}
		return html.append("</article>\n").toString();
	}

	/** A chart; above it the word "now" at the current time, {@code null} for none. */
	private static void plot(StringBuilder html, List<TrendChart.Entry> entries, TrendChart.Axis axis, Instant now,
			ZoneId zone, String label) {
		html.append("<div class=\"plot").append(now != null ? " with-now" : "").append("\">");
		if (now != null) {
			double x = Math.max(4, Math.min(96, axis.percent(now)));
			html.append(String.format(Locale.ROOT, "<span class=\"now\" style=\"left:%.1f%%\">now</span>", x));
		}
		html.append(TrendChart.svg(entries, axis, now, zone, label)).append("</div>");
	}

	/**
	 * Which trends of a group share a chart: those with the same unit. Sums and bars also need the
	 * same interval, because millimetres per hour and per day do not compare.
	 */
	private static List<List<TrendTile>> charts(List<TrendTile> tiles) {
		Map<String, List<TrendTile>> open = new LinkedHashMap<>();
		List<List<TrendTile>> charts = new ArrayList<>();
		for (TrendTile t : tiles) {
			boolean perInterval = t.aggregate().summed() || t.chart() == TrendTile.Chart.BAR;
			String key = t.unit().isEmpty() ? "id " + t.id()
					: "unit " + t.unit() + " " + t.aggregate().summed() + (perInterval ? " " + t.intervalDuration() : "");
			List<TrendTile> chart = open.get(key);
			if (chart == null || chart.size() == MAX_SERIES) {
				chart = new ArrayList<>();
				open.put(key, chart);
				charts.add(chart);
			}
			chart.add(t);
		}
		return charts;
	}

	private static String big(TrendTile t, TrendService.Series s) {
		if (s.ahead() != null) {
			// Totals of the past and of the forecast, in the order of the period below. Narrow tiles break
			// the line only before the second number.
			return number(s.big(), t.decimals()) + "\u00a0/ " + number(s.ahead(), t.decimals())
					+ unit(t).replace(' ', '\u00a0');
		}
		return s.big() == null ? "–" : number(s.big(), t.decimals()) + unit(t);
	}

	private static String small(TrendTile t, TrendService.Series s) {
		if (!s.hasValues()) {
			return (s.problem() != null ? s.problem() : "No values") + " · " + t.rangeText();
		}
		return (t.aggregate().summed() ? "total " : "") + t.rangeText() + " · " + minMax(t, s);
	}

	private static String label(TrendTile t, TrendService.Series s) {
		return t.title() + ": " + t.rangeText() + ", " + minMax(t, s);
	}

	private static String minMax(TrendTile t, TrendService.Series s) {
		String max = "max " + number(s.max(), t.decimals()) + unit(t);
		if (!t.aggregate().summed()) {
			return "min " + number(s.min(), t.decimals()) + " · " + max;
		}
		return max + switch (t.interval()) {
			case "1h" -> "/h";
			case "1d" -> "/d";
			default -> " per " + t.interval();
		};
	}

	private static String unit(TrendTile t) {
		return t.unit().isEmpty() ? "" : " " + t.unit();
	}

	/** Icon by unit: e.g. thermometer for temperatures, rain for millimetres; else a chart. */
	static String icon(TrendTile t) {
		return switch (t.unit().strip()) {
			case "°C", "°F", "K" -> "thermometer";
			case "mm", "l/m²" -> "cloud-rain";
			case "%" -> "droplets";
			case "km/h", "m/s" -> "wind";
			case "W/m²" -> "sun";
			default -> "chart-line";
		};
	}

	static String number(BigDecimal value, int decimals) {
		return value == null ? "–" : value.setScale(decimals, RoundingMode.HALF_UP).toPlainString();
	}

}
