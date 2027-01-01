package de.clausfriedrich.virtualhousekeeper.radio;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * A speaker as the admin entered it.
 *
 * @param id      stays the same when the room is renamed
 * @param room    name shown to the admin
 * @param address fixed IPv4 address in the home network
 * @param volume  volume at which the housekeeper plays, 0 to 100
 * @param aiMayControl whether the AI may start and stop radio on it over MCP
 */
public record Speaker(String id, String room, String address, int volume, boolean aiMayControl) {

	public static final int MAX_NAME = 60;

	private static final Pattern IPV4 = Pattern.compile("(\\d{1,3})(\\.\\d{1,3}){3}");

	public Speaker {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("An id is required.");
		}
		if (room == null || room.isBlank() || room.strip().length() > MAX_NAME) {
			throw new IllegalArgumentException("A room name of at most " + MAX_NAME + " characters is required.");
		}
		room = room.strip();
		address = address == null ? "" : address.strip();
		if (!inHomeNetwork(address)) {
			throw new IllegalArgumentException("The IP address must be one of the home network, such as 192.168.1.20.");
		}
		if (volume < 1 || volume > 100) {
			throw new IllegalArgumentException("The volume must be 1 to 100.");
		}
	}

	/** A speaker the AI may not control. */
	public Speaker(String id, String room, String address, int volume) {
		this(id, room, address, volume, false);
	}

	/** Whether the text is an IPv4 address of a private network (or this machine); no name is looked up. */
	static boolean inHomeNetwork(String address) {
		if (address == null || !IPV4.matcher(address).matches()) {
			return false;
		}
		String[] parts = address.split("\\.");
		byte[] bytes = new byte[4];
		for (int i = 0; i < 4; i++) {
			int value = Integer.parseInt(parts[i]);
			if (value > 255) {
				return false;
			}
			bytes[i] = (byte) value;
		}
		try {
			InetAddress a = InetAddress.getByAddress(bytes);
			return a.isSiteLocalAddress() || a.isLoopbackAddress();
		}
		catch (UnknownHostException e) {
			return false;
		}
	}

}
