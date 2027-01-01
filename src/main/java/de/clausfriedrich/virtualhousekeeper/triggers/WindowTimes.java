package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;

import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;

/**
 * Start and end of a trigger on a day with their offsets, still without random scatter. Decides
 * whether an end before the start means the next day (22:00 to 05:00) or came about by chance of
 * the season (sunset +60 min to 22:30 in June): such a day has no window, otherwise the variable
 * would stay on for about 24 hours.
 */
public final class WindowTimes {

	private static final int DAYS_PER_YEAR = 365;

	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

	/**
	 * Either start and end or the reason why there is no window.
	 *
	 * @param problem {@code null} if there is a window
	 */
	public record Times(Instant start, Instant end, String problem) {
	}

	private final ZoneId zone;

	private final SunTimesSource sun;

	public WindowTimes(ZoneId zone, SunTimesSource sun) {
		this.zone = zone;
		this.sun = sun;
	}

	/** The times of the window that starts on the date. */
	public Times of(Trigger trigger, LocalDate date) {
		TimePoint from = trigger.start();
		TimePoint to = trigger.end();
		try {
			Instant start = instant(from, date);
			if (to.duration()) {
				return new Times(start, start.plus(Duration.ofMinutes(to.offsetMinutes())), null);
			}
			Instant end = instant(to, date);
			if (!endsSameDay(from, to, date)) {
				if (everEndsSameDay(from, to, date)) {
					return new Times(null, null, "Skipped on this day: " + endBeforeStart(start, end));
				}
				end = instant(to, date.plusDays(1));
			}
			if (!end.isAfter(start)) {
				return new Times(null, null, "Skipped on this day: " + endBeforeStart(start, end));
			}
			return new Times(start, end, null);
		}
		catch (NoSunEventException e) {
			return new Times(null, null, e.getMessage());
		}
	}

	/** E.g. {@code the end (22:30) is not after the start (22:33).} */
	String endBeforeStart(Instant start, Instant end) {
		return "the end (" + CLOCK.format(end.atZone(zone)) + ") is not after the start ("
				+ CLOCK.format(start.atZone(zone)) + ").";
	}

	/** Compares wall clock times, so that the change to summer time does not turn a window round. */
	private boolean endsSameDay(TimePoint from, TimePoint to, LocalDate date) {
		return wallClock(to, date).isAfter(wallClock(from, date));
	}

	/** Whether the window ends on the day it starts at some time of the year: then it is not meant to run overnight. */
	private boolean everEndsSameDay(TimePoint from, TimePoint to, LocalDate date) {
		if (!from.astro() && !to.astro()) {
			return false;
		}
		for (int i = 1; i <= DAYS_PER_YEAR; i++) {
			try {
				if (endsSameDay(from, to, date.plusDays(i))) {
					return true;
				}
			}
			catch (NoSunEventException e) {
				// Polar day or night: this day says nothing.
			}
		}
		return false;
	}

	private LocalDateTime wallClock(TimePoint point, LocalDate date) {
		LocalDateTime base = point.astro() ? sunEvent(point, date).toLocalDateTime() : date.atTime(point.time());
		return base.plusMinutes(point.offsetMinutes());
	}

	private Instant instant(TimePoint point, LocalDate date) {
		ZonedDateTime base = point.astro() ? sunEvent(point, date) : date.atTime(point.time()).atZone(zone);
		return base.toInstant().plus(Duration.ofMinutes(point.offsetMinutes()));
	}

	private ZonedDateTime sunEvent(TimePoint point, LocalDate date) {
		SunTimes times = sun.sunTimes(date)
			.orElseThrow(() -> new NoSunEventException("Sunrise and sunset are unknown: set LOCATION_LATITUDE "
					+ "and LOCATION_LONGITUDE."));
		boolean sunrise = point.kind() == TimePoint.Kind.SUNRISE;
		Optional<ZonedDateTime> event = sunrise ? times.sunrise() : times.sunset();
		return event.orElseThrow(
				() -> new NoSunEventException("No " + (sunrise ? "sunrise" : "sunset") + " on " + date + "."));
	}

	private static final class NoSunEventException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		NoSunEventException(String message) {
			super(message);
		}

	}

}
