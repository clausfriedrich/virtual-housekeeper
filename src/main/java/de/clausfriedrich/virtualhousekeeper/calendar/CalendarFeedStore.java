package de.clausfriedrich.virtualhousekeeper.calendar;

import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * {@value #FILE}: the feeds; {@value #STATE_FILE}: per feed the last day on which its reminder was
 * dealt with, so that a restart does not send it twice.
 */
final class CalendarFeedStore {

	static final String FILE = "calendar-feeds.json";

	static final String STATE_FILE = "calendar-feeds-state.json";

	private static final int FORMAT_VERSION = 1;

	private final Path file;

	private final Path stateFile;

	CalendarFeedStore(Path dataDir) {
		this.file = dataDir.resolve(FILE);
		this.stateFile = dataDir.resolve(STATE_FILE);
	}

	/** @throws IllegalStateException if the file is not valid; it is then left untouched */
	List<CalendarFeed> load() {
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return List.of();
		}
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
		if (!(root.getOrDefault("feeds", List.of()) instanceof List<?> list)) {
			throw new IllegalStateException(file + ": 'feeds' must be a JSON array.");
		}
		List<CalendarFeed> feeds = new ArrayList<>();
		try {
			for (Object entry : list) {
				if (!(entry instanceof Map<?, ?>)) {
					throw new IllegalArgumentException("every entry of 'feeds' must be an object.");
				}
				@SuppressWarnings("unchecked")
				Map<String, Object> f = (Map<String, Object>) entry;
				Integer days = JsonFiles.integer(f, "remindDaysBefore", file);
				String time = JsonFiles.string(f, "remindTime", file);
				feeds.add(new CalendarFeed(JsonFiles.string(f, "id", file), JsonFiles.string(f, "name", file),
						JsonFiles.string(f, "url", file), JsonFiles.bool(f, "onOverview", false, file),
						JsonFiles.bool(f, "aiMayRead", false, file), JsonFiles.bool(f, "remind", false, file),
						days == null ? 1 : days, time == null ? CalendarFeeds.DEFAULT_REMIND_TIME : LocalTime.parse(time)));
			}
		}
		catch (DateTimeParseException e) {
			throw new IllegalStateException(file + ": 'remindTime' must be a time such as 18:00.", e);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(file + ": " + e.getMessage(), e);
		}
		return feeds;
	}

	void save(List<CalendarFeed> feeds) {
		List<Map<String, Object>> list = new ArrayList<>();
		for (CalendarFeed f : feeds) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", f.id());
			m.put("name", f.name());
			m.put("url", f.url());
			m.put("onOverview", f.onOverview());
			m.put("aiMayRead", f.aiMayRead());
			m.put("remind", f.remind());
			m.put("remindDaysBefore", f.remindDaysBefore());
			m.put("remindTime", f.remindTime().toString());
			list.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("feeds", list);
		JsonFiles.write(file, root);
	}

	/** Id of the feed to the last day dealt with. */
	Map<String, LocalDate> loadReminded() {
		Map<String, LocalDate> result = new LinkedHashMap<>();
		Map<String, Object> root = JsonFiles.read(stateFile);
		if (root != null) {
			JsonFiles.object(root, "remindedOn", stateFile)
				.forEach((id, day) -> result.put(id, LocalDate.parse(String.valueOf(day))));
		}
		return result;
	}

	void saveReminded(Map<String, LocalDate> reminded) {
		Map<String, String> days = new LinkedHashMap<>();
		reminded.forEach((id, day) -> days.put(id, day.toString()));
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("remindedOn", days);
		JsonFiles.write(stateFile, root);
	}

}
