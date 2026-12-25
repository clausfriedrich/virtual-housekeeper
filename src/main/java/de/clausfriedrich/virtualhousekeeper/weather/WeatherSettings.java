package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;

/**
 * Settings of the rain logic, stored in {@code weather.json}.
 *
 * @param rainVariable    boolean variable "enough rain", e.g. {@code regen.ausreichend}; empty: the
 *                        rain logic is off. Irrigation triggers take it as condition
 *                        {@code regen.ausreichend off}
 * @param thresholdMm     from how many millimetres rain counts as enough; {@code null}: off
 * @param stationVariable optional number variable with the rain the weather station measured today
 *                        in mm (e.g. filled by a CCU program); {@code null} without a station
 * @param stationYesterdayVariable optional number variable with the rain the weather station
 *                        measured yesterday in mm; {@code null}: Open-Meteo gives it
 */
public record WeatherSettings(String rainVariable, BigDecimal thresholdMm, String stationVariable,
		String stationYesterdayVariable) {

	public WeatherSettings {
		rainVariable = blank(rainVariable);
		stationVariable = blank(stationVariable);
		stationYesterdayVariable = blank(stationYesterdayVariable);
	}

	/** Without a station value for yesterday. */
	public WeatherSettings(String rainVariable, BigDecimal thresholdMm, String stationVariable) {
		this(rainVariable, thresholdMm, stationVariable, null);
	}

	public static WeatherSettings defaults() {
		return new WeatherSettings(null, null, null);
	}

	/** Whether the rain logic sets its variable. */
	public boolean active() {
		return rainVariable != null && thresholdMm != null;
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
