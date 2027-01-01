package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.astro.Location;

class DayPlannerTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Saturday */
	private static final LocalDate DAY = LocalDate.of(2026, 12, 12);

	private static final DayPlanner PLANNER = new DayPlanner(BERLIN,
			SunTimesSource.calculated(Optional.of(new Location(52.52, 13.405)), BERLIN));

	static Trigger trigger(TimePoint start, TimePoint end, Pauses pauses, Set<DayOfWeek> days) {
		return new Trigger("light", "Light", true, false, false, days, "light.living", "true", "false", start, end,
				pauses);
	}

	static TimePoint at(int hour, int minute, int random) {
		return new TimePoint(TimePoint.Kind.TIME, LocalTime.of(hour, minute), 0, random);
	}

	private static Instant local(LocalDate date, int hour, int minute) {
		return ZonedDateTime.of(date, LocalTime.of(hour, minute), BERLIN).toInstant();
	}

	private static DayPlanner.Window window(Trigger trigger, LocalDate date, long seed) {
		return PLANNER.plan(trigger, date, new Random(seed)).orElseThrow().window().orElseThrow();
	}

	@Test
	void fixedTimesWithoutScatter() {
		DayPlanner.Window w = window(trigger(at(18, 0, 0), at(22, 30, 0), null, EnumSet.allOf(DayOfWeek.class)), DAY, 1);

		assertEquals(local(DAY, 18, 0), w.start());
		assertEquals(local(DAY, 22, 30), w.end());
		assertEquals(List.of(DayPlanner.Kind.START, DayPlanner.Kind.END),
				w.actions().stream().map(DayPlanner.Action::kind).toList());
	}

	@Test
	void scatterStaysWithinBoundsAndVaries() {
		Trigger t = trigger(at(18, 0, 15), at(22, 30, 10), null, EnumSet.allOf(DayOfWeek.class));
		Set<Instant> starts = new java.util.HashSet<>();
		for (long seed = 0; seed < 200; seed++) {
			DayPlanner.Window w = window(t, DAY, seed);
			assertFalse(w.start().isBefore(local(DAY, 17, 45)), w.start().toString());
			assertFalse(w.start().isAfter(local(DAY, 18, 15)), w.start().toString());
			assertFalse(w.end().isBefore(local(DAY, 22, 20)), w.end().toString());
			assertFalse(w.end().isAfter(local(DAY, 22, 40)), w.end().toString());
			starts.add(w.start());
		}
		assertTrue(starts.size() > 100, "random starts: " + starts.size());
	}

	@Test
	void durationEndsTheGivenMinutesAfterTheDrawnStart() {
		TimePoint thirtyMinutes = new TimePoint(TimePoint.Kind.DURATION, null, 30, 0);
		Trigger t = trigger(at(2, 0, 10), thirtyMinutes, null, EnumSet.allOf(DayOfWeek.class));
		for (long seed = 0; seed < 50; seed++) {
			DayPlanner.Window w = window(t, DAY, seed);
			assertEquals(Duration.ofMinutes(30), Duration.between(w.start(), w.end()));
		}
	}

	@Test
	void durationCrossesMidnight() {
		Trigger t = trigger(at(23, 30, 0), new TimePoint(TimePoint.Kind.DURATION, null, 90, 0), null,
				EnumSet.allOf(DayOfWeek.class));

		DayPlanner.Window w = window(t, DAY, 1);

		assertEquals(local(DAY, 23, 30), w.start());
		assertEquals(local(DAY.plusDays(1), 1, 0), w.end());
	}

	@Test
	void durationAfterSunsetWithScatter() {
		Trigger t = trigger(new TimePoint(TimePoint.Kind.SUNSET, null, 0, 0),
				new TimePoint(TimePoint.Kind.DURATION, null, 120, 5), null, EnumSet.allOf(DayOfWeek.class));
		for (long seed = 0; seed < 50; seed++) {
			Duration d = Duration.between(window(t, DAY, seed).start(), window(t, DAY, seed).end());
			assertFalse(d.compareTo(Duration.ofMinutes(115)) < 0, d.toString());
			assertFalse(d.compareTo(Duration.ofMinutes(125)) > 0, d.toString());
		}
	}

	@Test
	void onlyTheEndCanBeADuration() {
		TimePoint duration = new TimePoint(TimePoint.Kind.DURATION, null, 30, 0);
		org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> trigger(duration, at(22, 0, 0), null, EnumSet.allOf(DayOfWeek.class)));
		org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> new TimePoint(TimePoint.Kind.DURATION, null, 0, 0));
		org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
				() -> new TimePoint(TimePoint.Kind.DURATION, null, 24 * 60 + 1, 0));
		assertEquals("30 min after start", duration.describe());
		assertEquals("45 min after start ±5 min", new TimePoint(TimePoint.Kind.DURATION, null, 45, 5).describe());
	}

	@Test
	void endBeforeStartEndsOnTheNextDay() {
		DayPlanner.Window w = window(trigger(at(22, 0, 0), at(1, 30, 0), null, EnumSet.allOf(DayOfWeek.class)), DAY, 1);

		assertEquals(local(DAY, 22, 0), w.start());
		assertEquals(local(DAY.plusDays(1), 1, 30), w.end());
	}

	@Test
	void sunsetWithOffset() {
		Trigger t = trigger(new TimePoint(TimePoint.Kind.SUNSET, null, -30, 0), at(22, 0, 0), null,
				EnumSet.allOf(DayOfWeek.class));
		DayPlanner.Window w = window(t, LocalDate.of(2026, 12, 10), 1);

		// Sunset in Berlin on 2026-12-10 at about 15:51:52 (see SunCalculatorTest)
		Instant expected = ZonedDateTime.parse("2026-12-10T15:21:52+01:00").toInstant();
		assertTrue(Duration.between(expected, w.start()).abs().toSeconds() <= 60, w.start().toString());
	}

	@Test
	void astroWithoutLocationIsAProblem() {
		DayPlanner planner = new DayPlanner(BERLIN, date -> Optional.empty());
		Trigger t = trigger(new TimePoint(TimePoint.Kind.SUNSET, null, 0, 0), at(22, 0, 0), null,
				EnumSet.allOf(DayOfWeek.class));

		DayPlanner.Result result = planner.plan(t, DAY, new Random(1)).orElseThrow();

		assertTrue(result.window().isEmpty());
		assertTrue(result.problem().contains("LOCATION_LATITUDE"), result.problem());
	}

	@Test
	void onlyOnSelectedWeekdaysAndWhenActive() {
		Trigger weekdays = trigger(at(18, 0, 0), at(22, 0, 0), null, EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY));
		assertTrue(PLANNER.plan(weekdays, DAY, new Random(1)).isEmpty());
		assertTrue(PLANNER.plan(weekdays, DAY.minusDays(1), new Random(1)).isPresent());

		Trigger inactive = new Trigger("light", "Light", false, false, false, EnumSet.allOf(DayOfWeek.class),
				"light.living", "true", "false", at(18, 0, 0), at(22, 0, 0), null);
		assertTrue(PLANNER.plan(inactive, DAY, new Random(1)).isEmpty());
	}

	@Test
	void pausesAlternateWithinTheWindow() {
		Pauses pauses = new Pauses(20, 60, 5, 15);
		Trigger t = trigger(at(18, 0, 0), at(23, 0, 0), pauses, EnumSet.allOf(DayOfWeek.class));
		for (long seed = 0; seed < 50; seed++) {
			List<DayPlanner.Action> actions = window(t, DAY, seed).actions();
			assertEquals(DayPlanner.Kind.START, actions.getFirst().kind());
			assertEquals(DayPlanner.Kind.END, actions.getLast().kind());
			assertTrue(actions.size() > 4, "expected pauses in a 5 hour window");
			for (int i = 1; i < actions.size(); i++) {
				DayPlanner.Action previous = actions.get(i - 1);
				DayPlanner.Action action = actions.get(i);
				assertTrue(action.time().isAfter(previous.time()));
				Duration length = Duration.between(previous.time(), action.time());
				if (action.kind() == DayPlanner.Kind.PAUSE) {
					assertTrue(previous.kind().on());
					assertTrue(length.compareTo(Duration.ofMinutes(20)) >= 0 && length.compareTo(Duration.ofMinutes(60)) <= 0);
				}
				if (action.kind() == DayPlanner.Kind.RESUME) {
					assertEquals(DayPlanner.Kind.PAUSE, previous.kind());
					assertTrue(length.compareTo(Duration.ofMinutes(5)) >= 0 && length.compareTo(Duration.ofMinutes(15)) <= 0);
				}
			}
		}
	}

	private static final LocalDate JUNE = LocalDate.of(2027, 6, 21);

	private static TimePoint sun(TimePoint.Kind kind, int offset) {
		return new TimePoint(kind, null, offset, 0);
	}

	private static Trigger daily(TimePoint start, TimePoint end) {
		return trigger(start, end, null, EnumSet.allOf(DayOfWeek.class));
	}

	private static DayPlanner.Result result(Trigger trigger, LocalDate date, long seed) {
		return PLANNER.plan(trigger, date, new Random(seed)).orElseThrow();
	}

	@Test
	void scatterNeverTurnsAShortWindowIntoAWholeDay() {
		Trigger t = daily(at(22, 0, 15), at(22, 10, 15));
		int skipped = 0;
		for (long seed = 0; seed < 300; seed++) {
			DayPlanner.Result r = result(t, DAY, seed);
			if (r.window().isEmpty()) {
				skipped++;
				assertTrue(r.problem().startsWith("Skipped on this day, because of the random scatter the end ("),
						r.problem());
			}
			else {
				DayPlanner.Window w = r.window().get();
				assertTrue(w.end().isBefore(w.start().plusSeconds(41 * 60)), w.toString());
			}
		}
		assertTrue(skipped > 0 && skipped < 150, "skipped: " + skipped);
	}

	@Test
	void scatterAroundMidnightIsSkippedToo() {
		Trigger t = daily(at(23, 55, 15), at(0, 5, 15));
		for (long seed = 0; seed < 300; seed++) {
			result(t, DAY, seed).window()
				.ifPresent(w -> assertTrue(w.end().isBefore(w.start().plusSeconds(41 * 60)), w.toString()));
		}
	}

	@Test
	void anEndBeforeTheStartOnlyInSummerIsSkipped() {
		Trigger t = daily(sun(TimePoint.Kind.SUNSET, 60), at(22, 30, 0));
		assertEquals(local(DAY, 22, 30), window(t, DAY, 1).end());
		DayPlanner.Result june = result(t, JUNE, 1);
		assertTrue(june.window().isEmpty());
		assertEquals("Skipped on this day: the end (22:30) is not after the start (22:33).", june.problem());
	}

	@Test
	void windowsMeantToRunOvernightStay() {
		for (LocalDate date : List.of(DAY, JUNE)) {
			LocalDate next = date.plusDays(1);
			assertEquals(local(next, 5, 0), window(daily(at(22, 0, 0), at(5, 0, 0)), date, 1).end());
			assertEquals(local(next, 1, 0),
					window(daily(sun(TimePoint.Kind.SUNSET, 0), at(1, 0, 0)), date, 1).end());
			DayPlanner.Window night = window(
					daily(sun(TimePoint.Kind.SUNSET, 0), sun(TimePoint.Kind.SUNRISE, 0)), date, 1);
			assertEquals(next, LocalDate.ofInstant(night.end(), BERLIN));
		}
	}

	@Test
	void theChangeToSummerTimeDoesNotTurnAWindowRound() {
		LocalDate change = LocalDate.of(2027, 3, 28);
		// 02:30 does not exist on this day and becomes 03:30.
		assertTrue(result(daily(at(2, 30, 0), at(3, 0, 0)), change, 1).window().isEmpty());
		assertEquals(local(change.plusDays(1), 2, 30), window(daily(at(3, 0, 0), at(2, 30, 0)), change, 1).end());
	}

}
