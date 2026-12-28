package de.clausfriedrich.virtualhousekeeper.news;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Fetches the pages of new and changed articles, one after the other, with a pause between two requests to the same
 * source. {@code robots.txt} is respected, also after a redirect. A failed page is tried again after
 * {@link #RETRIES}.
 */
class ArticleFetcher {

	private static final Logger log = LoggerFactory.getLogger(ArticleFetcher.class);

	/** Waiting times after the first, second and third failure; then it stays an error. */
	static final List<Duration> RETRIES = List.of(Duration.ofHours(1), Duration.ofHours(6), Duration.ofHours(24));

	private static final Duration ROBOTS_AGE = Duration.ofHours(24);

	private static final Duration MAX_CRAWL_DELAY = Duration.ofMinutes(5);

	private static final int MAX_REDIRECTS = 5;

	/** The server asks to come later; the articles of the source wait without using up an attempt. */
	private static final class TooManyRequests extends RuntimeException {

		private static final long serialVersionUID = 1L;

		private final transient Duration wait;

		TooManyRequests(Duration wait) {
			super("too many requests", null, false, false);
			this.wait = wait;
		}

	}

	private static final class NotAllowed extends RuntimeException {

		private static final long serialVersionUID = 1L;

		NotAllowed(String message) {
			super(message, null, false, false);
		}

	}

	private record CachedRules(RobotsRules rules, Instant readAt) {
	}

	private final NewsDatabase database;

	private final FeedClient.Pages pages;

	private final Supplier<Duration> pause;

	private final Clock clock;

	/** By scheme, host and port. */
	private final Map<String, CachedRules> robots = new HashMap<>();

	/** When the next request to a source is due. */
	private final Map<String, Instant> waiting = new HashMap<>();

	private final Map<TextStatus, Integer> counts = new EnumMap<>(TextStatus.class);

	/** @param pause between two requests to the same source */
	ArticleFetcher(NewsDatabase database, FeedClient.Pages pages, Supplier<Duration> pause, Clock clock) {
		this.database = database;
		this.pages = pages;
		this.pause = pause;
		this.clock = clock;
	}

	/**
	 * Fetches one article of a source whose pause is over. In one thread only.
	 *
	 * @return whether there was one
	 */
	boolean fetchNext() {
		Instant now = clock.instant();
		waiting.values().removeIf(t -> !t.isAfter(now));
		NewsDatabase.Job job = database.nextJob(now, waiting.keySet());
		if (job == null) {
			return false;
		}
		Duration wait = pause.get();
		try {
			URI uri = uri(job.link());
			FeedClient.Page page = page(uri, wait);
			if (Thread.currentThread().isInterrupted()) {
				return false;
			}
			ArticleExtractor.Article a = ArticleExtractor.extract(page.body(), page.charset(), job.link());
			if (a.status() == TextStatus.ERROR) {
				failed(job, "no article text found on the page");
			}
			else {
				database.saveText(job.id(), a.status(), a.text(), a.modified());
				count(a.status());
			}
			Duration asked = rules(uri, wait).crawlDelay();
			if (asked != null && asked.compareTo(wait) > 0) {
				wait = asked.compareTo(MAX_CRAWL_DELAY) > 0 ? MAX_CRAWL_DELAY : asked;
			}
		}
		catch (NotAllowed e) {
			database.saveFailure(job.id(), TextStatus.NOT_ALLOWED, e.getMessage(), null);
			count(TextStatus.NOT_ALLOWED);
		}
		catch (TooManyRequests e) {
			log.warn("News: {} asks to wait, next article in {} min.", job.source(), e.wait.toMinutes());
			wait = e.wait;
		}
		catch (IllegalStateException | IllegalArgumentException e) {
			if (Thread.currentThread().isInterrupted()) {
				return false; // shutting down, no failure of the page
			}
			failed(job, e.getMessage());
		}
		waiting.put(job.source(), clock.instant().plus(wait));
		return true;
	}

	/** Articles since the last call by result, for the log. */
	synchronized Map<TextStatus, Integer> takeCounts() {
		Map<TextStatus, Integer> result = new EnumMap<>(TextStatus.class);
		result.putAll(counts);
		counts.clear();
		return result;
	}

	private synchronized void count(TextStatus status) {
		counts.merge(status, 1, Integer::sum);
	}

	private void failed(NewsDatabase.Job job, String reason) {
		Instant retry = job.attempts() < RETRIES.size() ? clock.instant().plus(RETRIES.get(job.attempts())) : null;
		log.debug("News: article {} of {} not fetched: {}", job.link(), job.source(), reason);
		database.saveFailure(job.id(), TextStatus.ERROR, reason, retry);
		count(TextStatus.ERROR);
	}

	/** The page, after redirects. */
	private FeedClient.Page page(URI start, Duration wait) {
		URI uri = start;
		for (int i = 0; i <= MAX_REDIRECTS; i++) {
			if (!rules(uri, wait).allows(uri)) {
				throw new NotAllowed("robots.txt of " + uri.getHost() + " does not allow this page");
			}
			FeedClient.Page p = pages.fetch(uri);
			switch (p.status()) {
				case 200 -> {
					return p;
				}
				case 301, 302, 303, 307, 308 -> uri = target(uri, p);
				case 429 -> throw new TooManyRequests(retryAfter(p.retryAfter()));
				default -> throw new IllegalStateException("HTTP " + p.status());
			}
		}
		throw new IllegalStateException("too many redirects");
	}

	/** The rules of the site; read once a day. */
	private RobotsRules rules(URI uri, Duration wait) {
		URI root = uri.resolve("/robots.txt");
		CachedRules cached = robots.get(root.toString());
		if (cached != null && cached.readAt().plus(ROBOTS_AGE).isAfter(clock.instant())) {
			return cached.rules();
		}
		RobotsRules rules = readRobots(root);
		robots.put(root.toString(), new CachedRules(rules, clock.instant()));
		pause(wait); // robots.txt was a request too
		return rules;
	}

	/** As RFC 9309 says: no such file means no rules; a server error means that nothing is allowed for now. */
	private RobotsRules readRobots(URI root) {
		URI uri = root;
		for (int i = 0; i <= MAX_REDIRECTS; i++) {
			FeedClient.Page p = pages.fetch(uri);
			if (p.status() == 200) {
				return RobotsRules.parse(new String(p.body(), StandardCharsets.UTF_8));
			}
			if (p.status() == 429) {
				throw new TooManyRequests(retryAfter(p.retryAfter()));
			}
			if (p.status() >= 400 && p.status() < 500) {
				return RobotsRules.ALLOW_ALL;
			}
			if (p.location() == null) {
				throw new IllegalStateException("robots.txt not readable: HTTP " + p.status());
			}
			uri = target(uri, p);
		}
		return RobotsRules.ALLOW_ALL;
	}

	/** Overridden in tests. */
	void pause(Duration wait) {
		try {
			Thread.sleep(wait);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", e);
		}
	}

	private static URI target(URI from, FeedClient.Page p) {
		if (p.location() == null) {
			throw new IllegalStateException("HTTP " + p.status() + " without a target");
		}
		return from.resolve(uri(p.location()));
	}

	/** Without the part after {@code #}, which is not sent. */
	private static URI uri(String link) {
		int hash = link.indexOf('#');
		return URI.create((hash < 0 ? link : link.substring(0, hash)).strip().replace(" ", "%20"));
	}

	/** One hour, or longer if the server says so; at most a day. */
	private static Duration retryAfter(String header) {
		try {
			return Duration.ofSeconds(Math.clamp(header == null ? 0 : Long.parseLong(header.strip()), 3600, 86400));
		}
		catch (NumberFormatException e) {
			return Duration.ofHours(1);
		}
	}

}
