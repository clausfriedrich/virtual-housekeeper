package de.clausfriedrich.virtualhousekeeper.calendar;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Further calendars of the same CalDAV account (e.g. iCloud) that the AI may use over MCP, apart
 * from the calendar that controls the housekeeper. They switch nothing. Read from environment
 * variables, each a list of calendar names separated by commas:
 * <ul>
 * <li>{@code CALENDAR_EXTRA_READ}: read only</li>
 * <li>{@code CALENDAR_EXTRA_WRITE}: read and write (create and change entries), no deleting</li>
 * <li>{@code CALENDAR_EXTRA_DELETE}: read, write and delete</li>
 * </ul>
 * They use the login of the controlling calendar ({@code CALENDAR_USER}, {@code CALENDAR_PASSWORD},
 * {@code CALENDAR_URL}).
 *
 * @param calendars the calendars by name, in the order of the variables
 */
public record ExtraCalendarConfig(Map<String, Access> calendars) {

	public static final String ENV_READ = "CALENDAR_EXTRA_READ";

	public static final String ENV_WRITE = "CALENDAR_EXTRA_WRITE";

	public static final String ENV_DELETE = "CALENDAR_EXTRA_DELETE";

	/** What the AI may do in a calendar. */
	public enum Access {

		/** Read only. */
		READ,
		/** Read, create and change, no deleting. */
		WRITE,
		/** Read, create, change and delete. */
		DELETE;

		public boolean mayWrite() {
			return this != READ;
		}

		public boolean mayDelete() {
			return this == DELETE;
		}

	}

	public ExtraCalendarConfig {
		calendars = Collections.unmodifiableMap(new LinkedHashMap<>(calendars));
	}

	/**
	 * @param base the controlling calendar, whose login the further calendars use
	 * @throws IllegalArgumentException if a name is given twice, names the controlling calendar or
	 *                                  the controlling calendar is not configured
	 */
	public static ExtraCalendarConfig fromEnvironment(Map<String, String> env, CalendarConfig base) {
		Map<String, Access> calendars = new LinkedHashMap<>();
		Map<String, String> seen = new LinkedHashMap<>();
		add(env, ENV_READ, Access.READ, calendars, seen);
		add(env, ENV_WRITE, Access.WRITE, calendars, seen);
		add(env, ENV_DELETE, Access.DELETE, calendars, seen);
		if (calendars.isEmpty()) {
			return new ExtraCalendarConfig(Map.of());
		}
		if (!base.enabled()) {
			throw new IllegalArgumentException(ENV_READ + ", " + ENV_WRITE + " and " + ENV_DELETE + " use the login of "
					+ "the calendar: set " + CalendarConfig.ENV_USER + ", " + CalendarConfig.ENV_PASSWORD + " and "
					+ CalendarConfig.ENV_NAME + " too.");
		}
		for (String name : calendars.keySet()) {
			if (name.equalsIgnoreCase(base.name())) {
				throw new IllegalArgumentException("'" + name + "' is the calendar that controls the housekeeper ("
						+ CalendarConfig.ENV_NAME + "); it cannot be one of the further calendars too.");
			}
		}
		return new ExtraCalendarConfig(calendars);
	}

	private static void add(Map<String, String> env, String variable, Access access, Map<String, Access> calendars,
			Map<String, String> seen) {
		String list = env.get(variable);
		if (list == null || list.isBlank()) {
			return;
		}
		for (String part : list.split(",")) {
			String name = part.strip();
			if (name.isEmpty()) {
				continue;
			}
			String key = name.toLowerCase(Locale.ROOT);
			String earlier = seen.putIfAbsent(key, variable);
			if (earlier != null) {
				throw new IllegalArgumentException("Calendar '" + name + "' is named twice (" + earlier
						+ (earlier.equals(variable) ? "" : " and " + variable) + "); give each calendar once.");
			}
			calendars.put(name, access);
		}
	}

	public boolean enabled() {
		return !calendars.isEmpty();
	}

	@Override
	public String toString() {
		return enabled() ? "further calendars " + calendars : "no further calendars";
	}

}
