package de.clausfriedrich.virtualhousekeeper.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.astro.Location;

class OpenMeteoClientTest {

	private static final Instant NOW = Instant.parse("2026-12-14T10:00:00Z");

	static final String ANSWER = """
			{"latitude":52.52,"longitude":13.41,"timezone":"Europe/Berlin",
			 "daily_units":{"time":"iso8601","precipitation_sum":"mm"},
			 "daily":{"time":["2026-12-13","2026-12-14","2026-12-15"],
			  "precipitation_sum":[1.2,3.4,null],
			  "temperature_2m_max":[5.1,6.0,4.2],
			  "temperature_2m_min":[-1.0,0.5,-2.3],
			  "weather_code":[61,63,3],
			  "wind_speed_10m_max":[18.0,30.2,12.5],
			  "wind_gusts_10m_max":[35.0,55.4,25.1]},
			 "utc_offset_seconds":3600,
			 "hourly":{"time":["2026-12-14T00:00","2026-12-14T01:00","2026-12-14T02:00"],
			  "precipitation":[0.0,0.4,null],
			  "wind_speed_10m":[10.1,22.5,null],
			  "wind_gusts_10m":[20.0,41.3,null],
			  "temperature_2m":[1.5,1.2,null],
			  "precipitation_probability":[5,60,null],
			  "shortwave_radiation":[0.0,12.0,null],
			  "et0_fao_evapotranspiration":[0.00,0.02,null]}}
			""";

	@Test
	void parsesDailyValues() {
		Forecast f = OpenMeteoClient.parse(ANSWER, NOW);
		assertEquals(NOW, f.fetchedAt());
		assertEquals(3, f.days().size());
		Forecast.Day today = f.day(LocalDate.of(2026, 12, 14));
		assertEquals(new BigDecimal("3.4"), today.rainMm());
		assertEquals(new BigDecimal("6.0"), today.maxC());
		assertEquals(new BigDecimal("0.5"), today.minC());
		assertEquals(63, today.weatherCode());
		assertEquals(new BigDecimal("30.2"), today.windMaxKmh());
		assertEquals(new BigDecimal("55.4"), today.gustsMaxKmh());
		assertNull(f.day(LocalDate.of(2026, 12, 15)).rainMm(), "null stays unknown");
	}

	@Test
	void daysBeforeYesterdayAreLeftOutButTheirHoursAreKept() {
		Forecast f = OpenMeteoClient.parse(ANSWER, NOW.plus(java.time.Duration.ofDays(1)));
		assertEquals(java.util.Set.of(LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 15)), f.days().keySet());
		assertEquals(2, f.hourly(HourlyValue.TEMPERATURE).size());
	}

	@Test
	void parsesHourlyPrecipitationByTheStartOfTheHour() {
		Forecast f = OpenMeteoClient.parse(ANSWER, NOW);
		// "01:00" local (00:00 UTC) is the sum of 00:00 to 01:00 local, i.e. the hour from 23:00 UTC
		assertEquals(new BigDecimal("0.4"), f.hourly(HourlyValue.PRECIPITATION).get(Instant.parse("2026-12-13T23:00:00Z")));
		assertEquals(new BigDecimal("0.0"), f.hourly(HourlyValue.PRECIPITATION).get(Instant.parse("2026-12-13T22:00:00Z")));
		assertEquals(2, f.hourly(HourlyValue.PRECIPITATION).size(), "null is left out");
	}

	@Test
	void parsesHourlyTemperatureAndWindAtTheFullHour() {
		Forecast f = OpenMeteoClient.parse(ANSWER, NOW);
		// "01:00" local is 00:00 UTC; the value at that time, not moved
		Instant hour = Instant.parse("2026-12-14T00:00:00Z");
		assertEquals(new BigDecimal("22.5"), f.hourly(HourlyValue.WIND).get(hour));
		assertEquals(new BigDecimal("1.2"), f.hourly(HourlyValue.TEMPERATURE).get(hour));
		assertEquals(2, f.hourly(HourlyValue.WIND).size(), "null is left out");
	}

	@Test
	void parsesValuesOfThePrecedingHourByItsStart() {
		Forecast f = OpenMeteoClient.parse(ANSWER, NOW);
		Instant hour = Instant.parse("2026-12-13T23:00:00Z");
		assertEquals(new BigDecimal("41.3"), f.hourly(HourlyValue.GUSTS).get(hour));
		assertEquals(new BigDecimal("60"), f.hourly(HourlyValue.PRECIPITATION_PROBABILITY).get(hour));
		assertEquals(new BigDecimal("12.0"), f.hourly(HourlyValue.RADIATION).get(hour));
		assertEquals(new BigDecimal("0.02"), f.hourly(HourlyValue.EVAPOTRANSPIRATION).get(hour));
	}

	@Test
	void hourlyValuesMissingInTheAnswerAreEmpty() {
		Forecast f = OpenMeteoClient.parse(ANSWER.replace("shortwave_radiation", "other"), NOW);
		assertTrue(f.hourly(HourlyValue.RADIATION).isEmpty());
	}

	@Test
	void errorAnswerThrows() {
		IllegalStateException e = assertThrows(IllegalStateException.class,
				() -> OpenMeteoClient.parse("{\"error\":true,\"reason\":\"Latitude must be in range\"}", NOW));
		assertTrue(e.getMessage().contains("Latitude must be in range"));
	}

	@Test
	void answerWithoutDaysThrows() {
		assertThrows(IllegalStateException.class, () -> OpenMeteoClient.parse("{\"daily\":{}}", NOW));
	}

	@Test
	void uriAsksForTheLastWeekTodayAndTheNextTwoDays() {
		String uri = new OpenMeteoClient(new Location(52.52, 13.405), ZoneId.of("Europe/Berlin"), u -> ANSWER).uri()
			.toString();
		assertTrue(uri.startsWith("https://api.open-meteo.com/v1/forecast?latitude=52.5200&longitude=13.4050"), uri);
		assertTrue(uri.contains("past_days=7&forecast_days=3"), uri);
		assertTrue(uri.contains("&hourly=precipitation,precipitation_probability,temperature_2m,wind_speed_10m,"
				+ "wind_gusts_10m,shortwave_radiation,et0_fao_evapotranspiration&wind_speed_unit=kmh"), uri);
		assertTrue(uri.contains("timezone=Europe%2FBerlin"), uri);
		assertTrue(uri.contains("precipitation_sum"), uri);
	}

	@Test
	void describesWeatherCodes() {
		assertTrue(Forecast.describe(63).toLowerCase().contains("rain"), Forecast.describe(63));
		assertEquals("", Forecast.describe(null));
	}

}
