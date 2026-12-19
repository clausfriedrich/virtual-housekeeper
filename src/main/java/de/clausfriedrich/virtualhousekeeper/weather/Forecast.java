package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * Values from Open-Meteo: per day yesterday, today and the next two days, and the precipitation and
 * wind per hour.
 *
 * @param fetchedAt      when they were fetched
 * @param days           per day; a value may be {@code null} if Open-Meteo has none
 * @param hourlyRainMm   precipitation in mm per hour, by the start of the hour, sorted; hours
 *                       without a value are missing
 * @param hourlyWindKmh  wind speed (10 m) in km/h at the full hour, sorted; hours without a value
 *                       are missing
 * @param hourlyGustsKmh gusts (10 m) in km/h at the full hour, sorted; hours without a value are
 *                       missing
 */
public record Forecast(Instant fetchedAt, Map<LocalDate, Day> days, Map<Instant, BigDecimal> hourlyRainMm,
		Map<Instant, BigDecimal> hourlyWindKmh, Map<Instant, BigDecimal> hourlyGustsKmh) {

	/** Without hourly values. */
	public Forecast(Instant fetchedAt, Map<LocalDate, Day> days) {
		this(fetchedAt, days, Map.of());
	}

	/** Without hourly wind. */
	public Forecast(Instant fetchedAt, Map<LocalDate, Day> days, Map<Instant, BigDecimal> hourlyRainMm) {
		this(fetchedAt, days, hourlyRainMm, Map.of(), Map.of());
	}

	/**
	 * @param rainMm      precipitation sum in mm
	 * @param maxC        highest temperature in °C
	 * @param minC        lowest temperature in °C
	 * @param weatherCode WMO weather code
	 * @param windMaxKmh  highest wind speed (10 m) in km/h
	 * @param gustsMaxKmh highest gusts (10 m) in km/h
	 */
	public record Day(BigDecimal rainMm, BigDecimal maxC, BigDecimal minC, Integer weatherCode, BigDecimal windMaxKmh,
			BigDecimal gustsMaxKmh) {

		/** Without wind. */
		public Day(BigDecimal rainMm, BigDecimal maxC, BigDecimal minC, Integer weatherCode) {
			this(rainMm, maxC, minC, weatherCode, null, null);
		}

	}

	public Day day(LocalDate date) {
		return days.get(date);
	}

	/** A short description of a WMO weather code, e.g. "rain". */
	public static String describe(Integer code) {
		if (code == null) {
			return "";
		}
		return switch (code) {
			case 0 -> "clear";
			case 1, 2 -> "partly cloudy";
			case 3 -> "overcast";
			case 45, 48 -> "fog";
			case 51, 53, 55, 56, 57 -> "drizzle";
			case 61, 63, 65, 66, 67, 80, 81, 82 -> "rain";
			case 71, 73, 75, 77, 85, 86 -> "snow";
			case 95, 96, 99 -> "thunderstorm";
			default -> "code " + code;
		};
	}

}
