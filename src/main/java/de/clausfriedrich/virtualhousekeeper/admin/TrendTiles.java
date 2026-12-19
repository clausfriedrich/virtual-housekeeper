package de.clausfriedrich.virtualhousekeeper.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.ZoneId;
import java.util.List;

import de.clausfriedrich.virtualhousekeeper.trends.TrendChart;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile;

/** The HTML of the trend tiles, for the overview and the preview on the admin page. */
final class TrendTiles {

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
		for (TrendTile t : list) {
			html.append(tile(t, trends.series(t), zone));
		}
		return html.append("</section>\n").toString();
	}

	/** One tile: title, big value, min/max and period, chart. */
	static String tile(TrendTile t, TrendService.Series s, ZoneId zone) {
		String unit = t.unit().isEmpty() ? "" : " " + t.unit();
		StringBuilder html = new StringBuilder("<article>").append(Html.tileHead(t.title(), icon(t)));
		if (!s.hasValues()) {
			html.append("<span class=\"big\">").append(Html.dot("off")).append("–</span><small class=\"muted\">")
				.append(Html.escape(s.problem() != null ? s.problem() : "No values"))
				.append(" · ")
				.append(Html.escape(t.rangeText()))
				.append("</small>");
			return html.append("</article>\n").toString();
		}
		String big = s.big() == null ? "–" : number(s.big(), t.decimals()) + unit;
		String per = switch (t.interval()) {
			case "1h" -> "/h";
			case "1d" -> "/d";
			default -> " per " + t.interval();
		};
		String range = t.aggregate().summed() ? "max " + number(s.max(), t.decimals()) + unit + per : "min " + number(s.min(), t.decimals()) + " · max " + number(s.max(), t.decimals()) + unit;
		String small = (t.aggregate().summed() ? "total " : "") + t.rangeText() + " · " + range;
		html.append("<span class=\"big\">")
			.append(Html.escape(big))
			.append("</span><small class=\"muted\">")
			.append(Html.escape(small))
			.append("</small>");
		String label = t.title() + ": " + t.rangeText() + ", " + range;
		html.append(TrendChart.svg(t.chart(), s, zone, label));
		return html.append("</article>\n").toString();
	}

	/** Icon by unit: thermometer for temperatures, rain for millimetres, drops for percent, else a chart. */
	static String icon(TrendTile t) {
		return switch (t.unit().strip()) {
			case "°C", "°F", "K" -> "thermometer";
			case "mm", "l/m²" -> "cloud-rain";
			case "%" -> "droplets";
			default -> "chart-line";
		};
	}

	static String number(BigDecimal value, int decimals) {
		return value == null ? "–" : value.setScale(decimals, RoundingMode.HALF_UP).toPlainString();
	}

}
