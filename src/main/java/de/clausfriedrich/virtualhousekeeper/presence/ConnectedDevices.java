package de.clausfriedrich.virtualhousekeeper.presence;

import java.util.Set;

/** Where the detection learns which devices are in the WLAN right now. */
@FunctionalInterface
public interface ConnectedDevices {

	/**
	 * The MAC addresses of all connected devices, written as in {@link MacAddress}.
	 *
	 * @throws RuntimeException if they cannot be read; an outage must never look like an empty list
	 */
	Set<String> macs();

}
