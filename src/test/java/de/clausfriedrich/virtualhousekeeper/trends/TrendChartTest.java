package de.clausfriedrich.virtualhousekeeper.trends;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Point;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Series;

class TrendChartTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	private static final Instant FROM = Instant.parse("2026-12-13T05:00:00Z");

	private static Series series(BigDecimal... values) {
		List<Point> points = new ArrayList<>();
		for (int i = 0; i < values.length; i++) {
			Instant b = FROM.plus(Duration.ofHours(i));
			BigDecimal v = values[i];
			points.add(new Point(b, b.plus(Duration.ofHours(1)), v, v == null ? null : v.subtract(BigDecimal.ONE),
					v == null ? null : v.add(BigDecimal.ONE)));
		}
		return new Series(FROM, FROM.plus(Duration.ofHours(values.length)), points, null, null, null, null);
	}

	private static BigDecimal d(String s) {
		return new BigDecimal(s);
	}

	@Test
	void lineIsBrokenAtGaps() {
		String svg = TrendChart.svg(TrendTile.Chart.LINE, series(d("21"), d("22"), null, d("21.5"), d("22")), ZONE,
				"Kitchen <x>");
		assertTrue(svg.startsWith("<svg class=\"chart\""), svg);
		assertTrue(svg.contains("<title>Kitchen &lt;x&gt;</title>"), svg);
		String path = svg.substring(svg.indexOf(" d=\"") + 4);
		path = path.substring(0, path.indexOf('"'));
		assertEquals(2, path.chars().filter(c -> c == 'M').count(), path);
	}

	@Test
	void bandDrawsAPolygonAndTheLine() {
		String svg = TrendChart.svg(TrendTile.Chart.BAND, series(d("21"), d("22"), d("23")), ZONE, "x");
		assertTrue(svg.contains("<polygon class=\"band\""), svg);
		assertTrue(svg.contains("<path class=\"line\""), svg);
	}

	@Test
	void barsStartAtZeroAndSkipZeros() {
		String svg = TrendChart.svg(TrendTile.Chart.BAR, series(d("0"), d("1.2"), d("0.4"), null), ZONE, "Rain");
		assertEquals(2, svg.split("<rect ").length - 1, svg);
		assertTrue(svg.contains("class=\"base\""), svg);
	}

	@Test
	void midnightIsMarked() {
		BigDecimal[] values = new BigDecimal[48];
		java.util.Arrays.fill(values, d("20"));
		String svg = TrendChart.svg(TrendTile.Chart.LINE, series(values), ZONE, "x");
		assertEquals(2, svg.split("class=\"day\"").length - 1, "two midnights in 48 h: " + svg);
	}

	@Test
	void noValuesNoChart() {
		assertEquals("", TrendChart.svg(TrendTile.Chart.LINE, series(null, null), ZONE, "x"));
		assertFalse(series(null, null).hasValues());
	}

}
