package de.clausfriedrich.virtualhousekeeper.trends;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Point;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Series;

/**
 * Draws the small chart of a trend tile as inline SVG, without scripts or libraries. The chart
 * stretches to the width of the tile; colours come from Pico CSS, so it fits light and dark mode.
 * Intervals without values stay empty. Thin vertical lines mark local midnight.
 */
public final class TrendChart {

	static final int WIDTH = 300;

	static final int HEIGHT = 80;

	/** Space above and below the line, in pixels of the view box. */
	private static final double PAD = 4;

	private TrendChart() {
	}

	/**
	 * @param label text for screen readers and the tooltip, e.g. "Kitchen: last 48 h, min 21.4 °C, max 23.2 °C"
	 * @return the {@code <svg>} element, or an empty string without values
	 */
	public static String svg(TrendTile.Chart chart, Series series, ZoneId zone, String label) {
		return svg(List.of(new Entry(chart, series)), axis(List.of(series)), null, zone, label);
	}

	/** The period a chart shows. */
	public record Axis(Instant from, Instant to) {

		/** Position of a time, in percent of the width. */
		public double percent(Instant t) {
			double span = to.toEpochMilli() - from.toEpochMilli();
			return Math.max(0, Math.min(100, (t.toEpochMilli() - from.toEpochMilli()) / span * 100));
		}
	}

	/** From the earliest start to the latest end of the series with values, {@code null} without any. */
	public static Axis axis(Collection<Series> series) {
		List<Series> shown = series.stream().filter(Series::hasValues).toList();
		return shown.isEmpty() ? null
				: new Axis(shown.stream().map(Series::from).min(Instant::compareTo).orElseThrow(),
						shown.stream().map(Series::to).max(Instant::compareTo).orElseThrow());
	}

	/** One series of a chart and how it is drawn. */
	public record Entry(TrendTile.Chart chart, Series series) {
	}

	/**
	 * Several series on one time axis and one value axis; the n-th has the CSS class {@code s<n>}.
	 * Bars of the same interval stand side by side.
	 *
	 * @param entries those without values are left out but keep their number
	 * @param axis    the period the chart shows; it may be longer than that of the entries
	 * @param now     where a line marks the current time, {@code null} for none
	 * @return the {@code <svg>} element, or an empty string without values
	 */
	public static String svg(List<Entry> entries, Axis axis, Instant now, ZoneId zone, String label) {
		List<Entry> shown = entries.stream().filter(e -> e.series().hasValues()).toList();
		if (shown.isEmpty()) {
			return "";
		}
		Scale s = scale(shown, axis);
		StringBuilder svg = new StringBuilder();
		svg.append("<svg class=\"chart\" viewBox=\"0 0 ").append(WIDTH).append(' ').append(HEIGHT)
			.append("\" preserveAspectRatio=\"none\" role=\"img\" aria-label=\"").append(escape(label))
			.append("\"><title>").append(escape(label)).append("</title>");
		midnights(svg, s, zone);
		Map<Instant, List<Integer>> bars = new HashMap<>();
		for (int i = 0; i < entries.size(); i++) {
			Entry e = entries.get(i);
			int number = i;
			if (e.chart() == TrendTile.Chart.BAR) {
				e.series().points().stream().filter(p -> p.value() != null)
					.forEach(p -> bars.computeIfAbsent(p.begin(), t -> new ArrayList<>()).add(number));
			}
		}
		for (int i = 0; i < entries.size(); i++) {
			Entry e = entries.get(i);
			if (!e.series().hasValues()) {
				continue;
			}
			if (i > 0) {
				svg.append("<g class=\"s").append(i + 1).append("\">");
			}
			switch (e.chart()) {
				case LINE -> line(svg, e.series(), s);
				case BAND -> {
					band(svg, e.series(), s);
					line(svg, e.series(), s);
				}
				case BAR -> bars(svg, e.series(), i, s, bars);
			}
			if (i > 0) {
				svg.append("</g>");
			}
		}
		if (!bars.isEmpty()) {
			double base = s.y(BigDecimal.ZERO);
			svg.append("<line class=\"base\" x1=\"0\" x2=\"").append(WIDTH).append("\" y1=\"").append(f(base))
				.append("\" y2=\"").append(f(base)).append("\"/>");
		}
		if (now != null) {
			double x = s.x(now);
			svg.append("<line class=\"now\" x1=\"").append(f(x)).append("\" x2=\"").append(f(x))
				.append("\" y1=\"0\" y2=\"").append(HEIGHT).append("\"/>");
		}
		return svg.append("</svg>").toString();
	}

	private record Scale(Axis axis, double lo, double hi) {

		double x(Instant t) {
			return axis.percent(t) * WIDTH / 100;
		}

		double y(BigDecimal v) {
			return HEIGHT - PAD - (v.doubleValue() - lo) / (hi - lo) * (HEIGHT - 2 * PAD);
		}
	}

	private static Scale scale(List<Entry> entries, Axis axis) {
		double lo = Double.MAX_VALUE;
		double hi = -Double.MAX_VALUE;
		for (Entry e : entries) {
			for (Point p : e.series().points()) {
				if (p.value() == null) {
					continue;
				}
				lo = Math.min(lo, p.value().doubleValue());
				hi = Math.max(hi, p.value().doubleValue());
				if (e.chart() == TrendTile.Chart.BAND && p.min() != null && p.max() != null) {
					lo = Math.min(lo, p.min().doubleValue());
					hi = Math.max(hi, p.max().doubleValue());
				}
			}
		}
		if (entries.stream().anyMatch(e -> e.chart() == TrendTile.Chart.BAR)) {
			// Bars start at zero; all zero still shows the base line.
			lo = Math.min(0, lo);
			hi = Math.max(0, hi);
			if (hi - lo < 1e-9) {
				hi = lo + 1;
			}
			return new Scale(axis, lo, hi + (hi - lo) * 0.05);
		}
		// At least one unit high, so that a flat course does not look like a storm.
		double span = hi - lo;
		if (span < 1) {
			double mid = (hi + lo) / 2;
			lo = mid - 0.5;
			hi = mid + 0.5;
		}
		return new Scale(axis, lo, hi);
	}

	private static void midnights(StringBuilder svg, Scale s, ZoneId zone) {
		if (ChronoUnit.DAYS.between(s.axis().from(), s.axis().to()) > 14) {
			return;
		}
		ZonedDateTime t = s.axis().from().atZone(zone).truncatedTo(ChronoUnit.DAYS).plusDays(1);
		for (; t.toInstant().isBefore(s.axis().to()); t = t.plusDays(1)) {
			double x = s.x(t.toInstant());
			svg.append("<line class=\"day\" x1=\"").append(f(x)).append("\" x2=\"").append(f(x))
				.append("\" y1=\"0\" y2=\"").append(HEIGHT).append("\"/>");
		}
	}

	private static void line(StringBuilder svg, Series series, Scale s) {
		StringBuilder d = new StringBuilder();
		List<Point> run = new ArrayList<>();
		for (Point p : series.points()) {
			if (p.value() == null) {
				appendRun(d, run, s);
				run.clear();
			}
			else {
				run.add(p);
			}
		}
		appendRun(d, run, s);
		svg.append("<path class=\"line\" d=\"").append(d.toString().strip()).append("\"/>");
	}

	/** A run of one value is drawn as a short horizontal line over its interval. */
	private static void appendRun(StringBuilder d, List<Point> run, Scale s) {
		if (run.isEmpty()) {
			return;
		}
		if (run.size() == 1) {
			Point p = run.get(0);
			d.append("M").append(f(s.x(p.begin()))).append(' ').append(f(s.y(p.value())))
				.append(" L").append(f(s.x(p.end()))).append(' ').append(f(s.y(p.value()))).append(' ');
			return;
		}
		char cmd = 'M';
		for (Point p : run) {
			d.append(cmd).append(f(s.x(mid(p)))).append(' ').append(f(s.y(p.value()))).append(' ');
			cmd = 'L';
		}
	}

	private static void band(StringBuilder svg, Series series, Scale s) {
		List<Point> run = new ArrayList<>();
		for (Point p : series.points()) {
			if (p.value() == null || p.min() == null || p.max() == null) {
				bandRun(svg, run, s);
				run.clear();
			}
			else {
				run.add(p);
			}
		}
		bandRun(svg, run, s);
	}

	private static void bandRun(StringBuilder svg, List<Point> run, Scale s) {
		if (run.size() < 2) {
			return;
		}
		StringBuilder points = new StringBuilder();
		for (Point p : run) {
			points.append(f(s.x(mid(p)))).append(',').append(f(s.y(p.max()))).append(' ');
		}
		for (int i = run.size() - 1; i >= 0; i--) {
			Point p = run.get(i);
			points.append(f(s.x(mid(p)))).append(',').append(f(s.y(p.min()))).append(' ');
		}
		svg.append("<polygon class=\"band\" points=\"").append(points.toString().strip()).append("\"/>");
	}

	/** @param all the numbers of the bar series that have a value at the start of an interval; they share its width */
	private static void bars(StringBuilder svg, Series series, int number, Scale s,
			Map<Instant, List<Integer>> all) {
		double base = s.y(BigDecimal.ZERO);
		for (Point p : series.points()) {
			if (p.value() == null || p.value().signum() == 0) {
				continue;
			}
			List<Integer> sharing = all.get(p.begin());
			double width = (s.x(p.end()) - s.x(p.begin())) / sharing.size();
			double x1 = s.x(p.begin()) + width * sharing.indexOf(number);
			double gap = Math.min(1, width * 0.15);
			double y = s.y(p.value());
			svg.append("<rect class=\"bar\" x=\"").append(f(x1 + gap / 2)).append("\" y=\"")
				.append(f(Math.min(y, base))).append("\" width=\"").append(f(Math.max(0.5, width - gap)))
				.append("\" height=\"").append(f(Math.abs(base - y))).append("\"/>");
		}
	}

	private static Instant mid(Point p) {
		return p.begin().plusMillis((p.end().toEpochMilli() - p.begin().toEpochMilli()) / 2);
	}

	private static String f(double v) {
		return String.format(Locale.ROOT, "%.1f", v);
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

}
