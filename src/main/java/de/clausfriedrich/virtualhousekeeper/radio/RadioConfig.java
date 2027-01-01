package de.clausfriedrich.virtualhousekeeper.radio;

import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * Speakers, stations and the limits that nothing the housekeeper plays can exceed, stored in
 * {@code radio.json} in the data directory.
 *
 * @param quietFrom  begin of the quiet hours, {@code null} (like {@code quietTo}) for none
 * @param quietTo    end of the quiet hours; may lie on the next day
 * @param maxVolume  highest volume
 * @param maxMinutes longest time anything plays
 */
public record RadioConfig(List<Speaker> speakers, List<Station> stations, LocalTime quietFrom, LocalTime quietTo,
		int maxVolume, int maxMinutes) {

	static final String FILE = "radio.json";

	/** The longest a sleep timer of the speaker can be set, minus some reserve. */
	public static final int MAX_MINUTES = 12 * 60;

	private static final int FORMAT_VERSION = 1;

	static final RadioConfig DEFAULT = new RadioConfig(List.of(), List.of(), LocalTime.of(22, 30), LocalTime.of(6, 30),
			25, 120);

	/** @throws IllegalArgumentException with a message for the admin */
	public RadioConfig {
		speakers = List.copyOf(speakers);
		stations = List.copyOf(stations);
		if ((quietFrom == null) != (quietTo == null)) {
			throw new IllegalArgumentException("The quiet hours need a begin and an end, or leave both empty.");
		}
		if (quietFrom != null && quietFrom.equals(quietTo)) {
			throw new IllegalArgumentException("The quiet hours must not begin and end at the same time.");
		}
		if (maxVolume < 1 || maxVolume > 100) {
			throw new IllegalArgumentException("The highest volume must be 1 to 100.");
		}
		if (maxMinutes < 1 || maxMinutes > MAX_MINUTES) {
			throw new IllegalArgumentException("The longest time must be 1 to " + MAX_MINUTES + " minutes.");
		}
		Set<String> used = new HashSet<>();
		for (Speaker s : speakers) {
			unique(used, "id " + s.id(), "The speaker '" + s.room() + "' exists twice.");
			unique(used, "room " + s.room().toLowerCase(Locale.ROOT), "The room '" + s.room() + "' exists twice.");
			unique(used, "ip " + s.address(), "The IP address " + s.address() + " is used twice.");
		}
		used.clear();
		for (Station s : stations) {
			unique(used, "id " + s.id(), "The station '" + s.name() + "' exists twice.");
			unique(used, "name " + s.name().toLowerCase(Locale.ROOT), "The station '" + s.name() + "' exists twice.");
		}
	}

	private static void unique(Set<String> used, String key, String message) {
		if (!used.add(key)) {
			throw new IllegalArgumentException(message);
		}
	}

	public RadioConfig withSpeakers(List<Speaker> changed) {
		return new RadioConfig(changed, stations, quietFrom, quietTo, maxVolume, maxMinutes);
	}

	public RadioConfig withStations(List<Station> changed) {
		return new RadioConfig(speakers, changed, quietFrom, quietTo, maxVolume, maxMinutes);
	}

	/** Whether nothing may play at this time of day. */
	public boolean quietAt(LocalTime time) {
		if (quietFrom == null) {
			return false;
		}
		return quietFrom.isBefore(quietTo) ? !time.isBefore(quietFrom) && time.isBefore(quietTo)
				: !time.isBefore(quietFrom) || time.isBefore(quietTo);
	}

	/** The speaker with this id, {@code null} if there is none. */
	public Speaker speaker(String id) {
		return speakers.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
	}

	/** The station with this id, {@code null} if there is none. */
	public Station station(String id) {
		return stations.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
	}

	/** An id for a new entry, derived from its name and not yet taken. */
	public static String newId(String name, List<String> taken) {
		String base = Trigger.idFromName(name == null ? "" : name);
		String id = base;
		for (int i = 2; taken.contains(id); i++) {
			id = base + "-" + i;
		}
		return id;
	}

	/**
	 * Reads the settings, or returns the defaults if there is no file.
	 *
	 * @throws IllegalStateException if the file is not valid; it is then left untouched
	 */
	static RadioConfig load(Path dataDir) {
		Path file = dataDir.resolve(FILE);
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return DEFAULT;
		}
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
		try {
			List<Speaker> speakers = new ArrayList<>();
			for (Map<String, Object> m : objects(root, "speakers", file)) {
				speakers.add(new Speaker(JsonFiles.string(m, "id", file), JsonFiles.string(m, "room", file),
						JsonFiles.string(m, "address", file), number(m, "volume", 15, file),
						JsonFiles.bool(m, "aiMayControl", false, file)));
			}
			List<Station> stations = new ArrayList<>();
			for (Map<String, Object> m : objects(root, "stations", file)) {
				stations.add(new Station(JsonFiles.string(m, "id", file), JsonFiles.string(m, "name", file),
						JsonFiles.string(m, "url", file), JsonFiles.bool(m, "active", true, file)));
			}
			return new RadioConfig(speakers, stations, time(JsonFiles.string(root, "quietFrom", file)),
					time(JsonFiles.string(root, "quietTo", file)), number(root, "maxVolume", DEFAULT.maxVolume(), file),
					number(root, "maxMinutes", DEFAULT.maxMinutes(), file));
		}
		catch (DateTimeParseException | IllegalArgumentException e) {
			throw new IllegalStateException(file + ": " + e.getMessage(), e);
		}
	}

	void save(Path dataDir) {
		List<Map<String, Object>> speakerList = new ArrayList<>();
		for (Speaker s : speakers) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", s.id());
			m.put("room", s.room());
			m.put("address", s.address());
			m.put("volume", s.volume());
			m.put("aiMayControl", s.aiMayControl());
			speakerList.add(m);
		}
		List<Map<String, Object>> stationList = new ArrayList<>();
		for (Station s : stations) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", s.id());
			m.put("name", s.name());
			m.put("url", s.url());
			m.put("active", s.active());
			stationList.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("quietFrom", quietFrom == null ? null : quietFrom.toString());
		root.put("quietTo", quietTo == null ? null : quietTo.toString());
		root.put("maxVolume", maxVolume);
		root.put("maxMinutes", maxMinutes);
		root.put("speakers", speakerList);
		root.put("stations", stationList);
		JsonFiles.write(dataDir.resolve(FILE), root);
	}

	private static LocalTime time(String text) {
		return text == null ? null : LocalTime.parse(text);
	}

	private static int number(Map<String, Object> m, String name, int defaultValue, Path file) {
		Integer value = JsonFiles.integer(m, name, file);
		return value == null ? defaultValue : value;
	}

	/** The objects of an array, empty if it is missing. */
	@SuppressWarnings("unchecked")
	static List<Map<String, Object>> objects(Map<String, Object> root, String name, Path file) {
		if (!(root.getOrDefault(name, List.of()) instanceof List<?> list)) {
			throw new IllegalStateException(file + ": '" + name + "' must be a JSON array.");
		}
		List<Map<String, Object>> result = new ArrayList<>();
		for (Object entry : list) {
			if (!(entry instanceof Map<?, ?>)) {
				throw new IllegalStateException(file + ": every entry of '" + name + "' must be an object.");
			}
			result.add((Map<String, Object>) entry);
		}
		return result;
	}

}
