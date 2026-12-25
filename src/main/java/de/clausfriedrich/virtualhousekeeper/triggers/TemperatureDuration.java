package de.clausfriedrich.virtualhousekeeper.triggers;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Adjusts the length of a calendar trigger's entry to the highest temperature forecast for its day,
 * e.g. to water longer on hot days: every degree above or below the base makes the normal duration
 * longer or shorter by a percentage of itself, within a shortest and a longest duration. Applied
 * when the housekeeper plans the next day; the trigger itself stays as it is.
 *
 * @param baseC            temperature in °C at which the normal duration applies
 * @param percentPerDegree change per degree in percent of the normal duration, more than 0
 * @param minMinutes       shortest duration; also applies when it is so cold that nothing would be left
 * @param maxMinutes       longest duration
 */
public record TemperatureDuration(BigDecimal baseC, BigDecimal percentPerDegree, int minMinutes, int maxMinutes) {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final BigDecimal MAX_BASE = BigDecimal.valueOf(50);

	public TemperatureDuration {
		Objects.requireNonNull(baseC, "baseC");
		Objects.requireNonNull(percentPerDegree, "percentPerDegree");
		if (baseC.abs().compareTo(MAX_BASE) > 0) {
			throw new IllegalArgumentException("The base temperature must be between -50 and 50 °C.");
		}
		if (percentPerDegree.signum() <= 0 || percentPerDegree.compareTo(HUNDRED) > 0) {
			throw new IllegalArgumentException("The percentage per degree must be more than 0 and at most 100.");
		}
		if (minMinutes < 1 || minMinutes > TimePoint.MAX_DURATION_MINUTES) {
			throw new IllegalArgumentException("The shortest duration must be between 1 and "
					+ TimePoint.MAX_DURATION_MINUTES + " minutes.");
		}
		if (maxMinutes < minMinutes || maxMinutes > TimePoint.MAX_DURATION_MINUTES) {
			throw new IllegalArgumentException("The longest duration must be between the shortest duration and "
					+ TimePoint.MAX_DURATION_MINUTES + " minutes.");
		}
	}

	/** The change in percent of the normal duration, before the limits; negative means shorter. */
	private BigDecimal percent(BigDecimal temperatureC) {
		return temperatureC.subtract(baseC).multiply(percentPerDegree);
	}

	/** The duration before the limits, in whole minutes; may be 0 or less. */
	private long unlimited(long normalMinutes, BigDecimal temperatureC) {
		return HUNDRED.add(percent(temperatureC))
			.multiply(BigDecimal.valueOf(normalMinutes))
			.divide(HUNDRED, 0, RoundingMode.HALF_UP)
			.longValue();
	}

	/** The duration in minutes at this temperature. */
	public int minutes(long normalMinutes, BigDecimal temperatureC) {
		return (int) Math.clamp(unlimited(normalMinutes, temperatureC), minMinutes, maxMinutes);
	}

	/**
	 * Why the duration is what it is, for the calendar entry, e.g. {@code Duration 108 min instead of
	 * 90 min: up to 24 °C forecast, +20 % (5 % per degree from 20 °C).}
	 */
	public String explain(long normalMinutes, BigDecimal temperatureC) {
		int minutes = minutes(normalMinutes, temperatureC);
		long unlimited = unlimited(normalMinutes, temperatureC);
		BigDecimal percent = percent(temperatureC);
		return "Duration " + minutes + " min" + (minutes == normalMinutes ? "" : " instead of " + normalMinutes + " min")
				+ ": up to " + text(temperatureC) + " °C forecast, " + (percent.signum() > 0 ? "+" : "") + text(percent)
				+ " % (" + text(percentPerDegree) + " % per degree from " + text(baseC) + " °C)"
				+ (unlimited < minMinutes ? ", raised to the shortest duration"
						: unlimited > maxMinutes ? ", limited to the longest duration" : "")
				+ ".";
	}

	/** Short text, e.g. {@code 5 % per degree from 20 °C, 45–150 min}. */
	public String describe() {
		return text(percentPerDegree) + " % per degree from " + text(baseC) + " °C, " + minMinutes + "–" + maxMinutes
				+ " min";
	}

	private static String text(BigDecimal value) {
		return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
	}

}
