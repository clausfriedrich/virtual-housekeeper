package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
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

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * Settings of the newsreader, stored in {@code news.json} in the data directory. The file is created
 * at the first start with the feeds from the resource {@value #DEFAULTS}.
 *
 * @param intervalMinutes time between two fetches of the feeds
 * @param pauseSeconds         pause between two article pages of the same source
 * @param cleanupTime          when the nightly cleanup runs
 * @param deleteTextsAfterDays when the texts of articles are deleted, {@code null} for never
 * @param deleteAllAfterDays   when items are deleted as a whole, {@code null} for never
 */
public record NewsConfig(int intervalMinutes, int pauseSeconds, LocalTime cleanupTime, Integer deleteTextsAfterDays,
		Integer deleteAllAfterDays, List<NewsFeed> feeds) {

	static final String FILE = "news.json";

	static final String DEFAULTS = "news-default.json";

	static final int MIN_INTERVAL = 5;

	static final int MAX_INTERVAL = 24 * 60;

	static final int MAX_PAUSE = 600;

	static final int MAX_DAYS = 36_500;

	private static final int DEFAULT_INTERVAL = 30;

	private static final int DEFAULT_PAUSE = 5;

	private static final String DEFAULT_CLEANUP = "03:00";

	private static final int DEFAULT_DELETE_ALL = 365;

	private static final int FORMAT_VERSION = 1;

	/** @throws IllegalArgumentException if a number is out of range or a feed is named twice */
	public NewsConfig {
		if (intervalMinutes < MIN_INTERVAL || intervalMinutes > MAX_INTERVAL) {
			throw new IllegalArgumentException(
					"The interval must be " + MIN_INTERVAL + " to " + MAX_INTERVAL + " minutes.");
		}
		if (pauseSeconds < 1 || pauseSeconds > MAX_PAUSE) {
			throw new IllegalArgumentException("The pause must be 1 to " + MAX_PAUSE + " seconds.");
		}
		checkDays(deleteTextsAfterDays);
		checkDays(deleteAllAfterDays);
		feeds = List.copyOf(feeds);
		Set<String> addresses = new HashSet<>();
		Set<String> names = new HashSet<>();
		for (NewsFeed f : feeds) {
			if (!addresses.add(f.url())) {
				throw new IllegalArgumentException("The address " + f.url() + " is used twice.");
			}
			if (!names.add(f.label().toLowerCase(Locale.ROOT))) {
				throw new IllegalArgumentException("The feed '" + f.label() + "' exists twice.");
			}
		}
	}

	private static void checkDays(Integer days) {
		if (days != null && (days < 1 || days > MAX_DAYS)) {
			throw new IllegalArgumentException("The number of days must be 1 to " + MAX_DAYS + ".");
		}
	}

	/** The same settings with other feeds. */
	public NewsConfig withFeeds(List<NewsFeed> changed) {
		return new NewsConfig(intervalMinutes, pauseSeconds, cleanupTime, deleteTextsAfterDays, deleteAllAfterDays, changed);
	}

	/**
	 * Reads the settings; creates the file if there is none.
	 *
	 * @throws IllegalStateException if the file is not valid; it is then left untouched
	 */
	static NewsConfig load(Path dataDir) {
		Path file = dataDir.resolve(FILE);
		if (!Files.exists(file)) {
			try (InputStream in = NewsConfig.class.getClassLoader().getResourceAsStream(DEFAULTS)) {
				Files.createDirectories(dataDir);
				Files.write(file, in.readAllBytes());
			}
			catch (IOException e) {
				throw new UncheckedIOException("Cannot write " + file + ": " + e.getMessage(), e);
			}
		}
		Map<String, Object> root = JsonFiles.read(file);
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
		Integer interval = JsonFiles.integer(root, "intervalMinutes", file);
		Integer pause = JsonFiles.integer(root, "pauseSeconds", file);
		String cleanup = JsonFiles.string(root, "cleanupTime", file);
		if (!(root.getOrDefault("feeds", List.of()) instanceof List<?> list)) {
			throw new IllegalStateException(file + ": 'feeds' must be a JSON array.");
		}
		try {
			List<NewsFeed> feeds = new ArrayList<>();
			for (Object entry : list) {
				if (!(entry instanceof Map<?, ?>)) {
					throw new IllegalArgumentException("every entry of 'feeds' must be an object.");
				}
				@SuppressWarnings("unchecked")
				Map<String, Object> f = (Map<String, Object>) entry;
				feeds.add(new NewsFeed(JsonFiles.string(f, "source", file), JsonFiles.string(f, "section", file),
						JsonFiles.string(f, "url", file), JsonFiles.bool(f, "active", true, file),
						JsonFiles.bool(f, "top", false, file)));
			}
			return new NewsConfig(interval == null ? DEFAULT_INTERVAL : interval,
					pause == null ? DEFAULT_PAUSE : pause, LocalTime.parse(cleanup == null ? DEFAULT_CLEANUP : cleanup),
					JsonFiles.integer(root, "deleteTextsAfterDays", file),
					// A missing entry means the default, null means never
					root.containsKey("deleteAllAfterDays") ? JsonFiles.integer(root, "deleteAllAfterDays", file)
							: Integer.valueOf(DEFAULT_DELETE_ALL), feeds);
		}
		catch (DateTimeParseException e) {
			throw new IllegalStateException(file + ": 'cleanupTime' must be a time such as 03:00.", e);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(file + ": " + e.getMessage(), e);
		}
	}

	void save(Path dataDir) {
		List<Map<String, Object>> list = new ArrayList<>();
		for (NewsFeed f : feeds) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("source", f.source());
			m.put("section", f.section());
			m.put("url", f.url());
			m.put("active", f.active());
			m.put("top", f.top());
			list.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("intervalMinutes", intervalMinutes);
		root.put("pauseSeconds", pauseSeconds);
		root.put("cleanupTime", cleanupTime.toString());
		root.put("deleteTextsAfterDays", deleteTextsAfterDays);
		root.put("deleteAllAfterDays", deleteAllAfterDays);
		root.put("feeds", list);
		JsonFiles.write(dataDir.resolve(FILE), root);
	}

	/** The feed with this address, {@code null} if there is none. */
	public NewsFeed feed(String url) {
		return feeds.stream().filter(f -> f.url().equals(url)).findFirst().orElse(null);
	}

}
