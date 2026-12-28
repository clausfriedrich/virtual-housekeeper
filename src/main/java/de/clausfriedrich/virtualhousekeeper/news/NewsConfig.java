package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * @param retentionDays   how long an item stays in the archive after its publication
 */
public record NewsConfig(int intervalMinutes, int retentionDays, List<NewsFeed> feeds) {

	static final String FILE = "news.json";

	static final String DEFAULTS = "news-default.json";

	static final int MIN_INTERVAL = 5;

	static final int MAX_INTERVAL = 24 * 60;

	static final int MAX_RETENTION = 31;

	private static final int DEFAULT_INTERVAL = 30;

	private static final int DEFAULT_RETENTION = 7;

	private static final int FORMAT_VERSION = 1;

	/** @throws IllegalArgumentException if a number is out of range or a feed is named twice */
	public NewsConfig {
		if (intervalMinutes < MIN_INTERVAL || intervalMinutes > MAX_INTERVAL) {
			throw new IllegalArgumentException(
					"The interval must be " + MIN_INTERVAL + " to " + MAX_INTERVAL + " minutes.");
		}
		if (retentionDays < 1 || retentionDays > MAX_RETENTION) {
			throw new IllegalArgumentException("The archive must keep 1 to " + MAX_RETENTION + " days.");
		}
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
		Integer retention = JsonFiles.integer(root, "retentionDays", file);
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
						JsonFiles.string(f, "url", file), JsonFiles.bool(f, "active", true, file)));
			}
			return new NewsConfig(interval == null ? DEFAULT_INTERVAL : interval,
					retention == null ? DEFAULT_RETENTION : retention, feeds);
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
			list.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("intervalMinutes", intervalMinutes);
		root.put("retentionDays", retentionDays);
		root.put("feeds", list);
		JsonFiles.write(dataDir.resolve(FILE), root);
	}

	/** The feed with this address, {@code null} if there is none. */
	public NewsFeed feed(String url) {
		return feeds.stream().filter(f -> f.url().equals(url)).findFirst().orElse(null);
	}

}
