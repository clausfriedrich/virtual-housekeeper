package de.clausfriedrich.virtualhousekeeper.news;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.news.NewsDatabase.FeedState;

/**
 * The newsreader: fetches the configured feeds at a fixed interval and puts new items into the
 * {@link NewsDatabase}. A second thread fetches the text of the articles ({@link ArticleFetcher}). Every night, and on
 * request, the {@link NewsCleanup} runs. The feed servers are asked in parallel, the feeds of one server one after the
 * other. A feed that fails is tried again at the next run and does not affect the others.
 */
public final class NewsService implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(NewsService.class);

	private static final Duration TICK = Duration.ofSeconds(5);

	private static final Duration ARTICLE_TICK = Duration.ofMillis(500);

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

	/** Items found, without their texts: the newest ones up to the limit, and how many match in all. */
	public record Found(long total, List<NewsItem> items) {
	}

	/** @param freedBytes by how much the database became smaller */
	public record CleanupResult(Instant at, long texts, long items, long freedBytes) {
	}

	/** What a cleanup would delete now: texts of items that stay, and whole items. */
	public record CleanupPreview(long texts, long items) {
	}

	/** Numbers of one run, for the log. */
	record Summary(int fetched, int unchanged, int added, int updated, int duplicates, int errors) {
	}

	/** @param error {@code null} if the fetch succeeded */
	private record Answer(FeedClient.Response response, String error) {
	}

	private final Path dataDir;

	private final Clock clock;

	private final FeedClient.Source source;

	private final ZoneId zone;

	private final NewsDatabase database;

	private final ArticleFetcher articles;

	private final NewsCleanup cleanup;

	private final Map<String, FeedState> states = new ConcurrentHashMap<>();

	private volatile NewsConfig config;

	private volatile boolean runRequested;

	private volatile boolean cleanupRequested;

	private volatile boolean cleaning;

	private Instant nextRun;

	private volatile Instant nextCleanup;

	private FeedClient client;

	private final List<ScheduledExecutorService> executors = new ArrayList<>();

	/**
	 * Loads the settings and opens the database.
	 *
	 * @param version of the housekeeper, for the User-Agent
	 * @throws IllegalStateException if {@code news.json} is not valid or the database cannot be opened
	 */
	public static NewsService open(Path dataDir, String version, Clock clock, ZoneId zone) {
		FeedClient client = new FeedClient(version);
		try {
			NewsService service = new NewsService(dataDir, client::fetch, client::fetchPage, clock, zone);
			service.client = client;
			return service;
		}
		catch (RuntimeException | LinkageError e) {
			client.close();
			throw e;
		}
	}

	NewsService(Path dataDir, FeedClient.Source source, FeedClient.Pages pages, Clock clock, ZoneId zone) {
		this.dataDir = dataDir;
		this.source = source;
		this.clock = clock;
		this.zone = zone;
		this.config = NewsConfig.load(dataDir);
		this.database = new NewsDatabase(dataDir, zone);
		this.articles = new ArticleFetcher(database, pages, () -> Duration.ofSeconds(config.pauseSeconds()), clock);
		this.cleanup = new NewsCleanup(database, clock);
		states.putAll(database.feedStates());
	}

	public synchronized void start() {
		schedule("news", this::tick, TICK);
		schedule("news-articles", this::fetchArticle, ARTICLE_TICK);
	}

	private void schedule(String name, Runnable task, Duration delay) {
		ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, name);
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(task, 0, delay.toMillis(), TimeUnit.MILLISECONDS);
		executors.add(executor);
	}

	@Override
	public synchronized void close() {
		executors.forEach(ScheduledExecutorService::shutdownNow);
		if (client != null) {
			client.close();
		}
		try {
			for (ScheduledExecutorService e : executors) {
				e.awaitTermination(5, TimeUnit.SECONDS);
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		executors.clear();
		database.close();
	}

	/** Runs what is due or was asked for: the feeds, the cleanup. In one thread only. */
	void tick() {
		Instant now = clock.instant();
		if (runRequested || nextRun == null || !now.isBefore(nextRun)) {
			runRequested = false;
			nextRun = now.plus(Duration.ofMinutes(config.intervalMinutes()));
			attempt("run", this::run);
		}
		if (nextCleanup == null) {
			nextCleanup = nextCleanup(now);
		}
		if (cleanupRequested || !now.isBefore(nextCleanup)) {
			nextCleanup = nextCleanup(now);
			cleaning = true;
			cleanupRequested = false;
			attempt("cleanup", () -> cleanup.run(config));
			cleaning = false;
		}
	}

	/** Fetches one article page if one is due. In one thread only. */
	void fetchArticle() {
		attempt("article", articles::fetchNext);
	}

	private static void attempt(String what, Runnable task) {
		try {
			task.run();
		}
		catch (RuntimeException e) {
			if (!Thread.currentThread().isInterrupted()) {
				log.error("News: {} failed: {}", what, e.getMessage(), e);
			}
		}
	}

	private Instant nextCleanup(Instant now) {
		ZonedDateTime next = now.atZone(zone).with(config.cleanupTime());
		return (next.toInstant().isAfter(now) ? next : next.plusDays(1).with(config.cleanupTime())).toInstant();
	}

	/** Fetches all active feeds once and stores new items. */
	Summary run() {
		NewsConfig c = config;
		List<NewsFeed> feeds = c.feeds().stream().filter(NewsFeed::active).toList();
		Map<String, Answer> answers = fetch(feeds);
		if (Thread.currentThread().isInterrupted()) {
			return null; // shutting down
		}
		Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
		Instant limit = cleanup.before(c.deleteAllAfterDays());
		Instant textLimit = cleanup.before(c.deleteTextsAfterDays());
		int unchanged = 0;
		int errors = 0;
		int[] results = new int[NewsDatabase.Result.values().length];
		Map<String, FeedState> after = new HashMap<>();
		for (NewsFeed feed : feeds) {
			FeedState before = states.getOrDefault(feed.url(), FeedState.NONE);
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
				after.put(feed.url(), new FeedState(before.etag(), before.lastModified(), before.lastSuccess(), error, now,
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
				List<FeedParser.Entry> wanted = new ArrayList<>();
				List<Instant> firstFetched = new ArrayList<>();
				for (FeedParser.Entry e : entries) {
					Instant fetched = now;
					if (e.published() == null) {
						fetched = before.undated().getOrDefault(e.id(), now);
						undated.put(e.id(), fetched);
					}
					Instant time = e.published() == null ? fetched : e.published();
					if (limit == null || !time.isBefore(limit)) {
						wanted.add(e);
						firstFetched.add(fetched);
					}
				}
				for (NewsDatabase.Result result : database.add(feed, wanted, firstFetched, now, textLimit)) {
					results[result.ordinal()]++;
				}
				if (mayMissItems(entries, before.lastSuccess())) {
					gap = now;
					log.debug("News: {} held only items newer than the last fetch, some may be missing.", feed.label());
				}
			}
			else {
				unchanged++;
			}
			after.put(feed.url(), new FeedState(answer.response().etag(), answer.response().lastModified(), now,
					before.lastError(), before.lastErrorAt(), false, gap, undated));
		}
		saveState(c, after);
		Summary s = new Summary(feeds.size() - errors, unchanged, results[NewsDatabase.Result.NEW.ordinal()],
				results[NewsDatabase.Result.UPDATED.ordinal()], results[NewsDatabase.Result.KNOWN.ordinal()], errors);
		Map<TextStatus, Integer> texts = articles.takeCounts();
		log.info("News: {} of {} feeds fetched ({} unchanged), {} new, {} updated, {} duplicates, {} errors. Articles since "
				+ "the last run: {} texts, {} behind a paywall, {} not allowed, {} errors.", s.fetched(), feeds.size(),
				s.unchanged(), s.added(), s.updated(), s.duplicates(), s.errors(), texts.getOrDefault(TextStatus.COMPLETE, 0),
				texts.getOrDefault(TextStatus.PAYWALL, 0), texts.getOrDefault(TextStatus.NOT_ALLOWED, 0),
				texts.getOrDefault(TextStatus.ERROR, 0));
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
		FeedState s = states.getOrDefault(feed.url(), FeedState.NONE);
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

	/** Saves new settings. If the feeds changed, they are fetched soon. */
	public synchronized void save(NewsConfig changed) {
		changed.save(dataDir);
		NewsConfig before = config;
		config = changed;
		nextCleanup = null;
		dropOutdated(before, changed);
		if (!before.feeds().equals(changed.feeds())) {
			requestRun();
		}
	}

	/**
	 * After a change of names or of the top mark a feed has to be read in full once, because "unchanged" would hide
	 * its items. The same goes for a longer retention. The state of removed feeds is dropped.
	 */
	private void dropOutdated(NewsConfig before, NewsConfig now) {
		states.keySet().removeIf(url -> now.feed(url) == null);
		states.replaceAll((url, s) -> {
			NewsFeed old = before.feed(url);
			NewsFeed feed = now.feed(url);
			boolean same = old != null && old.label().equals(feed.label()) && old.top() == feed.top()
					&& Objects.equals(before.deleteAllAfterDays(), now.deleteAllAfterDays());
			return same ? s : s.unconditional();
		});
	}

	/** Fetches all feeds within a few seconds. */
	public void requestRun() {
		runRequested = true;
	}

	/** All configured feeds with their state, in the configured order. */
	public List<FeedStatus> feeds() {
		Map<String, Long> counts = database.feedCounts();
		return config.feeds().stream().map(f -> {
			FeedState s = states.getOrDefault(f.url(), FeedState.NONE);
			return new FeedStatus(f, s.lastSuccess(), s.lastError(), s.lastErrorAt(), s.failing(), s.possibleGap(),
					counts.getOrDefault(f.source() + "\n" + f.section(), 0L));
		}).toList();
	}

	/** Number of items in the archive. */
	public long size() {
		return database.size();
	}

	/** Size of the database in bytes. */
	public long databaseBytes() {
		return database.bytes();
	}

	/** Number of items per source and state of their text. */
	public Map<String, Map<TextStatus, Long>> textCounts() {
		return database.textCounts();
	}

	/**
	 * Searches the archive; {@code null} means any.
	 *
	 * @param from inclusive
	 * @param to   exclusive
	 * @param text words for the full-text search, see {@link NewsDatabase#match}
	 * @throws IllegalArgumentException if the text contains no word
	 */
	public Found find(Instant from, Instant to, String source, String section, boolean topOnly, String text, int limit) {
		NewsDatabase.Found f = database.find(new NewsDatabase.Query(from, to, source, section, topOnly, text), limit);
		return new Found(f.total(), f.items());
	}

	/** An item with its text, {@code null} if there is none with this number. */
	public NewsItem get(long id) {
		return database.get(id);
	}

	/** Runs the cleanup within a few seconds. */
	public void requestCleanup() {
		cleanupRequested = true;
	}

	/** Whether a cleanup runs or was asked for. */
	public boolean cleaning() {
		return cleaning || cleanupRequested;
	}

	/** What a cleanup would delete now with the saved settings. */
	public CleanupPreview cleanupPreview() {
		NewsDatabase.Affected a = cleanup.preview(config);
		return new CleanupPreview(a.texts(), a.articles());
	}

	/** {@code null} if there was none yet. */
	public CleanupResult lastCleanup() {
		NewsCleanup.Result r = database.lastCleanup();
		return r == null ? null : new CleanupResult(r.at(), r.texts(), r.articles(), r.freedBytes());
	}

	/** @param used the settings of the run; they may have changed in the meantime */
	private synchronized void saveState(NewsConfig used, Map<String, FeedState> after) {
		states.putAll(after);
		dropOutdated(used, config);
		database.saveFeedStates(states);
	}

}
