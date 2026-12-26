package de.clausfriedrich.virtualhousekeeper.presence;

import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Phone;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Sensor;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/** Reads and writes {@value #SETTINGS} (what the admin chose) and {@value #STATE} (what was detected). */
final class PresenceStore {

	static final String SETTINGS = "presence.json";

	static final String STATE = "presence-state.json";

	private static final int FORMAT = 1;

	/** What survives a restart: the result, the phones by variable key and the state of the sensors. */
	static final class State {

		Boolean result;

		String reason;

		Instant since;

		final Map<String, Boolean> phones = new LinkedHashMap<>();

		final DoorMotionLogic sensors = new DoorMotionLogic();

	}

	private final Path settingsFile;

	private final Path stateFile;

	private Map<String, Object> written;

	PresenceStore(Path dataDir) {
		this.settingsFile = dataDir.resolve(SETTINGS);
		this.stateFile = dataDir.resolve(STATE);
	}

	PresenceSettings loadSettings() {
		Map<String, Object> root = JsonFiles.read(settingsFile);
		if (root == null) {
			return PresenceSettings.DEFAULT;
		}
		PresenceSettings d = PresenceSettings.DEFAULT;
		List<Phone> phones = new ArrayList<>();
		for (Map<String, Object> p : objects(root, "phones", settingsFile)) {
			List<String> macs = new ArrayList<>();
			if (p.get("macs") instanceof List<?> list) {
				list.forEach(m -> macs.add(String.valueOf(m)));
			}
			phones.add(new Phone(JsonFiles.string(p, "name", settingsFile), JsonFiles.string(p, "variable", settingsFile),
					macs));
		}
		PresenceSettings s = new PresenceSettings(number(root, "intervalSeconds", d.intervalSeconds()),
				number(root, "phoneAwayMinutes", d.phoneAwayMinutes()), number(root, "quietMinutes", d.quietMinutes()),
				phones, sensors(root, "motion"), sensors(root, "doors"));
		try {
			s.validate();
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(settingsFile + ": " + e.getMessage(), e);
		}
		return s;
	}

	void saveSettings(PresenceSettings s) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT);
		root.put("intervalSeconds", s.intervalSeconds());
		root.put("phoneAwayMinutes", s.phoneAwayMinutes());
		root.put("quietMinutes", s.quietMinutes());
		root.put("phones", s.phones().stream().map(p -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("name", p.name());
			m.put("variable", p.variable());
			m.put("macs", p.macs());
			return m;
		}).toList());
		root.put("motion", sensors(s.motion()));
		root.put("doors", sensors(s.doors()));
		JsonFiles.write(settingsFile, root);
	}

	State loadState() {
		State state = new State();
		Map<String, Object> root = JsonFiles.read(stateFile);
		if (root == null) {
			return state;
		}
		state.result = bool(root, "atHome");
		state.reason = JsonFiles.string(root, "reason", stateFile);
		state.since = time(root.get("since"));
		JsonFiles.object(root, "phones", stateFile).forEach((k, v) -> {
			if (v instanceof Boolean b) {
				state.phones.put(k, b);
			}
		});
		Map<String, Object> s = JsonFiles.object(root, "sensors", stateFile);
		DoorMotionLogic logic = state.sensors;
		logic.somebody = bool(s, "somebody");
		logic.reason = JsonFiles.string(s, "reason", stateFile);
		logic.lastClosed = time(s.get("lastClosed"));
		logic.lastDoor = JsonFiles.string(s, "lastDoor", stateFile);
		logic.checking = JsonFiles.bool(s, "checking", false, stateFile) && logic.lastClosed != null;
		if (s.get("openDoors") instanceof List<?> open) {
			open.forEach(id -> logic.openDoors.add(((Number) id).longValue()));
		}
		times(s, "lastMotion", logic.lastMotion);
		times(s, "handled", logic.handled);
		return state;
	}

	/** Writes the state if it differs from what was written last. */
	void saveState(State state) {
		DoorMotionLogic logic = state.sensors;
		Map<String, Object> s = new LinkedHashMap<>();
		s.put("somebody", logic.somebody);
		s.put("reason", logic.reason);
		s.put("lastClosed", text(logic.lastClosed));
		s.put("lastDoor", logic.lastDoor);
		s.put("checking", logic.checking);
		s.put("openDoors", List.copyOf(logic.openDoors));
		s.put("lastMotion", texts(logic.lastMotion));
		s.put("handled", texts(logic.handled));
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT);
		root.put("atHome", state.result);
		root.put("reason", state.reason);
		root.put("since", text(state.since));
		root.put("phones", new LinkedHashMap<>(state.phones));
		root.put("sensors", s);
		if (!root.equals(written)) {
			JsonFiles.write(stateFile, root);
			written = root;
		}
	}

	private List<Sensor> sensors(Map<String, Object> root, String name) {
		List<Sensor> result = new ArrayList<>();
		for (Map<String, Object> s : objects(root, name, settingsFile)) {
			if (!(s.get("id") instanceof Number id)) {
				throw new IllegalStateException(settingsFile + ": every entry of '" + name + "' needs an id.");
			}
			result.add(new Sensor(id.longValue(), JsonFiles.string(s, "name", settingsFile)));
		}
		return result;
	}

	private static List<Map<String, Object>> sensors(List<Sensor> list) {
		return list.stream().map(s -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", s.id());
			m.put("name", s.name());
			return m;
		}).toList();
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> objects(Map<String, Object> root, String name, Path file) {
		Object value = root.get(name);
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list) || !list.stream().allMatch(Map.class::isInstance)) {
			throw new IllegalStateException(file + ": '" + name + "' must be a list of JSON objects.");
		}
		return (List<Map<String, Object>>) value;
	}

	private int number(Map<String, Object> root, String name, int fallback) {
		Integer value = JsonFiles.integer(root, name, settingsFile);
		return value == null ? fallback : value;
	}

	private static Boolean bool(Map<String, Object> root, String name) {
		return root.get(name) instanceof Boolean b ? b : null;
	}

	private static void times(Map<String, Object> root, String name, Map<Long, Instant> target) {
		if (root.get(name) instanceof Map<?, ?> map) {
			map.forEach((k, v) -> {
				Instant t = time(v);
				if (t != null) {
					target.put(Long.valueOf(String.valueOf(k)), t);
				}
			});
		}
	}

	private static Map<String, String> texts(Map<Long, Instant> times) {
		Map<String, String> result = new LinkedHashMap<>();
		times.forEach((id, t) -> result.put(Long.toString(id), t.toString()));
		return result;
	}

	private static String text(Instant t) {
		return t == null ? null : t.toString();
	}

	private static Instant time(Object value) {
		try {
			return value == null ? null : Instant.parse(String.valueOf(value));
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}

}
