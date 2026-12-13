package de.clausfriedrich.virtualhousekeeper.calendar;

import java.net.URI;
import java.util.Map;

/**
 * Access to the calendar (CalDAV, e.g. iCloud), read from environment variables:
 * <ul>
 * <li>{@code CALENDAR_USER}: Apple ID (or CalDAV user); without it the calendar is off</li>
 * <li>{@code CALENDAR_PASSWORD}: for iCloud an app-specific password</li>
 * <li>{@code CALENDAR_NAME}: display name of the calendar, e.g. {@code Family}</li>
 * <li>{@code CALENDAR_URL}: CalDAV server, default {@code https://caldav.icloud.com}</li>
 * </ul>
 */
public record CalendarConfig(URI url, String user, String password, String name) {

	public static final String ENV_URL = "CALENDAR_URL";

	public static final String ENV_USER = "CALENDAR_USER";

	public static final String ENV_PASSWORD = "CALENDAR_PASSWORD";

	public static final String ENV_NAME = "CALENDAR_NAME";

	public static final String DEFAULT_URL = "https://caldav.icloud.com";

	/** @throws IllegalArgumentException if something is missing or invalid */
	public static CalendarConfig fromEnvironment(Map<String, String> env) {
		String user = blank(env.get(ENV_USER));
		if (user == null) {
			return new CalendarConfig(null, null, null, null);
		}
		String password = blank(env.get(ENV_PASSWORD));
		String name = blank(env.get(ENV_NAME));
		if (password == null || name == null) {
			throw new IllegalArgumentException(
					ENV_USER + " is set, so " + ENV_PASSWORD + " and " + ENV_NAME + " are needed too.");
		}
		String url = blank(env.get(ENV_URL));
		URI uri;
		try {
			uri = URI.create((url == null ? DEFAULT_URL : url).replaceAll("/+$", ""));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(ENV_URL + " is not a valid address: " + url);
		}
		if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme()) || uri.getHost() == null) {
			throw new IllegalArgumentException(ENV_URL + " must start with https:// and name a host.");
		}
		return new CalendarConfig(uri, user, password, name);
	}

	public boolean enabled() {
		return user != null;
	}

	@Override
	public String toString() {
		return enabled() ? "calendar '" + name + "' on " + url.getHost() : "calendar off";
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
