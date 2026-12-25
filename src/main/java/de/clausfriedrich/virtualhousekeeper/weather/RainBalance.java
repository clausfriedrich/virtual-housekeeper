package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;

/**
 * How the rain logic adds up the rain of yesterday and today. Measured rain counts before forecast
 * rain: a day (or part of it) the weather station has measured is not taken from Open-Meteo.
 *
 * @param yesterdayMm       rain of yesterday; {@code null} if not known
 * @param yesterdayMeasured whether the station measured it (otherwise Open-Meteo)
 * @param todayMm           with {@code todayMeasured} the rain measured today until now, otherwise
 *                          the forecast for the whole day; {@code null} if not known
 * @param todayMeasured     whether the station measured it (otherwise Open-Meteo)
 * @param restOfTodayMm     only with {@code todayMeasured}: the forecast from now until midnight;
 *                          {@code null} if not known
 */
public record RainBalance(BigDecimal yesterdayMm, boolean yesterdayMeasured, BigDecimal todayMm,
		boolean todayMeasured, BigDecimal restOfTodayMm) {

	/**
	 * The sum compared with the threshold. Without any measured value both days must be known; with
	 * one, a missing forecast counts as no rain. {@code null} if there is nothing to go by.
	 */
	public BigDecimal totalMm() {
		if (!yesterdayMeasured && !todayMeasured && (yesterdayMm == null || todayMm == null)) {
			return null;
		}
		return orZero(yesterdayMm).add(orZero(todayMm)).add(orZero(restOfTodayMm));
	}

	private static BigDecimal orZero(BigDecimal value) {
		return value == null ? BigDecimal.ZERO : value;
	}

}
