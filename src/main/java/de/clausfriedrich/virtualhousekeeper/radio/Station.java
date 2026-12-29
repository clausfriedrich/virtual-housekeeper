package de.clausfriedrich.virtualhousekeeper.radio;

import java.net.URI;

/**
 * An internet radio station.
 *
 * @param id     stays the same when the station is renamed
 * @param name   shown to the admin and in the Sonos app
 * @param url    address of the stream, {@code http} or {@code https}; the speaker fetches it itself
 * @param active only active stations are chosen by the housekeeper; the admin may still listen to others
 */
public record Station(String id, String name, String url, boolean active) {

	public Station {
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("An id is required.");
		}
		if (name == null || name.isBlank() || name.strip().length() > Speaker.MAX_NAME) {
			throw new IllegalArgumentException("A name of at most " + Speaker.MAX_NAME + " characters is required.");
		}
		name = name.strip();
		url = url == null ? "" : url.strip();
		URI uri;
		try {
			uri = URI.create(url);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("The stream address is not valid.");
		}
		if (uri.getHost() == null || !"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
			throw new IllegalArgumentException("The stream address must begin with http:// or https://.");
		}
	}

}
