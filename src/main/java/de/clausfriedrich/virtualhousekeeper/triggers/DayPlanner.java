package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;

/**
 * Turns a trigger into the concrete switching times of one day: draws the random scatter of start
 * and end and, with {@link Pauses}, the lengths of the on phases and pauses.
 */
final class DayPlanner {

	/** What a planned action does. */
	enum Kind {
		/** Start of the window: value. */
		START,
		/** Start of a pause: end value. */
		PAUSE,
		/** End of a pause: value. */
		RESUME,
		/** End of the window: end value. */
		END;

		/** Whether the action sets the value (as opposed to the end value). */
		boolean on() {
			return this == START || this == RESUME;
		}
	}

	record Action(Instant time, Kind kind) {
	}

	/** The window of a trigger on one day (the day it starts). */
	record Window(Trigger trigger, LocalDate date, Instant start, Instant end, List<Action> actions) {
	}

	/** Either a window or the reason why there is none. */
	record Result(Optional<Window> window, String problem) {

		static Result of(Window window) {
			return new Result(Optional.of(window), null);
		}

		static Result problem(String problem) {
			return new Result(Optional.empty(), problem);
		}

	}

	private final ZoneId zone;

	private final SunTimesSource sun;

	DayPlanner(ZoneId zone, SunTimesSource sun) {
		this.zone = zone;
		this.sun = sun;
	}

	/**
	 * The window of the trigger starting on the date, or empty if the trigger is inactive or not
	 * planned on that weekday.
	 */
	Optional<Result> plan(Trigger trigger, LocalDate date, RandomGenerator random) {
		if (!trigger.active() || !trigger.weekdays().contains(date.getDayOfWeek())) {
			return Optional.empty();
		}
		Instant start;
		Instant end;
		try {
			start = instant(trigger.start(), date, random);
			end = trigger.end().duration() ? afterStart(start, trigger.end(), random)
					: instant(trigger.end(), date, random);
			if (!end.isAfter(start) && !trigger.end().duration()) {
				end = instant(trigger.end(), date.plusDays(1), random);
			}
		}
		catch (NoSunEventException e) {
			return Optional.of(Result.problem(e.getMessage()));
		}
		if (!end.isAfter(start)) {
			return Optional.of(Result.problem("The end lies before the start."));
		}
		List<Action> actions = new ArrayList<>();
		actions.add(new Action(start, Kind.START));
		Pauses pauses = trigger.pauses();
		if (pauses != null) {
			Instant t = start;
			while (true) {
				t = t.plus(minutes(random, pauses.minOnMinutes(), pauses.maxOnMinutes()));
				if (!t.isBefore(end)) {
					break;
				}
				actions.add(new Action(t, Kind.PAUSE));
				t = t.plus(minutes(random, pauses.minPauseMinutes(), pauses.maxPauseMinutes()));
				if (!t.isBefore(end)) {
					break;
				}
				actions.add(new Action(t, Kind.RESUME));
			}
		}
		actions.add(new Action(end, Kind.END));
		return Optional.of(Result.of(new Window(trigger, date, start, end, List.copyOf(actions))));
	}

	private Instant instant(TimePoint point, LocalDate date, RandomGenerator random) {
		ZonedDateTime base = switch (point.kind()) {
			case TIME -> date.atTime(point.time()).atZone(zone);
			case SUNRISE -> sunTimes(date).sunrise()
				.orElseThrow(() -> new NoSunEventException("No sunrise on " + date + "."));
			case SUNSET -> sunTimes(date).sunset()
				.orElseThrow(() -> new NoSunEventException("No sunset on " + date + "."));
			case DURATION -> throw new IllegalArgumentException("A duration needs the start.");
		};
		return scatter(base.toInstant().plus(Duration.ofMinutes(point.offsetMinutes())), point, random);
	}

	/** The end of a window given as a duration: the drawn start plus the duration, scattered. */
	private static Instant afterStart(Instant start, TimePoint duration, RandomGenerator random) {
		return scatter(start.plus(Duration.ofMinutes(duration.offsetMinutes())), duration, random);
	}

	private static Instant scatter(Instant time, TimePoint point, RandomGenerator random) {
		if (point.randomMinutes() > 0) {
			long scatter = point.randomMinutes() * 60L;
			return time.plusSeconds(random.nextLong(-scatter, scatter + 1));
		}
		return time;
	}

	private SunTimes sunTimes(LocalDate date) {
		return sun.sunTimes(date)
			.orElseThrow(() -> new NoSunEventException("Sunrise and sunset are unknown: set LOCATION_LATITUDE "
					+ "and LOCATION_LONGITUDE."));
	}

	/** A random length between min and max minutes, to the second. */
	private static Duration minutes(RandomGenerator random, int min, int max) {
		return Duration.ofSeconds(random.nextLong(min * 60L, max * 60L + 1));
	}

	private static final class NoSunEventException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		NoSunEventException(String message) {
			super(message);
		}

	}

}
