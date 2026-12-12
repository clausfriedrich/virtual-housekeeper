package de.clausfriedrich.virtualhousekeeper.astro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Reference times from the Python library astral 3 (an independent implementation of the same NOAA
 * formulas), rounded to the second. Tolerance one minute.
 */
class SunCalculatorTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final SunCalculator BERLIN_CALCULATOR = new SunCalculator(new Location(52.52, 13.405));

	@Test
	void berlinInWinter() {
		SunTimes times = BERLIN_CALCULATOR.calculate(LocalDate.of(2026, 12, 10), BERLIN);

		assertNear("2026-12-10T07:24:13+01:00", times.civilDawn());
		assertNear("2026-12-10T08:06:13+01:00", times.sunrise());
		assertNear("2026-12-10T11:58:56+01:00", Optional.of(times.solarNoon()));
		assertNear("2026-12-10T15:51:52+01:00", times.sunset());
		assertNear("2026-12-10T16:33:52+01:00", times.civilDusk());
	}

	@Test
	void berlinInSummer() {
		SunTimes times = BERLIN_CALCULATOR.calculate(LocalDate.of(2026, 6, 21), BERLIN);

		assertNear("2026-06-21T03:52:14+02:00", times.civilDawn());
		assertNear("2026-06-21T04:43:28+02:00", times.sunrise());
		assertNear("2026-06-21T21:32:54+02:00", times.sunset());
		assertNear("2026-06-21T22:24:08+02:00", times.civilDusk());
	}

	@Test
	void berlinOnTheDayDaylightSavingTimeStarts() {
		SunTimes times = BERLIN_CALCULATOR.calculate(LocalDate.of(2026, 3, 29), BERLIN);

		assertNear("2026-03-29T06:48:19+02:00", times.sunrise());
		assertNear("2026-03-29T19:35:00+02:00", times.sunset());
	}

	@Test
	void sydneyWhereSunriseFallsOnThePreviousUtcDay() {
		SunTimes times = new SunCalculator(new Location(-33.87, 151.21))
			.calculate(LocalDate.of(2026, 12, 10), ZoneId.of("Australia/Sydney"));

		assertNear("2026-12-10T05:37:32+11:00", times.sunrise());
		assertNear("2026-12-10T19:58:10+11:00", times.sunset());
	}

	@Test
	void honoluluWhereSunsetFallsOnTheNextUtcDay() {
		SunTimes times = new SunCalculator(new Location(21.31, -157.86))
			.calculate(LocalDate.of(2026, 6, 21), ZoneId.of("Pacific/Honolulu"));

		assertNear("2026-06-21T05:50:36-10:00", times.sunrise());
		assertNear("2026-06-21T19:16:07-10:00", times.sunset());
	}

	@Test
	void polarNightHasNoSunriseOrSunset() {
		SunTimes times = new SunCalculator(new Location(69.65, 18.96))
			.calculate(LocalDate.of(2026, 12, 10), ZoneId.of("Europe/Oslo"));

		assertTrue(times.sunrise().isEmpty());
		assertTrue(times.sunset().isEmpty());
	}

	@Test
	void midnightSunHasNoSunsetOrTwilight() {
		SunTimes times = new SunCalculator(new Location(69.65, 18.96))
			.calculate(LocalDate.of(2026, 6, 21), ZoneId.of("Europe/Oslo"));

		assertTrue(times.sunrise().isEmpty());
		assertTrue(times.sunset().isEmpty());
		assertTrue(times.civilDawn().isEmpty());
		assertTrue(times.civilDusk().isEmpty());
	}

	private static void assertNear(String expected, Optional<ZonedDateTime> actual) {
		assertTrue(actual.isPresent(), "expected " + expected + ", got none");
		Duration difference = Duration.between(ZonedDateTime.parse(expected), actual.get()).abs();
		assertTrue(difference.compareTo(Duration.ofMinutes(1)) <= 0,
				"expected " + expected + ", got " + actual.get() + " (" + difference.toSeconds() + " s off)");
		assertEquals(ZonedDateTime.parse(expected).getOffset(), actual.get().getOffset());
	}

}
