package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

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

	private final WindowTimes windowTimes;

	DayPlanner(ZoneId zone, SunTimesSource sun) {
		this.windowTimes = new WindowTimes(zone, sun);
	}

	/** Why the trigger has no window on the date by its own times, or empty if it has one or is not due. */
	Optional<String> problem(Trigger trigger, LocalDate date) {
		if (!trigger.active() || !trigger.weekdays().contains(date.getDayOfWeek())) {
			return Optional.empty();
		}
		return Optional.ofNullable(windowTimes.of(trigger, date).problem());
	}

	/**
	 * The window of the trigger starting on the date, or empty if the trigger is inactive or not
	 * planned on that weekday.
	 */
	Optional<Result> plan(Trigger trigger, LocalDate date, RandomGenerator random) {
		if (!trigger.active() || !trigger.weekdays().contains(date.getDayOfWeek())) {
			return Optional.empty();
		}
		WindowTimes.Times times = windowTimes.of(trigger, date);
		if (times.problem() != null) {
			return Optional.of(Result.problem(times.problem()));
		}
		Instant start = scatter(times.start(), trigger.start(), random);
		// A duration counts from the drawn start.
		Instant end = scatter(trigger.end().duration()
				? start.plus(Duration.ofMinutes(trigger.end().offsetMinutes())) : times.end(), trigger.end(), random);
		if (!end.isAfter(start)) {
			return Optional.of(Result.problem("Skipped on this day, because of the random scatter "
					+ windowTimes.endBeforeStart(start, end)));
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

	private static Instant scatter(Instant time, TimePoint point, RandomGenerator random) {
		if (point.randomMinutes() > 0) {
			long scatter = point.randomMinutes() * 60L;
			return time.plusSeconds(random.nextLong(-scatter, scatter + 1));
		}
		return time;
	}

	/** A random length between min and max minutes, to the second. */
	private static Duration minutes(RandomGenerator random, int min, int max) {
		return Duration.ofSeconds(random.nextLong(min * 60L, max * 60L + 1));
	}

}
