package de.clausfriedrich.virtualhousekeeper.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class WeatherServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final class TestClock extends Clock {

		Instant now = Instant.parse("2026-12-14T10:00:00Z");

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

	@TempDir
	Path dataDir;

	private final TestClock clock = new TestClock();

	private VariableRegistry registry;

	/** What Open-Meteo answers; {@code null} = not reachable. */
	private String answer = OpenMeteoClientTest.ANSWER;

	private int calls;

	@BeforeEach
	void setUp() {
		List<VariableDefinition> definitions = new ArrayList<>(Variables.builtIn());
		definitions.add(new VariableDefinition("garten.regen", "Garden", VariableType.BOOLEAN, null, true,
				Visibility.PUBLIC, "false", null));
		definitions.add(new VariableDefinition("garten.gestern", "Garden", VariableType.NUMBER, "mm", true,
				Visibility.PUBLIC, null, null));
		definitions.add(new VariableDefinition("garten.station", "Garden", VariableType.NUMBER, "mm", true,
				Visibility.PUBLIC, null, null));
		registry = VariableRegistry.open(dataDir, definitions, clock);
	}

	private WeatherService service() {
		OpenMeteoClient client = new OpenMeteoClient(new Location(52.5, 13.4), BERLIN, uri -> {
			calls++;
			if (answer == null) {
				throw new IllegalStateException("Open-Meteo not reachable: refused");
			}
			return answer;
		});
		return new WeatherService(client, registry, dataDir, clock, BERLIN);
	}

	private String rain() {
		return registry.get("garten.regen").orElseThrow().value().value();
	}

	@Test
	void givesTheHighestTemperatureOfADayAndFetchesItIfNeeded() {
		WeatherService weather = service();
		java.time.LocalDate today = java.time.LocalDate.of(2026, 12, 14);
		assertEquals(Optional.of(new BigDecimal("6.0")), weather.maxTemperature(today), "before the first tick");
		weather.maxTemperature(today.plusDays(1));
		assertEquals(1, calls, "a recent forecast is not fetched again");
		assertEquals(Optional.empty(), weather.maxTemperature(today.plusDays(30)));

		answer = null;
		clock.now = clock.now.plus(WeatherService.MAX_AGE).plusSeconds(1);
		assertEquals(Optional.empty(), weather.maxTemperature(today), "too old and not reachable");
	}

	@Test
	void givesValuesOfWeatherConditions() {
		clock.now = Instant.parse("2026-12-14T00:30:00Z"); // 01:30 in Berlin
		// Gusts at 02:00 are the highest from 01:00 to 02:00
		answer = answer.replace("41.3,null", "41.3,52.0");
		WeatherService weather = service();
		weather.tick();
		assertEquals(Optional.of(new BigDecimal("6.0")), weather.value(Condition.Weather.TEMP_MAX));
		assertEquals(Optional.of(new BigDecimal("0.5")), weather.value(Condition.Weather.TEMP_MIN));
		assertEquals(Optional.of(new BigDecimal("22.5")), weather.value(Condition.Weather.WIND));
		assertEquals(Optional.of(new BigDecimal("52.0")), weather.value(Condition.Weather.GUSTS));
		assertEquals(4, weather.conditionValues().size());
		clock.now = Instant.parse("2026-12-14T01:30:00Z"); // hour without wind values
		assertEquals(Optional.empty(), weather.value(Condition.Weather.WIND));
	}

	@Test
	void weatherConditionValuesAreUnknownWithoutOrWithOldForecast() {
		answer = null;
		WeatherService weather = service();
		weather.tick();
		assertEquals(Optional.empty(), weather.value(Condition.Weather.TEMP_MAX));
		answer = OpenMeteoClientTest.ANSWER;
		weather.fetch();
		assertTrue(weather.value(Condition.Weather.TEMP_MAX).isPresent());
		answer = null;
		clock.now = clock.now.plus(WeatherService.MAX_AGE).plusSeconds(60);
		weather.fetch();
		assertEquals(Optional.empty(), weather.value(Condition.Weather.TEMP_MAX));
	}

	@Test
	void forecastAboveThresholdSetsRainVariable() {
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("4"), null));
		weather.tick();
		// 1.2 mm yesterday + 3.4 mm today = 4.6 mm >= 4 mm
		assertEquals(new BigDecimal("4.6"), weather.status().rain().totalMm());
		assertEquals("true", rain());
		assertEquals(ChangeSource.WEATHER, registry.get("garten.regen").orElseThrow().value().source());
	}

	@Test
	void forecastBelowThresholdLeavesItOff() {
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("5"), null));
		weather.tick();
		assertEquals("false", rain());
	}

	@Test
	void stationAboveThresholdSwitchesOnAlthoughForecastIsDry() {
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("5"), "garten.station"));
		weather.tick();
		assertEquals("false", rain());
		registry.set("garten.station", "5.5", ChangeSource.CCU);
		weather.tick();
		assertEquals("true", rain());
		assertEquals(new BigDecimal("5.5"), weather.status().rain().todayMm());
		assertTrue(weather.status().rain().todayMeasured());
	}

	/**
	 * Open-Meteo: 15 mm yesterday, 6 mm today, of which 1 mm falls in each hour from 11:00 to 17:00
	 * in Berlin (UTC+1).
	 */
	private static String wetDays() {
		List<String> times = new ArrayList<>();
		List<String> rain = new ArrayList<>();
		for (int hour = 0; hour < 48; hour++) {
			times.add("\"2026-12-%02dT%02d:00\"".formatted(14 + hour / 24, hour % 24));
			rain.add(hour >= 12 && hour <= 17 ? "1.0" : "0.0"); // sum of the hour before
		}
		return """
				{"utc_offset_seconds":3600,
				 "daily":{"time":["2026-12-13","2026-12-14","2026-12-15"],"precipitation_sum":[15.0,6.0,0.0]},
				 "hourly":{"time":%s,"precipitation":%s}}""".formatted(times, rain);
	}

	private WeatherService withStation(String yesterday, String today) {
		answer = wetDays();
		if (yesterday != null) {
			registry.set("garten.gestern", yesterday, ChangeSource.CCU);
		}
		if (today != null) {
			registry.set("garten.station", today, ChangeSource.CCU);
		}
		WeatherService weather = service();
		weather.saveSettings(
				new WeatherSettings("garten.regen", new BigDecimal("12"), "garten.station", "garten.gestern"));
		return weather;
	}

	private static void assertMm(String expected, BigDecimal actual) {
		assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> expected + " expected, but " + actual);
	}

	@Test
	void measuredRainCountsBeforeForecastRain() {
		WeatherService weather = withStation("0.6", "0.3");
		clock.now = Instant.parse("2026-12-14T12:30:00Z"); // 13:30, 3.5 of the 6 rainy hours are left
		weather.tick();
		RainBalance rain = weather.status().rain();
		assertMm("3.5", rain.restOfTodayMm());
		assertMm("4.4", rain.totalMm());
		assertEquals("false", rain(), "Open-Meteo alone would say 21 mm");
	}

	@Test
	void forecastRainThatDoesNotFallDropsOutDuringTheDay() {
		WeatherService weather = withStation("8", "0");
		clock.now = Instant.parse("2026-12-14T09:00:00Z");
		weather.tick();
		assertMm("14", weather.status().rain().totalMm());
		assertEquals("true", rain());
		clock.now = Instant.parse("2026-12-14T16:00:00Z"); // 17:00, all rainy hours are over
		weather.tick();
		assertMm("8", weather.status().rain().totalMm());
		assertEquals("false", rain());
	}

	@Test
	void missingStationValuesAreReplacedByOpenMeteo() {
		clock.now = Instant.parse("2026-12-14T12:30:00Z");
		WeatherService weather = withStation(null, null);
		weather.tick();
		assertMm("21", weather.status().rain().totalMm());
		assertEquals("true", rain(), "no station value: as without a station");
		registry.set("garten.station", "0.3", ChangeSource.CCU);
		assertMm("18.8", weather.status().rain().totalMm());
	}

	@Test
	void withoutOpenMeteoOnlyMeasuredRainCounts() {
		WeatherService weather = withStation("7", "5");
		answer = null;
		weather.tick();
		assertMm("12", weather.status().rain().totalMm());
		assertNull(weather.status().rain().restOfTodayMm());
		assertEquals("true", rain());
	}

	@Test
	void stationValuesNoLongerReadFromTheCcuAreReplacedByOpenMeteo() {
		WeatherService weather = withStation("0.6", "0.3");
		VariableSettings sendToCcu = new VariableSettings(false, true, null, null, null, null);
		registry.updateSettings(Map.of("garten.station", sendToCcu, "garten.gestern", sendToCcu));
		Instant contact = clock.now;
		CcuSync.State[] state = { CcuSync.State.NOT_SYNCHRONIZED };
		weather.useCcu(new CcuStatus() {

			@Override
			public boolean enabled() {
				return true;
			}

			@Override
			public boolean reachable() {
				return false;
			}

			@Override
			public Instant lastContact() {
				return contact;
			}

			@Override
			public Optional<CcuSync.Status> status(String key) {
				return Optional.of(new CcuSync.Status(state[0], null, contact));
			}

			@Override
			public List<CcuSync.Warning> warnings() {
				return List.of();
			}

		});
		clock.now = contact.plus(WeatherService.STATION_MAX_AGE);
		weather.tick();
		assertTrue(weather.status().rain().todayMeasured(), "a short interruption does not matter");
		state[0] = CcuSync.State.ERROR;
		assertFalse(weather.status().rain().todayMeasured(), "the system variable is missing");
		state[0] = CcuSync.State.NOT_SYNCHRONIZED;
		clock.now = clock.now.plusSeconds(60);
		weather.tick();
		assertMm("21", weather.status().rain().totalMm());
		assertEquals("true", rain());
	}

	@Test
	void unreachableOpenMeteoMeansNotEnoughSoTriggersRunAsPlanned() {
		answer = null;
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("1"), null));
		weather.tick();
		assertEquals("false", rain());
		assertTrue(weather.status().error().contains("not reachable"));
		assertNull(weather.status().rain().totalMm());
	}

	@Test
	void oldForecastIsNotUsed() {
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("4"), null));
		weather.tick();
		assertEquals("true", rain());
		answer = null;
		clock.now = clock.now.plus(WeatherService.MAX_AGE).plus(Duration.ofMinutes(1));
		weather.tick();
		assertEquals("false", rain(), "a forecast older than six hours no longer counts");
	}

	@Test
	void fetchesOnlyOncePerHour() {
		WeatherService weather = service();
		weather.tick();
		clock.now = clock.now.plus(Duration.ofMinutes(30));
		weather.tick();
		assertEquals(1, calls);
		clock.now = clock.now.plus(Duration.ofMinutes(31));
		weather.tick();
		assertEquals(2, calls);
	}

	@Test
	void settingsAreCheckedAndKept() {
		WeatherService weather = service();
		assertThrows(IllegalArgumentException.class,
				() -> weather.saveSettings(new WeatherSettings("garten.station", new BigDecimal("4"), null)),
				"the rain variable must be on/off");
		assertThrows(IllegalArgumentException.class,
				() -> weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("4"), "garten.regen")),
				"the station must be a number");
		assertThrows(IllegalArgumentException.class,
				() -> weather.saveSettings(new WeatherSettings("garten.regen", BigDecimal.ZERO, null)));
		assertThrows(IllegalArgumentException.class,
				() -> weather.saveSettings(new WeatherSettings("unknown", new BigDecimal("4"), null)));
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("4.5"), "garten.station",
				"garten.gestern"));
		WeatherSettings loaded = service().settings();
		assertEquals("garten.regen", loaded.rainVariable());
		assertEquals(0, new BigDecimal("4.5").compareTo(loaded.thresholdMm()));
		assertEquals("garten.station", loaded.stationVariable());
		assertEquals("garten.gestern", loaded.stationYesterdayVariable());
		assertThrows(IllegalArgumentException.class, () -> weather.saveSettings(
				new WeatherSettings("garten.regen", new BigDecimal("4"), "garten.station", "garten.station")),
				"today and yesterday need two variables");
	}

	@Test
	void withoutSettingsNothingIsSwitched() {
		WeatherService weather = service();
		weather.tick();
		assertEquals("false", rain());
		assertNull(weather.status().enough());
	}

}
