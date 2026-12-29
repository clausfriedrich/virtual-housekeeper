package de.clausfriedrich.virtualhousekeeper.calendar;

import java.net.URI;
import java.time.LocalTime;

/**
 * A calendar read from an address (ICS). The address may reveal where somebody lives or hold a secret
 * key, so it is shown only in the edit form and never logged.
 *
 * @param id               stays the same when name or address change
 * @param url              {@code http} or {@code https}; {@code webcal} is turned into {@code https}
 * @param onOverview       show the next dates on the overview (readable without login)
 * @param aiMayRead        the AI may read the entries over MCP
 * @param remind           send a message to the phone
 * @param remindDaysBefore 0 for the day itself, 1 for the day before
 * @param remindTime       when the message is sent
 */
public record CalendarFeed(String id, String name, String url, boolean onOverview, boolean aiMayRead, boolean remind,
		int remindDaysBefore, LocalTime remindTime) {

	static final int MAX_NAME = 60;

	public static final int MAX_DAYS_BEFORE = 7;

	/** @throws IllegalArgumentException with a message for the admin if a value is not valid */
	public CalendarFeed {
		name = name == null ? "" : name.strip();
		if (id == null || id.isBlank()) {
			throw new IllegalArgumentException("The id is missing.");
		}
		if (name.isEmpty() || name.length() > MAX_NAME) {
			throw new IllegalArgumentException("The name must have 1 to " + MAX_NAME + " characters.");
		}
		url = address(url);
		if (remindDaysBefore < 0 || remindDaysBefore > MAX_DAYS_BEFORE) {
			throw new IllegalArgumentException("The reminder can come 0 to " + MAX_DAYS_BEFORE + " days before.");
		}
		if (remindTime == null) {
			throw new IllegalArgumentException("The time of the reminder is missing.");
		}
	}

	private static String address(String text) {
		String url = text == null ? "" : text.strip();
		if (url.regionMatches(true, 0, "webcal://", 0, 9)) {
			url = "https://" + url.substring(9);
		}
		else if (url.regionMatches(true, 0, "webcals://", 0, 10)) {
			url = "https://" + url.substring(10);
		}
		try {
			URI uri = URI.create(url);
			boolean http = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
			if (http && uri.getHost() != null && uri.getUserInfo() == null) {
				return url;
			}
		}
		catch (IllegalArgumentException e) {
			// answered below, without repeating the address
		}
		throw new IllegalArgumentException("The address must start with https://, http:// or webcal:// and must not "
				+ "hold spaces or a login.");
	}

	/** The server of the address, the only part of it shown in lists. */
	public String host() {
		return URI.create(url).getHost();
	}

}
