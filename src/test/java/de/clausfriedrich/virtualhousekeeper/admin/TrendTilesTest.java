package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.trends.TrendService;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Point;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService.Series;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Aggregate;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Chart;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Source;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;

class TrendTilesTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	private static final Instant NOW = Instant.parse("2026-12-15T12:20:00Z");

	private static final Instant HOUR = Instant.parse("2026-12-15T12:00:00Z");

	private static TrendTile station(String group) {
		return new TrendTile("station", "Measured", Source.HISTORIAN, 1293L, Chart.BAR, "48h", "1h", Aggregate.DELTA,
				"mm", 1, 1, group);
	}

	private static TrendTile forecast(String group) {
		return new TrendTile("forecast", "Forecast", Source.OPEN_METEO, null, Chart.BAR, "next48h", "1h",
				Aggregate.SUM, "mm", 1, 3, group);
	}

	private static TrendTile temperature(String id, String unit, String group) {
		return new TrendTile(id, id, Source.HISTORIAN, 1304L, Chart.LINE, "48h", "1h", Aggregate.MEAN, unit, 1, 2,
				group);
	}

	private static Series series(TrendTile t, IntFunction<String> value) {
		Instant from = t.ahead() ? HOUR : HOUR.plusSeconds(3600).minus(t.rangeDuration());
		List<Point> points = new ArrayList<>();
		for (int i = 0; i < 48; i++) {
			Instant b = from.plus(Duration.ofHours(i));
			points.add(new Point(b, b.plusSeconds(3600), new BigDecimal(value.apply(i)), null, null));
		}
		return new Series(from, from.plus(t.rangeDuration()), points, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.TEN,
				null);
	}

	private static String tile(Map<TrendTile, Series> series) {
		return TrendTiles.groupTile(series, NOW, ZONE);
	}

	private static int count(String text, String part) {
		return text.split(java.util.regex.Pattern.quote(part), -1).length - 1;
	}

	@Test
	void groupsStandAtTheirFirstTrend() {
		TrendTile own = temperature("own", "°C", "");
		List<List<TrendTile>> groups = TrendTiles.groups(List.of(station("Rain"), own, forecast("rain ")));
		assertEquals(List.of(List.of("station", "forecast"), List.of("own")),
				groups.stream().map(g -> g.stream().map(TrendTile::id).toList()).toList());
	}

	@Test
	void measuredAndForecastShareOneChart() {
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		m.put(station("Rain <1>"), series(station(""), i -> "1"));
		m.put(forecast("Rain <1>"), series(forecast(""), i -> "2"));
		String html = tile(m);
		assertTrue(html.contains("Rain &lt;1&gt;"), html);
		assertEquals(1, count(html, "<svg class=\"chart\""), html);
		assertEquals(96, count(html, "class=\"bar\""), html);
		assertEquals(1, count(html, "<g class=\"s2\">"), html);
		// 95 hours in total, 47 h 20 min of them are over
		assertTrue(html.contains("style=\"left:49.8%\">now</span>"), html);
		assertEquals(1, count(html, "<line class=\"now\""), html);
	}

	@Test
	void measuredTemperatureAndForecastShareOneChart() {
		TrendTile next = new TrendTile("next", "Forecast", Source.OPEN_METEO, null, Chart.LINE, "next48h", "1h",
				Aggregate.MEAN, "°C", 1, 3, "Temperature", HourlyValue.TEMPERATURE);
		TrendTile past = temperature("past", "°C", "Temperature");
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		m.put(past, series(past, i -> "4"));
		m.put(next, series(next, i -> "6"));
		String html = tile(m);
		assertEquals(1, count(html, "<svg class=\"chart\""), html);
		assertEquals(1, count(html, "<line class=\"now\""), html);
	}

	@Test
	void allChartsOfATileShareTheTimeAxis() {
		TrendTile past = temperature("past", "°C", "Weather");
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		m.put(past, series(past, i -> "4"));
		m.put(forecast("Weather"), series(forecast(""), i -> "2"));
		String html = tile(m);
		assertEquals(2, count(html, "<svg class=\"chart\""), "other units: " + html);
		assertEquals(2, count(html, "style=\"left:49.8%\">now</span>"), html);
		// 95 hours: the line ends at hour 47.5, the first bar starts at hour 47
		assertTrue(html.contains("L150.0 "), html);
		assertTrue(html.contains("class=\"bar\" x=\"148.7\""), html);
	}

	@Test
	void pastAndForecastOfOneTrendShowBothTotalsAndTheCurrentTime(@TempDir Path dir) {
		TrendTile t = new TrendTile("rain", "Rain", Source.OPEN_METEO, null, Chart.BAR, "48h+next48h", "1h",
				Aggregate.SUM, "mm", 1, 1);
		Instant from = HOUR.minusSeconds(47 * 3600);
		List<Point> points = new ArrayList<>();
		for (int i = 0; i < 95; i++) {
			points.add(new Point(from.plusSeconds(3600L * i), from.plusSeconds(3600L * (i + 1)), BigDecimal.ONE, null, null));
		}
		Series s = new Series(from, HOUR.plusSeconds(48 * 3600), points, new BigDecimal("3.2"), BigDecimal.ONE,
				BigDecimal.ONE, null, new BigDecimal("5"));
		String html = TrendTiles.tile(t, s, NOW, ZONE);
		assertTrue(html.contains("3.2\u00a0/ 5.0\u00a0mm"), html);
		assertTrue(html.contains("total last 48 h / next 48 h · max 1.0 mm/h"), html);
		assertTrue(html.contains("style=\"left:49.8%\">now</span>"), html);
		try (TrendService trends = new TrendService(null, null, dir, Clock.fixed(NOW, ZONE), ZONE)) {
			String form = TrendsServlet.form(trends, t, null);
			assertTrue(form.contains("name=\"past\" value=\"48h\"") && form.contains("name=\"ahead\" value=\"48h\""), form);
		}
	}

	@Test
	void formOffersAndKeepsTheForecast(@TempDir Path dir) {
		try (TrendService trends = new TrendService(null, null, dir, Clock.fixed(NOW, ZONE), ZONE)) {
			String empty = TrendsServlet.form(trends, null, null);
			assertEquals(HourlyValue.values().length, count(empty, "<option value=\"openmeteo:"), empty);
			TrendTile saved = trends.save(new TrendTile("", "Sun", Source.OPEN_METEO, null, Chart.LINE, "next48h", "1h",
					Aggregate.MEAN, "W/m²", 0, 1, "", HourlyValue.RADIATION));
			String form = TrendsServlet.form(trends, saved, saved.id());
			assertTrue(form.contains("<option value=\"openmeteo:shortwave_radiation\" selected>"), form);
		}
	}

	@Test
	void barsOfTheSameHourStandSideBySide() {
		TrendTile a = station("Rain");
		TrendTile b = a.withId("other");
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		m.put(a, series(a, i -> i == 0 ? "1" : "0"));
		m.put(b, series(b, i -> i == 0 ? "1" : "0"));
		String html = tile(m);
		// One hour is 6.25 wide, each bar has half of it
		assertTrue(html.contains("class=\"bar\" x=\"0.2\"") && html.contains("class=\"bar\" x=\"3.4\""), html);
		assertFalse(html.contains("class=\"now\""), "only the past");
	}

	@Test
	void otherUnitsGetTheirOwnChart() {
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		for (TrendTile t : List.of(station("Weather"), temperature("garden", "°C", "Weather"),
				temperature("attic", "°C", "Weather"), temperature("x", "", "Weather"),
				temperature("y", "", "Weather"))) {
			m.put(t, series(t, i -> "3"));
		}
		String html = tile(m);
		assertEquals(4, count(html, "<svg class=\"chart\""), html);
		assertEquals(1, count(html, "<div class=\"legend\"><div class=\"trend s1\">"), "side by side: " + html);
		assertEquals(2, count(html, "class=\"key\""), "only charts with several trends need the colours");
	}

	@Test
	void formShowsDataPointAndGroup(@TempDir Path dir) {
		try (TrendService trends = new TrendService(null, null, dir, Clock.fixed(NOW, ZONE), ZONE)) {
			TrendTile saved = trends.save(station("Rain"));
			String form = TrendsServlet.form(trends, saved, saved.id());
			assertTrue(form.contains("name=\"historianId\" value=\"1293\" list=\"" + HistorianDataPoints.LIST + "\""), form);
			assertTrue(form.contains("name=\"group\" value=\"Rain\""), form);
			assertTrue(form.contains("<option value=\"Rain\"></option>"), form);
		}
	}

	@Test
	void trendWithoutValuesKeepsTheOthers() {
		Map<TrendTile, Series> m = new LinkedHashMap<>();
		m.put(station("Rain"), new Series(HOUR, NOW, List.of(), null, null, null, "No current values"));
		m.put(forecast("Rain"), series(forecast(""), i -> "2"));
		String html = tile(m);
		assertTrue(html.contains("No current values · last 48 h"), html);
		assertEquals(48, count(html, "class=\"bar\""), html);
		assertFalse(html.contains("class=\"now\""), html);
	}

}
