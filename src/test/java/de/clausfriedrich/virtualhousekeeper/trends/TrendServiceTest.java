package de.clausfriedrich.virtualhousekeeper.trends;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Aggregate;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Chart;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Source;
import de.clausfriedrich.virtualhousekeeper.weather.Forecast;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;

class TrendServiceTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	/** 05:20 local time. */
	private static final Instant NOW = Instant.parse("2026-12-15T04:20:00Z");

	@TempDir
	Path dir;

	/** Answers with one bucket per hour; records the calls. */
	static final class FakeHistorian implements HistorianClient {

		final List<String> calls = new ArrayList<>();

		RuntimeException failure;

		int dataPointCalls;

		@Override
		public List<DataPoint> dataPoints() {
			dataPointCalls++;
			if (failure != null) {
				throw failure;
			}
			return List.of(new DataPoint(30, "BidCos-RF.X:1.TEMPERATURE", "Aussen", null, null, "°C", "FLOAT"),
					new DataPoint(-12, "Computed.Astronomy.MOON_ILLUMINATION", "Moon illumination", null, null, "%",
							"FLOAT"),
					new DataPoint(7, "SysVar.1.VALUE", null, null, null, null, "BOOL"),
					new DataPoint(5, "HmIP-RF.Y:1.ACTUAL_TEMPERATURE", "Bad", "Bad", null, "°C", "FLOAT"));
		}

		@Override
		public Map<Long, Statistics> statistics(List<Long> ids, int hours) {
			return Map.of();
		}

		@Override
		public Map<Long, List<Bucket>> series(List<Long> ids, Instant begin, String interval) {
			calls.add("series " + ids + " " + begin + " " + interval);
			if (failure != null) {
				throw failure;
			}
			Map<Long, List<Bucket>> result = new TreeMap<>();
			for (Long id : ids) {
				List<Bucket> buckets = new ArrayList<>();
				for (Instant t = begin; t.isBefore(NOW); t = t.plus(Duration.ofHours(1))) {
					boolean gap = t.equals(begin.plus(Duration.ofHours(3)));
					BigDecimal v = BigDecimal.valueOf(20 + buckets.size() % 5);
					buckets.add(gap ? new Bucket(t, t.plusSeconds(3600), 0, null, null, null, null, null)
							: new Bucket(t, t.plusSeconds(3600), 10, v.subtract(BigDecimal.ONE), v.add(BigDecimal.ONE), v,
									v.add(new BigDecimal("0.5")), null));
				}
				result.put(id, buckets);
			}
			return result;
		}

		@Override
		public Map<Long, List<Bucket>> counterDeltas(List<Long> ids, Instant begin, String interval) {
			calls.add("delta " + ids + " " + begin + " " + interval);
			return Map.of(ids.get(0), List.of(new Bucket(begin, begin.plus(Duration.ofDays(1)), 3, null, null, null, null,
					new BigDecimal("1.5")), new Bucket(begin.plus(Duration.ofDays(1)), begin.plus(Duration.ofDays(2)), 0,
							null, null, null, null, BigDecimal.ZERO)));
		}

		@Override
		public void close() {
		}

	}

	private TrendService service(HistorianClient historian, Forecast forecast, Instant now) {
		return new TrendService(historian, () -> forecast, dir, Clock.fixed(now, ZoneOffset.UTC), ZONE);
	}

	@Test
	void tilesAreSavedLoadedAndDeleted() throws Exception {
		TrendService s = service(null, null, NOW);
		TrendTile saved = s.save(TrendTileTest.line().withId(null));
		assertEquals("kuche", saved.id(), "made from the title");
		assertEquals("kuche-2", s.save(TrendTileTest.line().withId("")).id());
		s.save(TrendTileTest.forecast());
		assertTrue(Files.readString(dir.resolve("trends.json")).contains("\"type\" : \"historian\""));

		TrendService again = service(null, null, NOW);
		assertEquals(List.of("kuche", "kuche-2", "regen"), again.list().stream().map(TrendTile::id).toList());
		assertEquals(277L, again.get("kuche").orElseThrow().historianId());
		again.delete("kuche-2");
		assertEquals(2, service(null, null, NOW).list().size());
	}

	@Test
	void groupIsSavedAndLoaded() throws Exception {
		TrendService s = service(null, null, NOW);
		s.save(TrendTileTest.line());
		assertTrue(!Files.readString(dir.resolve("trends.json")).contains("group"), "only written if set");
		s.save(new TrendTile("", "Regen", Source.OPEN_METEO, null, Chart.BAR, "next48h", "1h", Aggregate.SUM, "mm", 1,
				9, " Wetter "));
		List<TrendTile> again = service(null, null, NOW).list();
		assertEquals(List.of("", "Wetter"), again.stream().map(TrendTile::group).toList());
		assertEquals("Wetter", again.get(1).withId("other").group());
		assertThrows(IllegalArgumentException.class, () -> s.save(new TrendTile("", "Regen", Source.OPEN_METEO, null,
				Chart.BAR, "next48h", "1h", Aggregate.SUM, "mm", 1, 9, "x".repeat(41))));
	}

	@Test
	void invalidTileIsNotSaved() {
		TrendService s = service(null, null, NOW);
		assertThrows(IllegalArgumentException.class, () -> s.save(new TrendTile("x", "X", Source.HISTORIAN, null,
				Chart.LINE, "48h", "1h", Aggregate.MEAN, "", 1, 1)));
		assertTrue(s.list().isEmpty());
	}

	@Test
	void brokenFileIsReported() throws Exception {
		Files.writeString(dir.resolve("trends.json"), "{\"tiles\":[{\"id\":\"x\"}]}");
		assertThrows(IllegalStateException.class, () -> service(null, null, NOW));
	}

	@Test
	void periodEndsWithTheCurrentInterval() {
		TrendService s = service(null, null, NOW);
		assertEquals(Instant.parse("2026-12-15T04:00:00Z"), s.floor(NOW, Duration.ofHours(1)));
		assertEquals(Instant.parse("2026-12-13T05:00:00Z"), s.begin(TrendTileTest.line(), NOW),
				"48 values, the last one 05:00 to 06:00 local");
		assertEquals(Instant.parse("2026-12-14T23:00:00Z"), s.floor(NOW, Duration.ofDays(1)), "local midnight");
		assertEquals(Instant.parse("2026-12-15T04:15:00Z"), s.floor(NOW, Duration.ofMinutes(15)));
	}

	@Test
	void historianValuesAreFetchedAndShown() {
		FakeHistorian h = new FakeHistorian();
		TrendService s = service(h, null, NOW);
		TrendTile tile = s.save(TrendTileTest.line());
		TrendTile second = s.save(new TrendTile("buero", "Büro", Source.HISTORIAN, 273L, Chart.BAND, "48h", "1h",
				Aggregate.MEAN, "°C", 1, 2));
		assertEquals("Not fetched yet", s.series(tile).problem());
		s.refresh();
		assertEquals(1, h.calls.size(), "one call for both data points: " + h.calls);
		assertTrue(h.calls.get(0).startsWith("series [277, 273] 2026-12-13T05:00:00Z 1h"), h.calls.get(0));

		TrendService.Series series = s.series(tile);
		assertNull(series.problem());
		assertEquals(48, series.points().size());
		assertNull(series.points().get(3).value(), "gap stays empty");
		assertEquals(Instant.parse("2026-12-15T04:00:00Z"), series.points().get(47).begin());
		assertEquals(new BigDecimal("22.5"), series.big(), "latest value: last of the current hour (47 % 5 = 2)");
		assertEquals(new BigDecimal("20"), series.min());
		assertEquals(new BigDecimal("24"), series.max());
		assertTrue(s.series(second).hasValues());
	}

	@Test
	void oldOrFailedValuesAreNotShown() {
		FakeHistorian h = new FakeHistorian();
		TrendService s = service(h, null, NOW);
		TrendTile tile = s.save(TrendTileTest.line());
		h.failure = new IllegalStateException("down");
		s.refresh();
		assertEquals("CCU-Historian not readable", s.series(tile).problem());
		h.failure = null;
		s.refresh();
		assertTrue(s.series(tile).hasValues());
		// 31 minutes later without a new fetch
		TrendService later = new TrendService(h, () -> null, dir, Clock.fixed(NOW.plus(Duration.ofMinutes(31)),
				ZoneOffset.UTC), ZONE);
		assertEquals("Not fetched yet", later.series(tile).problem());
		assertEquals("CCU-Historian not configured", service(null, null, NOW).series(tile).problem());
	}

	@Test
	void counterIncreaseIsSummed() {
		FakeHistorian h = new FakeHistorian();
		TrendService s = service(h, null, NOW);
		TrendTile tile = s.save(new TrendTile("regen-station", "Regen gemessen", Source.HISTORIAN, 5L, Chart.BAR, "2d",
				"1d", Aggregate.DELTA, "mm", 1, 3));
		s.refresh();
		assertTrue(h.calls.get(0).startsWith("delta [5] 2026-12-13T23:00:00Z 1d"), h.calls.get(0));
		TrendService.Series series = s.series(tile);
		assertEquals(new BigDecimal("1.5"), series.big());
		assertEquals(BigDecimal.ZERO, series.points().get(1).value(), "no increase is a value, not a gap");
	}

	@Test
	void forecastTileSumsTheHourlyRain() {
		Map<Instant, BigDecimal> hourly = new TreeMap<>();
		for (int i = -2; i < 60; i++) {
			hourly.put(Instant.parse("2026-12-15T04:00:00Z").plus(Duration.ofHours(i)), new BigDecimal("0.5"));
		}
		Forecast f = new Forecast(NOW.minus(Duration.ofMinutes(30)), Map.of(LocalDate.of(2026, 12, 15),
				new Forecast.Day(null, null, null, null)), Map.of(HourlyValue.PRECIPITATION, hourly));
		TrendService s = service(null, f, NOW);
		TrendTile tile = new TrendTile("regen", "Regen", Source.OPEN_METEO, null, Chart.BAR, "next48h", "6h",
				Aggregate.SUM, "mm", 1, 1);
		TrendService.Series series = s.series(tile);
		assertEquals(8, series.points().size());
		assertEquals(Instant.parse("2026-12-15T04:00:00Z"), series.from(), "starts with the current hour");
		assertEquals(new BigDecimal("3.0"), series.points().get(0).value());
		assertEquals(new BigDecimal("24.0"), series.big(), "total of the period");

		assertEquals("No forecast", service(null, null, NOW).series(tile).problem());
		Forecast old = new Forecast(NOW.minus(Duration.ofHours(7)), Map.of(),
				Map.of(HourlyValue.PRECIPITATION, hourly));
		assertFalse(service(null, old, NOW).series(tile).hasValues());
	}

	private static TrendTile forecast(HourlyValue value, String interval, Aggregate aggregate) {
		return new TrendTile("t", "T", Source.OPEN_METEO, null, Chart.LINE, "next48h", interval, aggregate,
				value.unit(), 1, 1, "", value);
	}

	@Test
	void forecastOfOtherValuesHasMeanMinAndMax() {
		Map<Instant, BigDecimal> hourly = new TreeMap<>();
		for (int i = 0; i < 48; i++) {
			hourly.put(Instant.parse("2026-12-15T04:00:00Z").plus(Duration.ofHours(i)), BigDecimal.valueOf(i));
		}
		TrendService s = service(null, new Forecast(NOW, Map.of(), Map.of(HourlyValue.TEMPERATURE, hourly)), NOW);
		TrendService.Series hours = s.series(forecast(HourlyValue.TEMPERATURE, "1h", Aggregate.MEAN));
		assertEquals(48, hours.points().size());
		assertEquals(0, BigDecimal.ZERO.compareTo(hours.big()), "the current hour, not the last one or the total");
		assertEquals(0, new BigDecimal("47").compareTo(hours.max()));
		assertEquals(new BigDecimal("1"), s.series(forecast(HourlyValue.TEMPERATURE, "3h", Aggregate.MEAN)).big());
		assertEquals(new BigDecimal("0"), s.series(forecast(HourlyValue.TEMPERATURE, "3h", Aggregate.MIN)).big());
		assertEquals(new BigDecimal("2"), s.series(forecast(HourlyValue.TEMPERATURE, "3h", Aggregate.MAX)).big());
		assertEquals("No forecast", s.series(forecast(HourlyValue.WIND, "1h", Aggregate.MEAN)).problem());
	}

	@Test
	void forecastOfThePastHasThePeriodOfTheHistorian() {
		Instant hour = Instant.parse("2026-12-15T04:00:00Z");
		Map<Instant, BigDecimal> hourly = new TreeMap<>();
		for (int i = -200; i < 48; i++) {
			hourly.put(hour.plus(Duration.ofHours(i)), BigDecimal.valueOf(i));
		}
		FakeHistorian h = new FakeHistorian();
		TrendService s = service(h, new Forecast(NOW, Map.of(), Map.of(HourlyValue.TEMPERATURE, hourly,
				HourlyValue.PRECIPITATION, hourly)), NOW);
		TrendTile measured = s.save(TrendTileTest.line());
		s.refresh();
		TrendTile tile = new TrendTile("t", "T", Source.OPEN_METEO, null, Chart.LINE, "48h", "1h", Aggregate.MEAN, "°C",
				1, 1, "", HourlyValue.TEMPERATURE);
		TrendService.Series back = s.series(tile);
		assertEquals(s.series(measured).from(), back.from());
		assertEquals(s.series(measured).to(), back.to());
		assertEquals(48, back.points().stream().filter(p -> p.value() != null).count());
		assertEquals(hour, back.points().get(47).begin());
		assertEquals(0, BigDecimal.ZERO.compareTo(back.big()), "the current hour");

		TrendService.Series days = s.series(new TrendTile("d", "D", Source.OPEN_METEO, null, Chart.BAR, "7d", "1d",
				Aggregate.SUM, "mm", 1, 1));
		assertEquals(7, days.points().size());
		// 00:00 to 05:00 local are the hours -5 to 0
		assertEquals(new BigDecimal("-15"), days.points().get(6).value(), "today only until now");
	}

	@Test
	void pastAndForecastAreOneSeriesWithTwoTotals() {
		Instant hour = Instant.parse("2026-12-15T04:00:00Z");
		Map<Instant, BigDecimal> hourly = new TreeMap<>();
		for (int i = -60; i < 60; i++) {
			hourly.put(hour.plus(Duration.ofHours(i)), i < 0 ? BigDecimal.ONE : BigDecimal.TWO);
		}
		TrendService s = service(null, new Forecast(NOW, Map.of(), Map.of(HourlyValue.TEMPERATURE, hourly,
				HourlyValue.PRECIPITATION, hourly)), NOW);
		TrendTile rain = new TrendTile("r", "R", Source.OPEN_METEO, null, Chart.BAR, "48h+next48h", "1h",
				Aggregate.SUM, "mm", 1, 1);
		TrendService.Series both = s.series(rain);
		assertEquals(hour.minus(Duration.ofHours(47)), both.from());
		assertEquals(hour.plus(Duration.ofHours(48)), both.to());
		assertEquals(95, both.points().size(), "the current hour is there once");
		assertEquals(new BigDecimal("49"), both.big(), "47 hours and the current one");
		assertEquals(new BigDecimal("96"), both.ahead());

		TrendService.Series line = s.series(new TrendTile("t", "T", Source.OPEN_METEO, null, Chart.LINE,
				"48h+next48h", "3h", Aggregate.MEAN, "°C", 1, 1, "", HourlyValue.TEMPERATURE));
		assertNull(line.ahead());
		// The interval 03:00 to 06:00 local has the hours -2 to 0
		assertEquals(0, new BigDecimal("1.333333").compareTo(line.big()), "the current interval");
	}

	@Test
	void kindOfForecastIsSavedAndLoaded() throws Exception {
		TrendService s = service(null, null, NOW);
		s.save(forecast(HourlyValue.GUSTS, "1h", Aggregate.MAX));
		assertEquals(HourlyValue.GUSTS, service(null, null, NOW).get("t").orElseThrow().forecast());
		Path file = dir.resolve("trends.json");
		String json = Files.readString(file);
		Files.writeString(file, json.replace("wind_gusts_10m", "unknown"));
		assertThrows(IllegalStateException.class, () -> service(null, null, NOW));
	}

	@Test
	void dataPointsAreSortedByNameWithoutComputedOnesAndKept() {
		FakeHistorian h = new FakeHistorian();
		TrendService s = service(h, null, NOW);
		TrendService.DataPoints points = s.dataPoints();
		assertNull(points.error());
		assertEquals(List.of(30L, 5L, 7L), points.list().stream().map(HistorianClient.DataPoint::id).toList());
		h.failure = new IllegalStateException("down");
		assertEquals(3, s.dataPoints().list().size());
		assertEquals(1, h.dataPointCalls);
	}

	@Test
	void dataPointsReportAnError() {
		FakeHistorian h = new FakeHistorian();
		h.failure = new IllegalStateException("down");
		TrendService.DataPoints points = service(h, null, NOW).dataPoints();
		assertTrue(points.list().isEmpty());
		assertTrue(points.error().contains("down"));
		assertTrue(service(null, null, NOW).dataPoints().error() != null);
	}

}
