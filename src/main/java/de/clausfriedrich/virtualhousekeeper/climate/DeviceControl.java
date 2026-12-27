package de.clausfriedrich.virtualhousekeeper.climate;

import java.math.BigDecimal;

/** Reads and switches a single air conditioner. */
interface DeviceControl {

	/** @throws SensiboException if there is no usable answer */
	AirConditioner read(String id);

	/**
	 * Returns when the device has carried out the command.
	 *
	 * @param current     the device as just read
	 * @param mode        {@code null} to leave it as it is; likewise temperature and fan level
	 * @throws SensiboException if it did not work
	 */
	void send(AirConditioner current, boolean on, String mode, BigDecimal temperature, String fanLevel);

}
