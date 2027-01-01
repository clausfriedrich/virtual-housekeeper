package de.clausfriedrich.virtualhousekeeper.trends;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Aggregate;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Chart;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Source;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;

class TrendTileTest {

	static TrendTile line() {
		return new TrendTile("kueche", "Küche", Source.HISTORIAN, 277L, Chart.LINE, "48h", "1h", Aggregate.MEAN, "°C",
				1, 1);
	}

	static TrendTile forecast() {
		return new TrendTile("regen", "Regen", Source.OPEN_METEO, null, Chart.BAR, "next48h", "1h", Aggregate.SUM,
				"mm", 1, 2);
	}

	@Test
	void examplesAreValid() {
		assertDoesNotThrow(() -> line().validate());
		assertDoesNotThrow(() -> forecast().validate());
		assertDoesNotThrow(() -> new TrendTile("regen-station", "Regen", Source.HISTORIAN, 5L, Chart.BAR, "7d", "1d",
				Aggregate.DELTA, "mm", 1, 3).validate());
	}

	@Test
	void periodsAndTexts() {
		assertEquals(Duration.ofHours(48), line().rangeDuration());
		assertEquals(Duration.ofHours(1), line().intervalDuration());
		assertEquals("last 48 h", line().rangeText());
		assertEquals("next 48 h", forecast().rangeText());
		assertTrue(forecast().ahead());
	}

	private static TrendTile forecast(HourlyValue value, Aggregate aggregate) {
		return new TrendTile("x", "X", Source.OPEN_METEO, null, Chart.LINE, "next48h", "1h", aggregate, value.unit(),
				1, 1, "", value);
	}

	@Test
	void everyForecastAllowsTheFittingValues() {
		for (HourlyValue v : HourlyValue.values()) {
			assertDoesNotThrow(() -> forecast(v, v.summed() ? Aggregate.SUM : Aggregate.MEAN).validate(), v.id());
			assertThrows(IllegalArgumentException.class,
					() -> forecast(v, v.summed() ? Aggregate.MEAN : Aggregate.SUM).validate(), v.id());
			assertThrows(IllegalArgumentException.class, () -> forecast(v, Aggregate.DELTA).validate(), v.id());
		}
		assertEquals(HourlyValue.PRECIPITATION, forecast().forecast(), "the default");
		assertNull(line().forecast());
		assertEquals(HourlyValue.WIND, forecast(HourlyValue.WIND, Aggregate.MEAN).withId("y").forecast());
	}

	private static TrendTile forecast(String range, String interval) {
		return new TrendTile("x", "X", Source.OPEN_METEO, null, Chart.BAR, range, interval, Aggregate.SUM, "mm", 1, 1);
	}

	@Test
	void periodHasAPastAndAForecastPart() {
		TrendTile both = forecast(TrendTile.range(" 7d ", "48H"), "1h");
		assertEquals("7d+next48h", both.range());
		assertEquals("7d", both.pastText());
		assertEquals("48h", both.aheadText());
		assertEquals("last 7 d / next 48 h", both.rangeText());
		assertEquals(Duration.ofHours(216), both.rangeDuration());
		assertDoesNotThrow(both::validate);
		assertTrue(both.past() && both.ahead());
		assertEquals("next48h", TrendTile.range("", "48h"));
		assertEquals("next48h", TrendTile.range(null, "next48h"));
		assertEquals("48h", TrendTile.range("48h", ""));
		assertTrue(line().past() && !line().ahead() && !forecast().past());

		for (String wrong : new String[] { "", "48h+nextx", "two+next48h", "8d+next48h", "48h+next72h" }) {
			assertThrows(IllegalArgumentException.class, () -> forecast(wrong, "1h").validate(), wrong);
		}
		assertThrows(IllegalArgumentException.class, () -> forecast("48h+next47h", "2h").validate(), "no multiple");
		assertThrows(IllegalArgumentException.class, () -> forecast("1d+next1d", "1d").validate(), "one value");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"48h+next48h", "1h", Aggregate.MEAN, "", 1, 1).validate(), "historian ahead");
	}

	@Test
	void invalidTilesAreRejected() {
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, null, Chart.LINE,
				"48h", "1h", Aggregate.MEAN, "", 1, 1).validate(), "no data point");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"next48h", "1h", Aggregate.MEAN, "", 1, 1).validate(), "historian ahead");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.OPEN_METEO, null, Chart.BAR,
				"8d", "1h", Aggregate.SUM, "", 1, 1).validate(), "forecast too far back");
		assertDoesNotThrow(() -> new TrendTile("x", "X", Source.OPEN_METEO, null, Chart.BAR, "7d", "1h", Aggregate.SUM,
				"", 1, 1).validate());
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.OPEN_METEO, null, Chart.BAR,
				"next72h", "1h", Aggregate.SUM, "", 1, 1).validate(), "too far ahead");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"30d", "1m", Aggregate.MEAN, "", 1, 1).validate(), "too many values");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"48h", "5h", Aggregate.MEAN, "", 1, 1).validate(), "not a multiple");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.BAND,
				"48h", "1h", Aggregate.DELTA, "", 1, 1).validate(), "band needs mean");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "", Source.HISTORIAN, 1L, Chart.LINE,
				"48h", "1h", Aggregate.MEAN, "", 1, 1).validate(), "no title");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("X Y", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"48h", "1h", Aggregate.MEAN, "", 1, 1).validate(), "bad id");
		assertThrows(IllegalArgumentException.class, () -> new TrendTile("x", "X", Source.HISTORIAN, 1L, Chart.LINE,
				"two days", "1h", Aggregate.MEAN, "", 1, 1).validate(), "bad period");
	}

}
