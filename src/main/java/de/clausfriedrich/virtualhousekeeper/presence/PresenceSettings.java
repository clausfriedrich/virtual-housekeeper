package de.clausfriedrich.virtualhousekeeper.presence;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the admin chooses on the page Presence.
 *
 * @param intervalSeconds  how often controller and CCU-Historian are asked
 * @param phoneAwayMinutes how long a phone must be missing until it counts as away
 * @param quietMinutes     how long it must stay quiet after an outer door closed until nobody is at home
 * @param phones           the watched phones
 * @param motion           motion and presence sensors, data points of the CCU-Historian
 * @param doors            contacts of the outer doors, data points of the CCU-Historian
 */
public record PresenceSettings(int intervalSeconds, int phoneAwayMinutes, int quietMinutes, List<Phone> phones,
		List<Sensor> motion, List<Sensor> doors) {

	public static final PresenceSettings DEFAULT = new PresenceSettings(60, 10, 15, List.of(), List.of(), List.of());

	/**
	 * @param variable key of its variable "phone at home"; {@code null} until the service creates it
	 * @param macs     one per WLAN in which the phone uses an address of its own
	 */
	public record Phone(String name, String variable, List<String> macs) {

		public Phone {
			macs = List.copyOf(macs);
		}

	}

	/** A data point of the CCU-Historian with the name shown in the event log. */
	public record Sensor(long id, String name) {
	}

	public PresenceSettings {
		phones = List.copyOf(phones);
		motion = List.copyOf(motion);
		doors = List.copyOf(doors);
	}

	public PresenceSettings withPhones(List<Phone> value) {
		return new PresenceSettings(intervalSeconds, phoneAwayMinutes, quietMinutes, value, motion, doors);
	}

	public PresenceSettings withSensors(List<Sensor> newMotion, List<Sensor> newDoors) {
		return new PresenceSettings(intervalSeconds, phoneAwayMinutes, quietMinutes, phones, newMotion, newDoors);
	}

	public PresenceSettings withTimes(int interval, int phoneAway, int quiet) {
		return new PresenceSettings(interval, phoneAway, quiet, phones, motion, doors);
	}

	/** Whether there is anything to detect presence with. */
	public boolean active() {
		return !phones.isEmpty() || !motion.isEmpty();
	}

	/** @throws IllegalArgumentException with a message for the admin */
	void validate() {
		range("The interval", intervalSeconds, 30, 600, "seconds");
		range("The time until a phone is away", phoneAwayMinutes, 1, 1440, "minutes");
		range("The quiet time after a door", quietMinutes, 1, 1440, "minutes");
		Set<String> names = new HashSet<>();
		Set<String> macs = new HashSet<>();
		for (Phone p : phones) {
			if (p.name() == null || p.name().isBlank() || p.name().length() > 64) {
				throw new IllegalArgumentException("A phone needs a name of at most 64 characters.");
			}
			if (!names.add(p.name())) {
				throw new IllegalArgumentException("There is already a phone '" + p.name() + "'.");
			}
			if (p.macs().isEmpty()) {
				throw new IllegalArgumentException("The phone '" + p.name() + "' needs a MAC address.");
			}
			for (String mac : p.macs()) {
				if (!MacAddress.parse(mac).filter(mac::equals).isPresent()) {
					throw new IllegalArgumentException("'" + mac + "' is not a MAC address like AA-BB-CC-DD-EE-FF.");
				}
				if (!macs.add(mac)) {
					throw new IllegalArgumentException("The MAC address " + mac + " is entered twice.");
				}
			}
		}
		if (motion.isEmpty() != doors.isEmpty()) {
			throw new IllegalArgumentException("Choose at least one motion sensor and at least one outer door, or "
					+ "none of both: motion shows that somebody is there, a door that somebody may have left.");
		}
		Set<Long> ids = new HashSet<>();
		for (List<Sensor> list : List.of(motion, doors)) {
			for (Sensor s : list) {
				if (!ids.add(s.id())) {
					throw new IllegalArgumentException("The data point " + s.id() + " is chosen twice.");
				}
			}
		}
	}

	private static void range(String what, int value, int min, int max, String unit) {
		if (value < min || value > max) {
			throw new IllegalArgumentException(what + " must be between " + min + " and " + max + " " + unit + ".");
		}
	}

}
