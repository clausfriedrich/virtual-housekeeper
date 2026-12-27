package de.clausfriedrich.virtualhousekeeper.climate;

import java.math.BigDecimal;

/**
 * One Sensibo device as Sensibo reports it. A value that is missing in the answer is {@code null}.
 *
 * @param name              name of the room in the Sensibo app
 * @param online            whether the device is connected to Sensibo; if not, the values are old
 * @param on                whether the air conditioner is on
 * @param mode              e.g. {@code cool}, {@code heat}, {@code fan}
 * @param targetTemperature in {@code targetUnit}
 * @param targetUnit        {@code C} or {@code F}
 * @param fanLevel          e.g. {@code auto}
 * @param temperature       of the room, °C
 * @param humidity          of the room, %
 */
public record AirConditioner(String id, String name, boolean online, Boolean on, String mode,
		BigDecimal targetTemperature, String targetUnit, String fanLevel, BigDecimal temperature,
		BigDecimal humidity) {
}
