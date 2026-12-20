package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.LocalTime;
import java.util.Objects;

/**
 * Start or end of a trigger window: a clock time, sunrise or sunset, shifted by a fixed offset and
 * scattered at random by up to ± {@code randomMinutes}. The end may instead be a duration after the
 * start ({@link Kind#DURATION}).
 *
 * @param kind          what the time is based on
 * @param time          the clock time for {@link Kind#TIME}, {@code null} otherwise
 * @param offsetMinutes fixed shift, negative means earlier; for {@link Kind#DURATION} the length of
 *                      the window in minutes, at least 1
 * @param randomMinutes random scatter in both directions, 0 for none; drawn anew every day
 */
public record TimePoint(Kind kind, LocalTime time, int offsetMinutes, int randomMinutes) {

	public enum Kind {
		TIME, SUNRISE, SUNSET,
		/** Only for the end: the start plus a number of minutes. */
		DURATION
	}

	/** Largest offset and scatter: half a day. */
	public static final int MAX_MINUTES = 12 * 60;

	/** Longest duration: a day. */
	public static final int MAX_DURATION_MINUTES = 24 * 60;

	public TimePoint {
		Objects.requireNonNull(kind, "kind");
		if (kind == Kind.TIME && time == null) {
			throw new IllegalArgumentException("A clock time is required.");
		}
		if (kind != Kind.TIME) {
			time = null;
		}
		if (kind == Kind.DURATION) {
			if (offsetMinutes < 1 || offsetMinutes > MAX_DURATION_MINUTES) {
				throw new IllegalArgumentException("The duration must be between 1 and " + MAX_DURATION_MINUTES
						+ " minutes.");
			}
		}
		else if (Math.abs(offsetMinutes) > MAX_MINUTES) {
			throw new IllegalArgumentException("The offset must be between -" + MAX_MINUTES + " and " + MAX_MINUTES
					+ " minutes.");
		}
		if (randomMinutes < 0 || randomMinutes > MAX_MINUTES) {
			throw new IllegalArgumentException("The random scatter must be between 0 and " + MAX_MINUTES + " minutes.");
		}
	}

	/** Whether the time depends on the sun. */
	public boolean astro() {
		return kind == Kind.SUNRISE || kind == Kind.SUNSET;
	}

	/** Whether this is a duration after the start instead of a time. */
	public boolean duration() {
		return kind == Kind.DURATION;
	}

	/**
	 * Short text, e.g. {@code sunset -30 min ±15 min}, {@code 22:30 ±10 min} or
	 * {@code 30 min after start}.
	 */
	public String describe() {
		if (kind == Kind.DURATION) {
			return offsetMinutes + " min after start" + (randomMinutes == 0 ? "" : " ±" + randomMinutes + " min");
		}
		StringBuilder sb = new StringBuilder(switch (kind) {
			case TIME -> time.toString();
			case SUNRISE -> "sunrise";
			case SUNSET -> "sunset";
			case DURATION -> throw new IllegalStateException();
		});
		if (offsetMinutes != 0) {
			sb.append(offsetMinutes > 0 ? " +" : " ").append(offsetMinutes).append(" min");
		}
		if (randomMinutes != 0) {
			sb.append(" ±").append(randomMinutes).append(" min");
		}
		return sb.toString();
	}

}
