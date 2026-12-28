package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * The items of the last days: in memory for the search, and in one file per day
 * ({@code news/YYYY-MM-DD.json}, day of publication), so that a new item rewrites only its day.
 * An item is recognised by source and id, so it is stored once, however many feeds of the
 * source deliver it. Changes reach the files with {@link #save()}.
 */
final class NewsArchive {

	private static final Logger log = LoggerFactory.getLogger(NewsArchive.class);

	static final String DIRECTORY = "news";

	private static final Pattern DAY_FILE = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})\\.json");

	/** What happened to a delivered item. */
	enum Result {

		NEW, UPDATED, KNOWN

	}

	/** What to search for; {@code null} means any. {@code to} is exclusive. */
	record Query(Instant from, Instant to, String source, String section, String text) {
	}

	private record Key(String source, String id) {
	}

	private final Path directory;

	private final ZoneId zone;

	private final Map<Key, NewsItem> items = new HashMap<>();

	private final Set<LocalDate> changedDays = new HashSet<>();

	private boolean damaged;

	/** Loads the files. A file that cannot be read is set aside, so that it stops nothing. */
	NewsArchive(Path dataDir, ZoneId zone) {
		this.directory = dataDir.resolve(DIRECTORY);
		this.zone = zone;
		if (!Files.isDirectory(directory)) {
			return;
		}
		try (Stream<Path> files = Files.list(directory)) {
			for (Path file : files.filter(f -> DAY_FILE.matcher(f.getFileName().toString()).matches()).sorted().toList()) {
				load(file);
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot read " + directory + ": " + e.getMessage(), e);
		}
	}

	private void load(Path file) throws IOException {
		try {
			Object list = JsonFiles.read(file).get("items");
			List<NewsItem> loaded = new ArrayList<>();
			for (Object entry : (List<?>) list) {
				@SuppressWarnings("unchecked")
				Map<String, Object> m = (Map<String, Object>) entry;
				List<String> sections = ((List<?>) m.get("sections")).stream().map(String.class::cast).toList();
				String published = JsonFiles.string(m, "published", file);
				loaded.add(new NewsItem(Objects.requireNonNull(JsonFiles.string(m, "source", file)), sections,
						Objects.requireNonNull(JsonFiles.string(m, "id", file)), JsonFiles.string(m, "title", file),
						JsonFiles.string(m, "link", file), JsonFiles.string(m, "summary", file),
						published == null ? null : OffsetDateTime.parse(published),
						OffsetDateTime.parse(JsonFiles.string(m, "fetched", file))));
			}
			loaded.forEach(i -> items.put(new Key(i.source(), i.id()), i));
		}
		catch (IllegalStateException | ClassCastException | NullPointerException | DateTimeException e) {
			Path aside = file.resolveSibling(file.getFileName() + ".broken");
			Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
			damaged = true;
			log.error("News archive: {} is not readable and was renamed to {}: {}", file, aside.getFileName(),
					e.getMessage());
		}
	}

	/** Whether a file was set aside at the start; then the feeds have to be read in full once. */
	boolean damaged() {
		return damaged;
	}

	/**
	 * Adds a delivered item. If it is known, the section is noted and changed content replaces the old;
	 * the time of the first fetch stays.
	 */
	synchronized Result add(NewsFeed feed, FeedParser.Entry e, Instant fetched) {
		Key key = new Key(feed.source(), e.id());
		OffsetDateTime published = e.published() == null ? null : local(e.published());
		NewsItem old = items.get(key);
		if (old == null) {
			put(key, new NewsItem(feed.source(), List.of(feed.section()), e.id(), e.title(), e.link(), e.summary(),
					published, local(fetched)));
			return Result.NEW;
		}
		boolean sameTime = published == null || old.published() != null
				&& published.toInstant().equals(old.published().toInstant());
		boolean same = sameTime && Objects.equals(old.title(), e.title()) && Objects.equals(old.summary(), e.summary())
				&& Objects.equals(old.link(), e.link());
		if (!same) {
			put(key, new NewsItem(old.source(), old.sections(), old.id(), e.title(), e.link(), e.summary(),
					published == null ? old.published() : published, old.fetched()));
		}
		addSection(feed, e.id());
		return same ? Result.KNOWN : Result.UPDATED;
	}

	/** Notes that an item also appeared in this feed; nothing happens if the item is not stored. */
	synchronized void addSection(NewsFeed feed, String id) {
		Key key = new Key(feed.source(), id);
		NewsItem old = items.get(key);
		if (old != null && !old.sections().contains(feed.section())) {
			List<String> sections = new ArrayList<>(old.sections());
			sections.add(feed.section());
			put(key, new NewsItem(old.source(), sections, old.id(), old.title(), old.link(), old.summary(),
					old.published(), old.fetched()));
		}
	}

	private void put(Key key, NewsItem item) {
		NewsItem old = items.put(key, item);
		if (old != null) {
			changedDays.add(day(old));
		}
		changedDays.add(day(item));
	}

	/** Deletes everything older than this time and returns how many items that were. */
	synchronized int deleteBefore(Instant limit) {
		List<Map.Entry<Key, NewsItem>> old = items.entrySet()
			.stream()
			.filter(e -> e.getValue().time().toInstant().isBefore(limit))
			.toList();
		old.forEach(e -> {
			changedDays.add(day(e.getValue()));
			items.remove(e.getKey());
		});
		return old.size();
	}

	/** Writes the changed days and deletes the files of days without items. */
	synchronized void save() {
		Map<LocalDate, List<NewsItem>> days = new HashMap<>();
		changedDays.forEach(d -> days.put(d, new ArrayList<>()));
		for (NewsItem i : items.values()) {
			List<NewsItem> day = days.get(day(i));
			if (day != null) {
				day.add(i);
			}
		}
		days.forEach((day, list) -> {
			Path file = directory.resolve(day + ".json");
			if (list.isEmpty()) {
				try {
					Files.deleteIfExists(file);
				}
				catch (IOException e) {
					throw new UncheckedIOException("Cannot delete " + file + ": " + e.getMessage(), e);
				}
			}
			else {
				list.sort(Comparator.comparing((NewsItem i) -> i.time().toInstant()).thenComparing(NewsItem::id));
				JsonFiles.write(file, Map.of("items", list.stream().map(NewsArchive::json).toList()));
			}
		});
		changedDays.clear();
	}

	private static Map<String, Object> json(NewsItem i) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("source", i.source());
		m.put("sections", i.sections());
		m.put("id", i.id());
		m.put("title", i.title());
		m.put("link", i.link());
		m.put("summary", i.summary());
		m.put("published", i.published() == null ? null : i.published().toString());
		m.put("fetched", i.fetched().toString());
		m.values().removeIf(Objects::isNull);
		return m;
	}

	/** All matching items, newest first. */
	synchronized List<NewsItem> find(Query q) {
		String text = q.text() == null ? null : q.text().toLowerCase(Locale.ROOT);
		return items.values()
			.stream()
			.filter(i -> q.from() == null || !i.time().toInstant().isBefore(q.from()))
			.filter(i -> q.to() == null || i.time().toInstant().isBefore(q.to()))
			.filter(i -> q.source() == null || i.source().equalsIgnoreCase(q.source()))
			.filter(i -> q.section() == null || i.sections().stream().anyMatch(q.section()::equalsIgnoreCase))
			.filter(i -> text == null || contains(i.title(), text) || contains(i.summary(), text))
			.sorted(Comparator.comparing((NewsItem i) -> i.time().toInstant())
				.reversed()
				.thenComparing(NewsItem::source)
				.thenComparing(NewsItem::id))
			.toList();
	}

	private static boolean contains(String text, String lowerCase) {
		return text != null && text.toLowerCase(Locale.ROOT).contains(lowerCase);
	}

	synchronized long count(NewsFeed feed) {
		return items.values()
			.stream()
			.filter(i -> i.source().equals(feed.source()) && i.sections().contains(feed.section()))
			.count();
	}

	synchronized int size() {
		return items.size();
	}

	private LocalDate day(NewsItem i) {
		return i.time().atZoneSameInstant(zone).toLocalDate();
	}

	private OffsetDateTime local(Instant t) {
		return t.atZone(zone).toOffsetDateTime();
	}

}
