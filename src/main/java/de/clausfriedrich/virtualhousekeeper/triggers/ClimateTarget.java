package de.clausfriedrich.virtualhousekeeper.triggers;

import java.math.BigDecimal;

/**
 * The air conditioner a trigger switches, with the settings it gets at the start of the window.
 *
 * @param deviceId     id of the device at Sensibo; stays the same when the room is renamed
 * @param room         name of the room when the trigger was saved, for display
 * @param mode         e.g. {@code cool}, as Sensibo names it
 * @param temperature  target temperature in the unit of the device, {@code null} to leave it as it is
 * @param fanLevel     e.g. {@code auto}, {@code null} to leave it as it is
 * @param runOnMinutes how long the device runs on in fan-only mode after the end of the window;
 *                     0 switches it off at once
 */
public record ClimateTarget(String deviceId, String room, String mode, BigDecimal temperature, String fanLevel,
		int runOnMinutes) {

	/** The mode in which only the fan runs. */
	public static final String FAN = "fan";

	/** Longest run-on. */
	public static final int MAX_RUN_ON_MINUTES = 240;

	public ClimateTarget {
		if (deviceId == null || deviceId.isBlank()) {
			throw new IllegalArgumentException("An air conditioner is required.");
		}
		if (mode == null || mode.isBlank()) {
			throw new IllegalArgumentException("A mode of the air conditioner is required.");
		}
		room = room == null || room.isBlank() ? deviceId : room;
		temperature = temperature == null ? null : new BigDecimal(temperature.stripTrailingZeros().toPlainString());
		fanLevel = fanLevel == null || fanLevel.isBlank() ? null : fanLevel;
		if (runOnMinutes < 0 || runOnMinutes > MAX_RUN_ON_MINUTES) {
			throw new IllegalArgumentException("The run-on time must be between 1 and " + MAX_RUN_ON_MINUTES
					+ " minutes.");
		}
	}

	/** Whether the trigger itself runs only the fan. */
	public boolean fanOnly() {
		return FAN.equals(mode);
	}

	/** E.g. {@code cool, 24 °, fan auto}. */
	public String describeSettings() {
		return mode + (temperature == null ? "" : ", " + temperature.toPlainString() + " °")
				+ (fanLevel == null ? "" : ", fan " + fanLevel);
	}

	/** What happens at the end of the window. */
	public String describeEnd() {
		return runOnMinutes == 0 ? "off" : "fan only for " + runOnMinutes + " min, then off";
	}

}
