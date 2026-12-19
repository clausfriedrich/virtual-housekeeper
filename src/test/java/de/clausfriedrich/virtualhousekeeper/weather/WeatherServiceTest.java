package de.clausfriedrich.virtualhousekeeper.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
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
	void givesValuesOfWeatherConditions() {
		clock.now = Instant.parse("2026-12-14T00:30:00Z"); // 01:30 in Berlin
		WeatherService weather = service();
		weather.tick();
		assertEquals(Optional.of(new BigDecimal("6.0")), weather.value(Condition.Weather.TEMP_MAX));
		assertEquals(Optional.of(new BigDecimal("0.5")), weather.value(Condition.Weather.TEMP_MIN));
		assertEquals(Optional.of(new BigDecimal("22.5")), weather.value(Condition.Weather.WIND));
		assertEquals(Optional.of(new BigDecimal("41.3")), weather.value(Condition.Weather.GUSTS));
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
		assertEquals(new BigDecimal("4.6"), weather.forecastRain());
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
		assertEquals(new BigDecimal("5.5"), weather.status().stationRainMm());
	}

	@Test
	void unreachableOpenMeteoMeansNotEnoughSoTriggersRunAsPlanned() {
		answer = null;
		WeatherService weather = service();
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("1"), null));
		weather.tick();
		assertEquals("false", rain());
		assertTrue(weather.status().error().contains("not reachable"));
		assertNull(weather.status().forecastRainMm());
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
		weather.saveSettings(new WeatherSettings("garten.regen", new BigDecimal("4.5"), "garten.station"));
		WeatherSettings loaded = service().settings();
		assertEquals("garten.regen", loaded.rainVariable());
		assertEquals(0, new BigDecimal("4.5").compareTo(loaded.thresholdMm()));
		assertEquals("garten.station", loaded.stationVariable());
	}

	@Test
	void withoutSettingsNothingIsSwitched() {
		WeatherService weather = service();
		weather.tick();
		assertEquals("false", rain());
		assertNull(weather.status().enough());
	}

}
