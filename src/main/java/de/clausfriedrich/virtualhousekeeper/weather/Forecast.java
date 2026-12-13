package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * Daily values from Open-Meteo: yesterday, today and tomorrow.
 *
 * @param fetchedAt when they were fetched
 * @param days      per day; a value may be {@code null} if Open-Meteo has none
 */
public record Forecast(Instant fetchedAt, Map<LocalDate, Day> days) {

	/**
	 * @param rainMm      precipitation sum in mm
	 * @param maxC        highest temperature in °C
	 * @param minC        lowest temperature in °C
	 * @param weatherCode WMO weather code
	 */
	public record Day(BigDecimal rainMm, BigDecimal maxC, BigDecimal minC, Integer weatherCode) {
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
