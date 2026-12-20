package de.clausfriedrich.virtualhousekeeper.astro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Reference times from PyEphem 4.2 (VSOP87/ELP based), rounded to the second. Tolerance three minutes
 * for rise and set, one percent for the illumination.
 */
class MoonCalculatorTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final MoonCalculator BERLIN_CALCULATOR = new MoonCalculator(new Location(52.52, 13.405));

	private static final Duration TOLERANCE = Duration.ofMinutes(3);

	@Test
	void berlinInWinter() {
		MoonTimes times = calculate(LocalDate.of(2026, 12, 20));

		assertNear("2026-12-20T12:42:17+01:00", times.moonrise());
		assertNear("2026-12-20T03:45:23+01:00", times.moonset());
	}

	@Test
	void berlinOnFurtherDays() {
		assertNear("2026-12-10T09:51:56+01:00", calculate(LocalDate.of(2026, 12, 10)).moonrise());
		assertNear("2026-12-10T16:29:39+01:00", calculate(LocalDate.of(2026, 12, 10)).moonset());
		assertNear("2026-12-24T16:02:47+01:00", calculate(LocalDate.of(2026, 12, 24)).moonrise());
		assertNear("2026-12-24T09:08:33+01:00", calculate(LocalDate.of(2026, 12, 24)).moonset());
		assertNear("2026-12-31T00:49:44+01:00", calculate(LocalDate.of(2026, 12, 31)).moonrise());
		assertNear("2026-12-31T11:26:25+01:00", calculate(LocalDate.of(2026, 12, 31)).moonset());
		assertNear("2027-01-15T10:30:10+01:00", calculate(LocalDate.of(2027, 1, 15)).moonrise());
		assertNear("2027-01-15T00:02:13+01:00", calculate(LocalDate.of(2027, 1, 15)).moonset());
	}

	@Test
	void berlinInSummerAndOnTheDayDaylightSavingTimeStarts() {
		assertNear("2026-06-21T12:43:04+02:00", calculate(LocalDate.of(2026, 6, 21)).moonrise());
		assertNear("2026-06-21T00:40:54+02:00", calculate(LocalDate.of(2026, 6, 21)).moonset());
		assertNear("2026-03-29T15:21:40+02:00", calculate(LocalDate.of(2026, 3, 29)).moonrise());
		assertNear("2026-03-29T05:43:25+02:00", calculate(LocalDate.of(2026, 3, 29)).moonset());
	}

	@Test
	void daysWithoutMoonriseOrMoonset() {
		MoonTimes noRise = calculate(LocalDate.of(2026, 12, 30));
		assertTrue(noRise.moonrise().isEmpty());
		assertNear("2026-12-30T11:14:42+01:00", noRise.moonset());

		MoonTimes noSet = calculate(LocalDate.of(2026, 12, 17));
		assertNear("2026-12-17T12:00:14+01:00", noSet.moonrise());
		assertTrue(noSet.moonset().isEmpty());
	}

	@Test
	void sydney() {
		MoonTimes times = new MoonCalculator(new Location(-33.87, 151.21))
			.calculate(LocalDate.of(2026, 12, 10), ZoneId.of("Australia/Sydney"), Instant.now());

		assertNear("2026-12-10T06:00:59+11:00", times.moonrise());
		assertNear("2026-12-10T21:14:47+11:00", times.moonset());
	}

	@Test
	void phases() {
		assertPhase("2026-12-20T09:00:00Z", 81.4, "Waxing gibbous", "🌔");
		assertPhase("2026-12-24T00:00:00Z", 99.9, "Full moon", "🌕");
		assertPhase("2027-01-03T12:00:00Z", 16.4, "Waning crescent", "🌘");
		assertPhase("2026-12-09T12:00:00Z", 0.3, "New moon", "🌑");
		// First quarter on 2026-12-17 05:43 UTC, last quarter on 2027-01-01
		assertPhase("2026-12-17T05:43:00Z", 50, "First quarter", "🌓");
	}

	@Test
	void ageMatchesTheReference() {
		assertEquals(128.8, MoonCalculator.phase(Instant.parse("2026-12-20T09:00:00Z")).age(), 0.5);
		assertEquals(312.6, MoonCalculator.phase(Instant.parse("2027-01-03T12:00:00Z")).age(), 0.5);
	}

	private static MoonTimes calculate(LocalDate date) {
		return BERLIN_CALCULATOR.calculate(date, BERLIN, Instant.now());
	}

	private static void assertPhase(String instant, double percent, String name, String symbol) {
		MoonPhase phase = MoonCalculator.phase(Instant.parse(instant));
		assertEquals(percent, phase.illumination() * 100, 1, instant);
		assertEquals(name, phase.name(), instant);
		assertEquals(symbol, phase.symbol(), instant);
	}

	private static void assertNear(String expected, Optional<ZonedDateTime> actual) {
		assertTrue(actual.isPresent(), "missing " + expected);
		Duration difference = Duration.between(ZonedDateTime.parse(expected), actual.get()).abs();
		assertTrue(difference.compareTo(TOLERANCE) <= 0,
				"expected " + expected + " but was " + actual.get() + " (" + difference.toSeconds() + " s)");
	}

}
