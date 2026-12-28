package de.clausfriedrich.virtualhousekeeper.news;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * The newsreader: fetches the configured feeds at a fixed interval, puts new items into the
 * {@link NewsArchive} and deletes those older than the retention. The servers are asked in parallel,
 * the feeds of one server one after the other. A feed that fails is tried again at the next run and
 * does not affect the others.
 * <p>
 * The state per feed (last success, last error, values for conditional requests) is kept in
 * {@code news/state.json}.
 */
public final class NewsService implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(NewsService.class);

	static final String STATE_FILE = "state.json";

	private static final Duration TICK = Duration.ofSeconds(5);

	/** From this number of items on, a feed with only new items may have dropped some in between. */
	private static final int GAP_MIN_ITEMS = 5;

	/**
	 * A feed as shown to the admin and the AI.
	 *
	 * @param lastSuccess {@code null} before the first successful fetch
	 * @param lastError   the last error, also if the feed works again; {@code null} if there was none
	 * @param failing     whether the last fetch failed
	 * @param possibleGap last time that the feed held only items newer than the fetch before, so that
	 *                    items may have come and gone in between; {@code null} if never
	 * @param items       items in the archive that appeared in this feed
	 */
	public record FeedStatus(NewsFeed feed, Instant lastSuccess, String lastError, Instant lastErrorAt,
			boolean failing, Instant possibleGap, long items) {
	}

	/** Items found: the newest ones up to the limit, and how many match in all. */
	public record Found(int total, List<NewsItem> items) {
	}

	/** Numbers of one run, for the log. */
	record Summary(int fetched, int unchanged, int added, int updated, int duplicates, int deleted, int errors) {
	}

	/**
	 * @param undated first fetch of the items without a time, as long as the feed delivers them; without
	 *                it they would come back as new after their deletion
	 */
	private record State(String etag, String lastModified, Instant lastSuccess, String lastError, Instant lastErrorAt,
			boolean failing, Instant possibleGap, Map<String, Instant> undated) {

		static final State NONE = new State(null, null, null, null, null, false, null, Map.of());

		State unconditional() {
			return new State(null, null, lastSuccess, lastError, lastErrorAt, failing, possibleGap, undated);
		}

	}

	/** @param error {@code null} if the fetch succeeded */
	private record Answer(FeedClient.Response response, String error) {
	}

	private final Path dataDir;

	private final Clock clock;

	private final FeedClient.Source source;

	private final NewsArchive archive;

	private final Map<String, State> states = new ConcurrentHashMap<>();

	private volatile NewsConfig config;

	private volatile boolean runRequested;

	private Instant nextRun;

	private FeedClient client;

	private ScheduledExecutorService executor;

	/**
	 * Loads settings, archive and state.
	 *
	 * @param version of the housekeeper, for the User-Agent
	 * @throws IllegalStateException if {@code news.json} is not valid
	 */
	public static NewsService open(Path dataDir, String version, Clock clock, ZoneId zone) {
		FeedClient client = new FeedClient(version);
		NewsService service = new NewsService(dataDir, client::fetch, clock, zone);
		service.client = client;
		return service;
	}

	NewsService(Path dataDir, FeedClient.Source source, Clock clock, ZoneId zone) {
		this.dataDir = dataDir;
		this.source = source;
		this.clock = clock;
		this.config = NewsConfig.load(dataDir);
		this.archive = new NewsArchive(dataDir, zone);
		loadState();
		if (archive.damaged()) {
			states.replaceAll((url, s) -> s.unconditional());
		}
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "news");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::tick, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public void close() {
		ScheduledExecutorService e;
		synchronized (this) {
			e = executor;
			executor = null;
		}
		if (e != null) {
			e.shutdownNow();
		}
		if (client != null) {
			client.close();
		}
	}

	/** Runs if it is time or was asked for. In one thread only. */
	void tick() {
		Instant now = clock.instant();
		if (!runRequested && nextRun != null && now.isBefore(nextRun)) {
			return;
		}
		runRequested = false;
		nextRun = now.plus(Duration.ofMinutes(config.intervalMinutes()));
		try {
			run();
		}
		catch (RuntimeException e) {
			log.error("News: run failed, next try at the next interval: {}", e.getMessage(), e);
		}
	}

	/** Fetches all active feeds once, stores new items, deletes old ones. */
	Summary run() {
		NewsConfig c = config;
		List<NewsFeed> feeds = c.feeds().stream().filter(NewsFeed::active).toList();
		Map<String, Answer> answers = fetch(feeds);
		if (Thread.currentThread().isInterrupted()) {
			return null; // shutting down
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		Instant limit = now.minus(Duration.ofDays(c.retentionDays()));
		int unchanged = 0;
		int errors = 0;
		int[] results = new int[NewsArchive.Result.values().length];
		// Sections of a source may word an item differently: within a run the first one counts.
		Set<List<String>> seen = new HashSet<>();
		Map<String, State> after = new HashMap<>();
		for (NewsFeed feed : feeds) {
			State before = states.getOrDefault(feed.url(), State.NONE);
			Answer answer = answers.get(feed.url());
			List<FeedParser.Entry> entries = List.of();
			String error = answer.error();
			boolean changed = error == null && answer.response().body() != null;
			if (changed) {
				try {
					entries = FeedParser.parse(answer.response().body());
				}
				catch (IllegalArgumentException e) {
					error = "not a readable feed: " + e.getMessage();
				}
			}
			if (error != null) {
				errors++;
				if (before.failing() && error.equals(before.lastError())) {
					log.debug("News: {} still not readable: {}", feed.label(), error);
				}
				else {
					log.warn("News: {} not readable: {}", feed.label(), error);
				}
				after.put(feed.url(), new State(before.etag(), before.lastModified(), before.lastSuccess(), error, now,
						true, before.possibleGap(), before.undated()));
				continue;
			}
			if (before.failing()) {
				log.info("News: {} readable again.", feed.label());
			}
			Map<String, Instant> undated = before.undated();
			Instant gap = before.possibleGap();
			if (changed) {
				undated = new HashMap<>();
				for (FeedParser.Entry e : entries) {
					Instant fetched = now;
					if (e.published() == null) {
						fetched = before.undated().getOrDefault(e.id(), now);
						undated.put(e.id(), fetched);
					}
					Instant time = e.published() == null ? fetched : e.published();
					if (time.isBefore(limit)) {
						continue;
					}
					if (seen.add(List.of(feed.source(), e.id()))) {
						results[archive.add(feed, e, fetched).ordinal()]++;
					}
					else {
						archive.addSection(feed, e.id());
						results[NewsArchive.Result.KNOWN.ordinal()]++;
					}
				}
				if (mayMissItems(entries, before.lastSuccess())) {
					gap = now;
					log.debug("News: {} held only items newer than the last fetch, some may be missing.", feed.label());
				}
			}
			else {
				unchanged++;
			}
			after.put(feed.url(), new State(answer.response().etag(), answer.response().lastModified(), now,
					before.lastError(), before.lastErrorAt(), false, gap, undated));
		}
		int deleted = archive.deleteBefore(limit);
		// First the items: a state saved without them would skip them as unchanged after a restart.
		archive.save();
		saveState(c, after);
		Summary s = new Summary(feeds.size() - errors, unchanged, results[NewsArchive.Result.NEW.ordinal()],
				results[NewsArchive.Result.UPDATED.ordinal()], results[NewsArchive.Result.KNOWN.ordinal()], deleted,
				errors);
		log.info("News: {} of {} feeds fetched ({} unchanged), {} new, {} updated, {} duplicates, {} deleted, {} errors.",
				s.fetched(), feeds.size(), s.unchanged(), s.added(), s.updated(), s.duplicates(), s.deleted(), s.errors());
		return s;
	}

	private static boolean mayMissItems(List<FeedParser.Entry> entries, Instant lastSuccess) {
		return lastSuccess != null && entries.size() >= GAP_MIN_ITEMS
				&& entries.stream().allMatch(e -> e.published() != null && e.published().isAfter(lastSuccess));
	}

	private Map<String, Answer> fetch(List<NewsFeed> feeds) {
		Map<String, List<NewsFeed>> servers = new LinkedHashMap<>();
		feeds.forEach(f -> servers.computeIfAbsent(URI.create(f.url()).getHost(), h -> new ArrayList<>()).add(f));
		Map<String, Answer> answers = new ConcurrentHashMap<>();
		// close() waits for all; every fetch ends by its own time limit
		try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
			servers.values().forEach(list -> threads.execute(() -> list.forEach(f -> answers.put(f.url(), fetch(f)))));
		}
		return answers;
	}

	private Answer fetch(NewsFeed feed) {
		State s = states.getOrDefault(feed.url(), State.NONE);
		try {
			return new Answer(source.fetch(feed.url(), s.etag(), s.lastModified()), null);
		}
		catch (RuntimeException e) {
			return new Answer(null, e instanceof IllegalStateException ? e.getMessage() : e.toString());
		}
	}

	public NewsConfig config() {
		return config;
	}

	/** Saves new settings and fetches the feeds soon. */
	public synchronized void save(NewsConfig changed) {
		changed.save(dataDir);
		NewsConfig before = config;
		config = changed;
		dropOutdated(before, changed);
		requestRun();
	}

	/**
	 * After a change of names or retention a feed has to be read in full once, because "unchanged" would
	 * hide its items from the archive. The state of removed feeds is dropped.
	 */
	private void dropOutdated(NewsConfig before, NewsConfig now) {
		states.keySet().removeIf(url -> now.feed(url) == null);
		states.replaceAll((url, s) -> {
			NewsFeed old = before.feed(url);
			boolean same = old != null && old.label().equals(now.feed(url).label())
					&& before.retentionDays() == now.retentionDays();
			return same ? s : s.unconditional();
		});
	}

	/** Fetches all feeds within a few seconds. */
	public void requestRun() {
		runRequested = true;
	}

	/** All configured feeds with their state, in the configured order. */
	public List<FeedStatus> feeds() {
		return config.feeds().stream().map(f -> {
			State s = states.getOrDefault(f.url(), State.NONE);
			return new FeedStatus(f, s.lastSuccess(), s.lastError(), s.lastErrorAt(), s.failing(), s.possibleGap(),
					archive.count(f));
		}).toList();
	}

	/** Number of items in the archive. */
	public int size() {
		return archive.size();
	}

	/**
	 * Searches the archive; {@code null} means any.
	 *
	 * @param from inclusive
	 * @param to   exclusive
	 * @param text part of title or summary, case-insensitive
	 */
	public Found find(Instant from, Instant to, String source, String section, String text, int limit) {
		List<NewsItem> all = archive.find(new NewsArchive.Query(from, to, source, section, text));
		return new Found(all.size(), all.subList(0, Math.min(limit, all.size())));
	}

	private void loadState() {
		Path file = stateFile();
		try {
			Map<String, Object> root = JsonFiles.read(file);
			if (root == null) {
				return;
			}
			for (String url : root.keySet()) {
				Map<String, Object> m = JsonFiles.object(root, url, file);
				Map<String, Instant> undated = new HashMap<>();
				Map<String, Object> times = JsonFiles.object(m, "undated", file);
				times.keySet().forEach(id -> undated.put(id, instant(times, id, file)));
				states.put(url, new State(JsonFiles.string(m, "etag", file), JsonFiles.string(m, "lastModified", file),
						instant(m, "lastSuccess", file), JsonFiles.string(m, "lastError", file),
						instant(m, "lastErrorAt", file), JsonFiles.bool(m, "failing", false, file),
						instant(m, "possibleGap", file), undated));
			}
		}
		catch (IllegalStateException | DateTimeException e) {
			// Only means that every feed is read in full once.
			states.clear();
			log.warn("News: state of the feeds not readable, starting without it: {}", e.getMessage());
		}
	}

	private static Instant instant(Map<String, Object> m, String name, Path file) {
		String s = JsonFiles.string(m, name, file);
		return s == null ? null : Instant.parse(s);
	}

	/** @param used the settings of the run; they may have changed in the meantime */
	private synchronized void saveState(NewsConfig used, Map<String, State> after) {
		states.putAll(after);
		dropOutdated(used, config);
		Map<String, Object> root = new LinkedHashMap<>();
		states.forEach((url, s) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("etag", s.etag());
			m.put("lastModified", s.lastModified());
			m.put("lastSuccess", text(s.lastSuccess()));
			m.put("lastError", s.lastError());
			m.put("lastErrorAt", text(s.lastErrorAt()));
			m.put("failing", s.failing());
			m.put("possibleGap", text(s.possibleGap()));
			Map<String, Object> undated = new LinkedHashMap<>();
			s.undated().forEach((id, t) -> undated.put(id, t.toString()));
			m.put("undated", undated.isEmpty() ? null : undated);
			m.values().removeIf(Objects::isNull);
			root.put(url, m);
		});
		JsonFiles.write(stateFile(), root);
	}

	private static String text(Instant t) {
		return t == null ? null : t.toString();
	}

	private Path stateFile() {
		return dataDir.resolve(NewsArchive.DIRECTORY).resolve(STATE_FILE);
	}

}
