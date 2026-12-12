package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.LocalTime;
import java.util.Objects;

/**
 * Start or end of a trigger window: a clock time, sunrise or sunset, shifted by a fixed offset and
 * scattered at random by up to ± {@code randomMinutes}.
 *
 * @param kind          what the time is based on
 * @param time          the clock time for {@link Kind#TIME}, {@code null} otherwise
 * @param offsetMinutes fixed shift, negative means earlier
 * @param randomMinutes random scatter in both directions, 0 for none; drawn anew every day
 */
public record TimePoint(Kind kind, LocalTime time, int offsetMinutes, int randomMinutes) {

	public enum Kind {
		TIME, SUNRISE, SUNSET
	}

	/** Largest offset and scatter: half a day. */
	public static final int MAX_MINUTES = 12 * 60;

	public TimePoint {
		Objects.requireNonNull(kind, "kind");
		if (kind == Kind.TIME && time == null) {
			throw new IllegalArgumentException("A clock time is required.");
		}
		if (kind != Kind.TIME) {
			time = null;
		}
		if (Math.abs(offsetMinutes) > MAX_MINUTES) {
			throw new IllegalArgumentException("The offset must be between -" + MAX_MINUTES + " and " + MAX_MINUTES
					+ " minutes.");
		}
		if (randomMinutes < 0 || randomMinutes > MAX_MINUTES) {
			throw new IllegalArgumentException("The random scatter must be between 0 and " + MAX_MINUTES + " minutes.");
		}
	}

	/** Whether the time depends on the sun. */
	public boolean astro() {
		return kind != Kind.TIME;
	}

	/** Short text, e.g. {@code sunset -30 min ±15 min} or {@code 22:30 ±10 min}. */
	public String describe() {
		StringBuilder sb = new StringBuilder(switch (kind) {
			case TIME -> time.toString();
			case SUNRISE -> "sunrise";
			case SUNSET -> "sunset";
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
