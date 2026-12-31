package de.clausfriedrich.virtualhousekeeper.cameras;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.clausfriedrich.virtualhousekeeper.presence.MacAddress;

/**
 * Which cameras are watched for an outage, stored in {@value CameraWatchStore#SETTINGS}.
 *
 * @param waitMinutes how long a camera must be gone before it counts as an outage; bridges a restart
 */
public record CameraWatchSettings(int waitMinutes, List<Watched> cameras) {

	public static final int DEFAULT_WAIT_MINUTES = 3;

	public static final int MAX_WAIT_MINUTES = 60;

	static final CameraWatchSettings DEFAULT = new CameraWatchSettings(DEFAULT_WAIT_MINUTES, List.of());

	/** IPv4 address and port of a camera. */
	public record Address(String ip, int port) {

		/** Reolink's "media port", on by default. */
		public static final int DEFAULT_PORT = 9000;

		private static final String OCTET = "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])";

		private static final Pattern FORMAT = Pattern
			.compile("(" + OCTET + "(?:\\." + OCTET + "){3})(?::([0-9]{1,5}))?");

		/** @throws IllegalArgumentException with a message for the admin */
		public static Address parse(String text) {
			Matcher m = FORMAT.matcher(text == null ? "" : text.strip());
			int port = !m.matches() ? 0 : m.group(2) == null ? DEFAULT_PORT : Integer.parseInt(m.group(2));
			if (port < 1 || port > 65535) {
				throw new IllegalArgumentException(
						"The address must be an IP address, e.g. 192.168.0.50 or 192.168.0.50:443.");
			}
			return new Address(m.group(1), port);
		}

		@Override
		public String toString() {
			return port == DEFAULT_PORT ? ip : ip + ":" + port;
		}

	}

	/**
	 * @param mac      for the comparison with the Omada controller; {@code null} without it
	 * @param variable boolean variable that is true during an outage; {@code null} for none
	 */
	public record Watched(String camera, Address address, String mac, String variable) {
	}

	public CameraWatchSettings {
		cameras = List.copyOf(cameras);
	}

	public Optional<Watched> camera(String name) {
		return cameras.stream().filter(w -> w.camera().equals(name)).findFirst();
	}

	/** @throws IllegalArgumentException with a message for the admin */
	void validate() {
		if (waitMinutes < 1 || waitMinutes > MAX_WAIT_MINUTES) {
			throw new IllegalArgumentException("The waiting time must be between 1 and " + MAX_WAIT_MINUTES + " minutes.");
		}
		Set<String> names = new HashSet<>();
		Set<String> ips = new HashSet<>();
		Set<String> macs = new HashSet<>();
		for (Watched w : cameras) {
			if (w.camera() == null || !names.add(w.camera())) {
				throw new IllegalArgumentException("A camera is missing its name or is watched twice.");
			}
			if (w.address() == null || !ips.add(w.address().ip())) {
				throw new IllegalArgumentException("Every camera needs an address of its own.");
			}
			if (w.mac() != null && (MacAddress.parse(w.mac()).isEmpty() || !macs.add(w.mac()))) {
				throw new IllegalArgumentException("Every camera needs a valid MAC address of its own.");
			}
		}
	}

}
