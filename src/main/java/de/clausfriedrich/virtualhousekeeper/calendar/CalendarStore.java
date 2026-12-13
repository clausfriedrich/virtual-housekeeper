package de.clausfriedrich.virtualhousekeeper.calendar;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * {@value #SETTINGS_FILE}: the settings; {@value #STATE_FILE}: what the housekeeper already did,
 * so that a restart neither sets a day status a second time on the same day (a manual switch-off
 * stays until midnight) nor plans a day twice.
 */
final class CalendarStore {

	static final String SETTINGS_FILE = "calendar.json";

	static final String STATE_FILE = "calendar-state.json";

	/**
	 * @param dayStatusOn per day status name, the last day it was switched on
	 * @param plannedFor  the last day the planning at 18:00 handled
	 */
	record State(Map<String, LocalDate> dayStatusOn, LocalDate plannedFor) {
	}

	private final Path settingsFile;

	private final Path stateFile;

	CalendarStore(Path dataDir) {
		this.settingsFile = dataDir.resolve(SETTINGS_FILE);
		this.stateFile = dataDir.resolve(STATE_FILE);
	}

	CalendarSettings loadSettings() {
		Map<String, Object> root = JsonFiles.read(settingsFile);
		if (root == null) {
			return CalendarSettings.defaults();
		}
		Map<String, String> dayStatus = new LinkedHashMap<>();
		JsonFiles.object(root, "dayStatus", settingsFile).forEach((k, v) -> dayStatus.put(k, String.valueOf(v)));
		return new CalendarSettings(dayStatus, JsonFiles.string(root, "plannedName", settingsFile),
				JsonFiles.bool(root, "aiMayWrite", false, settingsFile));
	}

	void saveSettings(CalendarSettings s) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("dayStatus", s.dayStatus());
		root.put("plannedName", s.plannedName());
		root.put("aiMayWrite", s.aiMayWrite());
		JsonFiles.write(settingsFile, root);
	}

	State loadState() {
		Map<String, Object> root = JsonFiles.read(stateFile);
		if (root == null) {
			return new State(Map.of(), null);
		}
		Map<String, LocalDate> on = new LinkedHashMap<>();
		JsonFiles.object(root, "dayStatusOn", stateFile).forEach((k, v) -> on.put(k, LocalDate.parse(String.valueOf(v))));
		String planned = JsonFiles.string(root, "plannedFor", stateFile);
		return new State(on, planned == null ? null : LocalDate.parse(planned));
	}

	void saveState(State s) {
		Map<String, Object> root = new LinkedHashMap<>();
		Map<String, String> on = new LinkedHashMap<>();
		s.dayStatusOn().forEach((k, v) -> on.put(k, v.toString()));
		root.put("dayStatusOn", on);
		root.put("plannedFor", s.plannedFor() == null ? null : s.plannedFor().toString());
		JsonFiles.write(stateFile, root);
	}

}
