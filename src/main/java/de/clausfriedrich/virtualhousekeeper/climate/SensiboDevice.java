package de.clausfriedrich.virtualhousekeeper.climate;

import java.util.List;
import java.util.Map;

/**
 * The switchable side of a Sensibo device.
 *
 * @param state the current {@code acState} as Sensibo gave it
 * @param modes what the device offers, by mode; empty if Sensibo does not say
 */
public record SensiboDevice(Map<String, Object> state, Map<String, Mode> modes) {

	/** Nothing known. */
	static final SensiboDevice UNKNOWN = new SensiboDevice(Map.of(), Map.of());

	/**
	 * @param temperatures target temperatures in the unit of the device, empty if it has none in this mode
	 * @param fanLevels    empty if the device has none in this mode
	 * @param others       further settings (e.g. {@code swing}) with their possible values
	 */
	public record Mode(List<Integer> temperatures, List<String> fanLevels, Map<String, List<String>> others) {
	}

}
