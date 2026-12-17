package de.clausfriedrich.virtualhousekeeper.contacts;

import java.net.URI;
import java.util.Locale;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarConfig;

/**
 * Reading birthdays and anniversaries from the contacts (CardDAV, e.g. iCloud), read from
 * environment variables:
 * <ul>
 * <li>{@code CONTACTS_DATES}: {@code true} switches it on; off by default</li>
 * <li>{@code CONTACTS_URL}: CardDAV server, default {@code https://contacts.icloud.com}</li>
 * </ul>
 * It uses the login of the calendar ({@code CALENDAR_USER}, {@code CALENDAR_PASSWORD}).
 */
public record ContactsConfig(URI url, String user, String password) {

	public static final String ENV_ENABLED = "CONTACTS_DATES";

	public static final String ENV_URL = "CONTACTS_URL";

	public static final String DEFAULT_URL = "https://contacts.icloud.com";

	/**
	 * @param calendar the calendar, whose login the contacts use
	 * @throws IllegalArgumentException if the switch or the address is invalid, or the calendar
	 *                                  login is missing
	 */
	public static ContactsConfig fromEnvironment(Map<String, String> env, CalendarConfig calendar) {
		String enabled = blank(env.get(ENV_ENABLED));
		if (enabled == null || enabled.toLowerCase(Locale.ROOT).equals("false")) {
			return new ContactsConfig(null, null, null);
		}
		if (!enabled.toLowerCase(Locale.ROOT).equals("true")) {
			throw new IllegalArgumentException(ENV_ENABLED + " must be true or false, not '" + enabled + "'.");
		}
		if (!calendar.enabled()) {
			throw new IllegalArgumentException(ENV_ENABLED + " uses the login of the calendar: set "
					+ CalendarConfig.ENV_USER + ", " + CalendarConfig.ENV_PASSWORD + " and " + CalendarConfig.ENV_NAME
					+ " too.");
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
		return new ContactsConfig(uri, calendar.user(), calendar.password());
	}

	public boolean enabled() {
		return user != null;
	}

	@Override
	public String toString() {
		return enabled() ? "contact dates on " + url.getHost() : "contact dates off";
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
