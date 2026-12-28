package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The newsreader with a real database, but without network and with a clock of its own. */
class NewsServiceTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	/** 7:00 in Berlin. */
	private static final Instant START = Instant.parse("2026-12-28T06:00:00Z");

	private static final NewsFeed ALL = new NewsFeed("Tagesschau", "Alle", "https://a.example/all", true, false);

	private static final NewsFeed INLAND = new NewsFeed("Tagesschau", "Inland", "https://a.example/inland", true, true);

	private static final NewsFeed OTHER = new NewsFeed("FAZ", "Politik", "https://b.example/politik", true, false);

	@TempDir
	Path dataDir;

	private Instant now = START;

	/** What the servers answer to feeds: the feed, an {@link IllegalStateException}, or nothing for HTTP 304. */
	private final Map<String, Object> web = new ConcurrentHashMap<>();

	/** Article pages; an unknown one gives HTTP 404. */
	private final Map<String, FeedClient.Page> pages = new ConcurrentHashMap<>();

	private final List<String> requestedPages = new ArrayList<>();

	private final Map<String, String> sentEtags = new ConcurrentHashMap<>();

	private NewsService service;

	private final Clock clock = new Clock() {

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	};

	@BeforeEach
	void setUp() {
		config(null, 365).save(dataDir);
		for (NewsFeed f : List.of(ALL, INLAND, OTHER)) {
			web.put(f.url(), rss());
		}
		service = open();
	}

	@AfterEach
	void close() {
		service.close();
	}

	private static NewsConfig config(Integer texts, Integer all) {
		return new NewsConfig(30, 5, LocalTime.of(3, 0), texts, all, List.of(ALL, INLAND, OTHER));
	}

	private NewsService open() {
		return new NewsService(dataDir, (url, etag, modified) -> {
			sentEtags.put(url, etag == null ? "-" : etag);
			Object answer = web.get(url);
			if (answer instanceof IllegalStateException e) {
				throw e;
			}
			return answer == null ? new FeedClient.Response(null, etag, modified)
					: new FeedClient.Response(answer.toString().getBytes(StandardCharsets.UTF_8), "\"1\"", null);
		}, null, clock, ZONE);
	}

	private void reopen() {
		service.close();
		service = open();
	}

	private FeedClient.Page fetchPage(URI uri) {
		requestedPages.add(uri.toString());
		return pages.getOrDefault(uri.toString(), answer(404, "", null));
	}

	/** The article fetcher on the same database, without real pauses. */
	private ArticleFetcher fetcher() {
		return new ArticleFetcher(new NewsDatabase(dataDir, ZONE), this::fetchPage, () -> Duration.ofSeconds(5), clock) {
			@Override
			void pause(Duration wait) {
			}
		};
	}

	private static FeedClient.Page answer(int status, String body, String location) {
		return new FeedClient.Page(status, body.getBytes(StandardCharsets.UTF_8), "utf-8", location, null);
	}

	private static FeedClient.Page article(String text) {
		return answer(200, "<article><p>" + text + " " + "Und so weiter. ".repeat(10) + "</p></article>", null);
	}

	private static String rss(String... items) {
		return "<rss version=\"2.0\"><channel>" + String.join("", items) + "</channel></rss>";
	}

	private static String item(String id, String title, Instant published) {
		return "<item><guid>" + id + "</guid><title>" + title + "</title><description>Text zu " + id + "</description><link>"
				+ "https://a.example/" + id + "</link>" + (published == null ? "" : "<pubDate>"
						+ DateTimeFormatter.RFC_1123_DATE_TIME.format(published.atOffset(ZoneOffset.UTC)) + "</pubDate>")
				+ "</item>";
	}

	private List<NewsItem> all() {
		return service.find(null, null, null, null, false, null, 1000).items();
	}

	private NewsItem only() {
		assertEquals(1, all().size());
		return service.get(all().getFirst().id());
	}

	private long hits(String text) {
		return service.find(null, null, null, null, false, text, 10).total();
	}

	@Test
	void anItemInSeveralFeedsOfASourceIsStoredOnce() {
		Instant t = START.minusSeconds(600);
		web.put(ALL.url(), rss(item("1", "Eins", t), item("2", "Zwei", t.minusSeconds(60))));
		web.put(INLAND.url(), rss(item("1", "Eins", t)));
		web.put(OTHER.url(), rss(item("1", "Eins", t)));
		assertEquals(new NewsService.Summary(3, 0, 3, 0, 1, 0), service.run());
		List<NewsItem> found = service.find(null, null, "tagesschau", null, false, null, 10).items();
		assertEquals(List.of("1", "2"), found.stream().map(NewsItem::guid).toList(), "newest first");
		assertEquals(List.of("Alle", "Inland"), found.getFirst().sections());
		assertEquals("2026-12-28T06:50+01:00", found.getFirst().published().toString());
		assertEquals("2026-12-28T07:00+01:00", found.getFirst().fetched().toString());
		assertTrue(found.getFirst().top(), "it was in the top feed too");
		assertFalse(found.getLast().top());
		assertEquals(1, service.find(null, null, null, null, true, null, 10).total(), "only top news");

		now = now.plusSeconds(1800);
		assertEquals(new NewsService.Summary(3, 0, 0, 0, 4, 0), service.run(), "nothing new");
		assertEquals(List.of(2L, 1L, 1L), service.feeds().stream().map(NewsService.FeedStatus::items).toList());
	}

	@Test
	void aChangedItemIsUpdatedAndItsPageFetchedAgain() {
		Instant t = START.minusSeconds(600);
		web.put(ALL.url(), rss(item("1", "Eins", t)));
		// Another wording in a second feed is no change, however often it comes
		web.put(INLAND.url(), rss(item("1", "Anders", t)));
		pages.put("https://a.example/1", article("Erste Fassung."));
		ArticleFetcher fetcher = fetcher();
		service.run();
		assertTrue(fetcher.fetchNext());
		assertTrue(only().text().startsWith("Erste Fassung."));
		now = now.plusSeconds(1800);
		assertEquals(0, service.run().updated());
		assertFalse(fetcher.fetchNext(), "nothing changed, nothing to fetch");

		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss(item("1", "Eins, neu", t)));
		pages.put("https://a.example/1", article("Zweite Fassung."));
		assertEquals(1, service.run().updated());
		assertTrue(only().text().startsWith("Erste Fassung."), "until the new one is there");
		assertTrue(fetcher.fetchNext());
		NewsItem i = only();
		assertEquals("Eins, neu", i.title());
		assertTrue(i.text().startsWith("Zweite Fassung."));
		assertEquals(now, i.modified().toInstant());
		assertEquals(START, i.fetched().toInstant(), "the first fetch");
		assertEquals(0, hits("erste"), "the search index follows");
		assertEquals(1, hits("zweite"));

		now = now.plusSeconds(1800);
		assertEquals(0, service.run().updated());
		pages.clear();
		web.put(ALL.url(), rss(item("1", "Eins, neuer", t)));
		service.run();
		assertTrue(fetcher.fetchNext());
		assertEquals(TextStatus.COMPLETE, only().textStatus(), "a failure does not take the text away");
		assertEquals("HTTP 404", only().textError());
	}

	@Test
	void failedArticlesAreTriedAgainThreeTimes() {
		web.put(ALL.url(), rss(item("1", "Eins", START)));
		service.run();
		ArticleFetcher fetcher = fetcher();
		assertTrue(fetcher.fetchNext());
		assertEquals(TextStatus.ERROR, only().textStatus());
		for (Duration wait : ArticleFetcher.RETRIES) {
			now = now.plus(wait).minusSeconds(1);
			assertFalse(fetcher.fetchNext(), "too early");
			now = now.plusSeconds(1);
			assertTrue(fetcher.fetchNext());
		}
		now = now.plus(Duration.ofDays(30));
		assertFalse(fetcher.fetchNext(), "given up");
		assertEquals(Map.of(TextStatus.ERROR, 4), fetcher.takeCounts());
		assertEquals(Map.of("Tagesschau", Map.of(TextStatus.ERROR, 1L)), service.textCounts());
	}

	@Test
	void pausesBetweenTwoArticlesOfASource() {
		web.put(ALL.url(), rss(item("1", "Eins", START), item("2", "Zwei", START.minusSeconds(1))));
		web.put(OTHER.url(), rss(item("3", "Drei", START.minusSeconds(2))));
		service.run();
		ArticleFetcher fetcher = fetcher();
		assertTrue(fetcher.fetchNext());
		assertTrue(fetcher.fetchNext(), "another source does not have to wait");
		assertFalse(fetcher.fetchNext());
		now = now.plusSeconds(5);
		assertTrue(fetcher.fetchNext());
		assertEquals(List.of("https://a.example/robots.txt", "https://a.example/1", "https://a.example/3",
				"https://a.example/2"), requestedPages, "newest first, robots.txt once");
	}

	@Test
	void respectsRobotsTxtAlsoAfterARedirect() {
		web.put(ALL.url(), rss(item("1", "Eins", START), item("geheim", "Zwei", START.minusSeconds(1))));
		pages.put("https://a.example/robots.txt", answer(200, "User-agent: *\nDisallow: /geheim\nCrawl-delay: 60", null));
		pages.put("https://a.example/1", answer(302, "", "https://c.example/x"));
		pages.put("https://c.example/robots.txt", answer(200, "User-agent: *\nDisallow: /", null));
		service.run();
		ArticleFetcher fetcher = fetcher();
		fetcher.fetchNext();
		now = now.plusSeconds(5);
		fetcher.fetchNext();
		assertEquals(Map.of("Tagesschau", Map.of(TextStatus.NOT_ALLOWED, 2L)), service.textCounts());
		assertFalse(requestedPages.contains("https://a.example/geheim"));
		assertFalse(requestedPages.contains("https://c.example/x"));
		now = now.plus(Duration.ofDays(2));
		assertFalse(fetcher.fetchNext(), "not tried again");
	}

	@Test
	void waitsIfTheServerAsksTo() {
		web.put(ALL.url(), rss(item("1", "Eins", START)));
		pages.put("https://a.example/1", new FeedClient.Page(429, new byte[0], null, null, "7200"));
		service.run();
		ArticleFetcher fetcher = fetcher();
		assertTrue(fetcher.fetchNext());
		assertEquals(TextStatus.PENDING, only().textStatus());
		now = now.plusSeconds(7199);
		assertFalse(fetcher.fetchNext());
		now = now.plusSeconds(1);
		assertTrue(fetcher.fetchNext());
	}

	@Test
	void theCleanupDeletesTextsAndItemsSeparately() {
		Random random = new Random(1);
		List<String> items = new ArrayList<>();
		for (int i = 0; i < 40; i++) {
			items.add(item("a" + i, "Titel" + i, START.minus(Duration.ofDays(i))));
			StringBuilder text = new StringBuilder("Fassung" + i);
			for (int w = 0; w < 1000; w++) {
				text.append(' ').append(Long.toString(random.nextLong(), 36));
			}
			pages.put("https://a.example/a" + i, article(text.toString()));
		}
		web.put(ALL.url(), rss(items.toArray(String[]::new)));
		service.run();
		ArticleFetcher fetcher = fetcher();
		while (fetcher.fetchNext()) {
			now = now.plusSeconds(5);
		}
		now = START;
		assertEquals(new NewsService.CleanupPreview(0, 0), service.cleanupPreview(), "nothing is older than a year");
		assertNull(service.lastCleanup());

		service.save(config(10, null));
		assertEquals(new NewsService.CleanupPreview(29, 0), service.cleanupPreview(), "older than 10 days");
		long before = service.databaseBytes();
		cleanUp();
		NewsService.CleanupResult last = service.lastCleanup();
		assertEquals(29, last.texts());
		assertEquals(0, last.items());
		assertTrue(last.freedBytes() > before / 2, before + " " + last);
		assertEquals(40, service.size());
		assertEquals(1, hits("fassung10"), "exactly 10 days");
		assertEquals(0, hits("fassung11"));
		assertEquals(1, hits("titel11"), "title and summary stay");
		NewsItem old = service.get(service.find(null, null, null, null, false, "titel11", 1).items().getFirst().id());
		assertEquals(TextStatus.DELETED, old.textStatus());
		assertNull(old.text());

		service.save(config(5, 20));
		assertEquals(new NewsService.CleanupPreview(5, 19), service.cleanupPreview(), "texts only of items that stay");
		cleanUp();
		assertEquals(new NewsService.CleanupPreview(0, 0), service.cleanupPreview());
		assertEquals(21, service.size());
		assertEquals(0, hits("titel21"));

		service.run();
		assertEquals(21, service.size(), "still delivered, but too old");
	}

	private void cleanUp() {
		service.requestCleanup();
		assertTrue(service.cleaning());
		service.tick();
		assertFalse(service.cleaning());
	}

	@Test
	void theCleanupRunsAtNight() {
		web.put(ALL.url(), rss(item("1", "Eins", START.minus(Duration.ofDays(364)).minusSeconds(3600)), item("2", "Zwei", null)));
		service.tick();
		now = Instant.parse("2026-12-29T01:59:59Z");
		service.tick();
		assertNull(service.lastCleanup());
		now = Instant.parse("2026-12-29T02:00:00Z");
		service.tick();
		assertEquals(now, service.lastCleanup().at(), "3:00 in Berlin");
		now = Instant.parse("2026-12-30T02:00:00Z");
		service.tick();
		assertEquals(1, service.lastCleanup().items());
		now = START.plus(Duration.ofDays(366));
		service.tick();
		assertEquals(0, service.size(), "without a time the first fetch counts");
		assertEquals(0, service.run().added(), "still delivered, but not new again");
		reopen();
		assertEquals(0, service.run().added(), "also after a restart");
	}

	@Test
	void survivesARestart() throws Exception {
		web.put(ALL.url(), rss(item("1", "Eins", START), item("2", "Zwei", null)));
		service.run();
		List<NewsItem> before = all();
		web.remove(ALL.url());
		reopen();
		assertEquals(before, all());
		assertEquals(1, service.run().unchanged());
		assertEquals("\"1\"", sentEtags.get(ALL.url()));

		service.close();
		try (var c = DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("news/news.db"));
				var s = c.createStatement()) {
			assertEquals(1, s.executeQuery("PRAGMA user_version").getInt(1));
			s.execute("PRAGMA user_version = 99");
		}
		assertThrows(IllegalStateException.class, this::open, "written by a later version");
		try (var c = DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve("news/news.db"));
				var s = c.createStatement()) {
			s.execute("PRAGMA user_version = 1");
		}
		service = open();
	}

	@Test
	void aFailingFeedDoesNotStopTheOthers() {
		web.put(ALL.url(), new IllegalStateException("HTTP 500"));
		web.put(INLAND.url(), "<html/>");
		web.put(OTHER.url(), rss(item("1", "Eins", START)));
		assertEquals(new NewsService.Summary(1, 0, 1, 0, 0, 2), service.run());
		NewsService.FeedStatus failed = service.feeds().getFirst();
		assertTrue(failed.failing());
		assertEquals("HTTP 500", failed.lastError());
		assertNull(failed.lastSuccess());
		assertTrue(service.feeds().get(1).lastError().startsWith("not a readable feed"));

		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss());
		service.run();
		assertFalse(service.feeds().getFirst().failing());
		assertEquals(now, service.feeds().getFirst().lastSuccess());
		assertEquals(START, service.feeds().getFirst().lastErrorAt(), "the last error stays visible");
	}

	@Test
	void searches() {
		web.put(ALL.url(), rss(item("1", "Ebola-Ausbruch im Kongo", START.minusSeconds(3600)),
				item("2", "Übung der Feuerwehr", START.minusSeconds(7200))));
		web.put(INLAND.url(), rss(item("2", "Übung der Feuerwehr", START.minusSeconds(7200))));
		pages.put("https://a.example/1", article("Die Weltgesundheitsorganisation warnt."));
		service.run();
		fetcher().fetchNext();
		assertEquals("2", service.find(null, null, null, "inland", false, null, 10).items().getFirst().guid());
		assertEquals(1, hits("übung"));
		assertEquals(1, hits("ubung feuer"), "all words, also as beginnings");
		assertEquals(0, hits("übung kongo"));
		assertEquals(2, hits("übung OR kongo"));
		assertEquals(1, hits("\"ebola ausbruch\""));
		assertEquals(0, hits("\"ausbruch ebola\""));
		assertEquals(1, hits("weltgesundheits"), "in the article text");
		assertEquals(2, hits("text"), "in the summary");
		assertEquals(0, hits("NOT * ) ' \" ("), "no syntax gets through");
		assertThrows(IllegalArgumentException.class, () -> hits("- *"));
		assertEquals(1, service.find(START.minusSeconds(3600), null, null, null, false, null, 10).total(), "inclusive");
		assertEquals(1, service.find(null, START.minusSeconds(3600), null, null, false, null, 10).total(), "exclusive");
		NewsService.Found limited = service.find(null, null, null, null, false, null, 1);
		assertEquals(2, limited.total());
		assertEquals("1", limited.items().getFirst().guid());
		assertNull(limited.items().getFirst().text(), "a search gives no texts");
	}

	@Test
	void noticesThatItemsMayBeMissing() {
		String[] first = new String[5];
		String[] later = new String[5];
		for (int i = 0; i < 5; i++) {
			first[i] = item("a" + i, "A", START.minusSeconds(60));
			later[i] = item("b" + i, "B", START.plusSeconds(60));
		}
		web.put(ALL.url(), rss(first));
		service.run();
		assertNull(service.feeds().getFirst().possibleGap(), "the first fetch says nothing");
		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss(later));
		service.run();
		assertEquals(now, service.feeds().getFirst().possibleGap());
	}

	@Test
	void runsAtTheIntervalAndAfterAChangeOfTheFeeds() {
		web.put(ALL.url(), rss(item("1", "Eins", START)));
		service.tick();
		web.put(ALL.url(), rss(item("1", "Eins", START), item("2", "Zwei", START)));
		now = START.plusSeconds(30 * 60 - 1);
		service.tick();
		assertEquals(1, service.size());
		now = START.plusSeconds(30 * 60);
		service.tick();
		assertEquals(2, service.size());

		// Now a top feed: read in full at once, although the feed itself has not changed
		service.save(service.config().withFeeds(List.of(new NewsFeed("Tagesschau", "Alle", ALL.url(), true, true),
				new NewsFeed("FAZ", "Politik", OTHER.url(), false, false))));
		sentEtags.clear();
		service.tick();
		assertEquals(Map.of(ALL.url(), "-"), sentEtags, "inactive and removed feeds are not fetched");
		assertEquals(2, service.find(null, null, null, null, true, null, 10).total());
		assertEquals(service.config(), NewsConfig.load(dataDir));
	}

	@Test
	void configuration() throws Exception {
		Path file = dataDir.resolve(NewsConfig.FILE);
		Files.delete(file);
		NewsConfig c = NewsConfig.load(dataDir);
		assertEquals(28, c.feeds().size(), "the feeds shipped with the housekeeper");
		assertEquals(4, c.feeds().stream().filter(NewsFeed::top).count());
		assertEquals(new NewsConfig(30, 5, LocalTime.of(3, 0), null, 365, c.feeds()), c);
		assertTrue(Files.exists(file));
		assertNotNull(c.feed("https://newsfeed.zeit.de/index"));
		NewsConfig never = config(null, null);
		never.save(dataDir);
		assertEquals(never, NewsConfig.load(dataDir), "never delete");
		Files.writeString(file, "{}");
		assertEquals(365, NewsConfig.load(dataDir).deleteAllAfterDays());

		LocalTime three = LocalTime.of(3, 0);
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(4, 5, three, null, 365, List.of()));
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(30, 0, three, null, 365, List.of()));
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(30, 5, three, 0, 365, List.of()));
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(30, 5, three, null, 365, List.of(ALL, ALL)));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed("A", "B", "file:///etc/passwd", true, false));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed("A", "B", "https://u:p@a.example/", true, false));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed(" ", "B", "https://a.example/", true, false));
		for (String wrong : List.of("{\"intervalMinutes\": 1}", "{\"cleanupTime\": \"3 Uhr\"}")) {
			Files.writeString(file, wrong);
			assertThrows(IllegalStateException.class, () -> NewsConfig.load(dataDir));
		}
	}

}
