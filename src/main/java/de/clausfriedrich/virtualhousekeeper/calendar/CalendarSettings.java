package de.clausfriedrich.virtualhousekeeper.calendar;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Settings of the calendar, stored in {@code calendar.json}.
 *
 * @param dayStatus   names of all-day entries and the boolean variable each sets for its days,
 *                    e.g. {@code Urlaub} → {@code presence.simulation}; names ignore upper and lower case
 * @param plannedName name of the all-day entry that marks a day as planned (by the AI or the
 *                    housekeeper), so the planning at 18:00 leaves it alone
 * @param aiMayWrite  whether the AI may create, change and delete entries over MCP
 */
public record CalendarSettings(Map<String, String> dayStatus, String plannedName, boolean aiMayWrite) {

	public static final String DEFAULT_PLANNED_NAME = "Geplant";

	public CalendarSettings {
		dayStatus = dayStatus == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(dayStatus));
		plannedName = plannedName == null || plannedName.isBlank() ? DEFAULT_PLANNED_NAME : plannedName.strip();
	}

	public static CalendarSettings defaults() {
		return new CalendarSettings(Map.of(), DEFAULT_PLANNED_NAME, false);
	}

	/** The variable of a day status name, ignoring upper and lower case, or {@code null}. */
	public String variableOf(String title) {
		for (Map.Entry<String, String> e : dayStatus.entrySet()) {
			if (e.getKey().equalsIgnoreCase(title.strip())) {
				return e.getValue();
			}
		}
		return null;
	}

	/** The day status as lines {@code Name = variable}. */
	public String dayStatusText() {
		return String.join("\n", dayStatus.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue()).toList());
	}

	/**
	 * Reads lines {@code Name = variable}; empty lines are skipped.
	 *
	 * @throws IllegalArgumentException for a line without {@code =} or a name used twice
	 */
	public static Map<String, String> parseDayStatus(String text) {
		Map<String, String> result = new LinkedHashMap<>();
		if (text == null) {
			return result;
		}
		for (String line : text.split("\\R")) {
			if (line.isBlank()) {
				continue;
			}
			int eq = line.indexOf('=');
			if (eq <= 0 || line.substring(eq + 1).isBlank()) {
				throw new IllegalArgumentException("Day status '" + line.strip() + "': write 'Name = variable'.");
			}
			String name = line.substring(0, eq).strip();
			if (name.toUpperCase(java.util.Locale.ROOT).startsWith("TR:")) {
				throw new IllegalArgumentException("Day status '" + name + "': names starting with TR: are triggers.");
			}
			for (String existing : List.copyOf(result.keySet())) {
				if (existing.equalsIgnoreCase(name)) {
					throw new IllegalArgumentException("Day status '" + name + "' is listed twice.");
				}
			}
			result.put(name, line.substring(eq + 1).strip());
		}
		return result;
	}

}
