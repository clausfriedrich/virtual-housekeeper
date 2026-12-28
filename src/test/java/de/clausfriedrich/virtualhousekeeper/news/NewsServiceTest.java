package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewsServiceTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	private static final Instant START = Instant.parse("2026-12-28T06:00:00Z");

	private static final NewsFeed ALL = new NewsFeed("Tagesschau", "Alle", "https://a.example/all", true);

	private static final NewsFeed INLAND = new NewsFeed("Tagesschau", "Inland", "https://a.example/inland", true);

	private static final NewsFeed OTHER = new NewsFeed("FAZ", "Politik", "https://b.example/politik", true);

	@TempDir
	Path dataDir;

	private Instant now = START;

	/** What the servers answer: a feed, an {@link IllegalStateException}, or nothing for HTTP 304. */
	private final Map<String, Object> web = new ConcurrentHashMap<>();

	/** The ETag sent with the last request, "-" for none. */
	private final Map<String, String> sentEtags = new ConcurrentHashMap<>();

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
		new NewsConfig(30, 7, List.of(ALL, INLAND, OTHER)).save(dataDir);
		web.put(ALL.url(), rss());
		web.put(INLAND.url(), rss());
		web.put(OTHER.url(), rss());
	}

	private NewsService service() {
		return new NewsService(dataDir, (url, etag, modified) -> {
			sentEtags.put(url, etag == null ? "-" : etag);
			Object answer = web.get(url);
			if (answer instanceof IllegalStateException e) {
				throw e;
			}
			return answer == null ? new FeedClient.Response(null, etag, modified)
					: new FeedClient.Response(answer.toString().getBytes(StandardCharsets.UTF_8), "\"1\"", null);
		}, clock, ZONE);
	}

	private static String rss(String... items) {
		return "<rss version=\"2.0\"><channel>" + String.join("", items) + "</channel></rss>";
	}

	private static String item(String id, String title, Instant published) {
		return "<item><guid>" + id + "</guid><title>" + title + "</title><description>Text zu " + id + "</description>"
				+ (published == null ? "" : "<pubDate>"
						+ DateTimeFormatter.RFC_1123_DATE_TIME.format(published.atOffset(ZoneOffset.UTC)) + "</pubDate>")
				+ "</item>";
	}

	private static List<NewsItem> all(NewsService s) {
		return s.find(null, null, null, null, null, 1000).items();
	}

	@Test
	void anItemInSeveralFeedsOfASourceIsStoredOnce() {
		Instant t = START.minusSeconds(600);
		web.put(ALL.url(), rss(item("1", "Eins", t), item("2", "Zwei", t.minusSeconds(60))));
		web.put(INLAND.url(), rss(item("1", "Eins", t)));
		web.put(OTHER.url(), rss(item("1", "Eins", t)));
		NewsService s = service();
		assertEquals(new NewsService.Summary(3, 0, 3, 0, 1, 0, 0), s.run());
		List<NewsItem> found = s.find(null, null, "tagesschau", null, null, 10).items();
		assertEquals(List.of("1", "2"), found.stream().map(NewsItem::id).toList(), "newest first");
		assertEquals(List.of("Alle", "Inland"), found.getFirst().sections());
		assertEquals("2026-12-28T06:50+01:00", found.getFirst().published().toString());
		assertEquals("2026-12-28T07:00+01:00", found.getFirst().fetched().toString());
		assertEquals(1, s.find(null, null, "FAZ", null, null, 10).total(), "another source is another item");

		now = now.plusSeconds(1800);
		assertEquals(new NewsService.Summary(3, 0, 0, 0, 4, 0, 0), s.run(), "nothing new");
		assertEquals(List.of(2L, 1L, 1L), s.feeds().stream().map(NewsService.FeedStatus::items).toList());
	}

	@Test
	void aChangedItemIsUpdated() {
		Instant t = START.minusSeconds(600);
		web.put(ALL.url(), rss(item("1", "Eins", t)));
		NewsService s = service();
		s.run();
		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss(item("1", "Eins, neu", t.plusSeconds(900))));
		// Another wording in a second feed must not turn the item back and forth
		web.put(INLAND.url(), rss(item("1", "Eins", t)));
		assertEquals(new NewsService.Summary(3, 0, 0, 1, 1, 0, 0), s.run());
		assertEquals(1, all(s).size());
		NewsItem i = all(s).getFirst();
		assertEquals("Eins, neu", i.title());
		assertEquals(List.of("Alle", "Inland"), i.sections());
		assertEquals(t.plusSeconds(900), i.published().toInstant());
		assertEquals(START, i.fetched().toInstant(), "the first fetch");
	}

	@Test
	void oldItemsAreDeletedAndDoNotComeBack() throws Exception {
		Instant old = START.minus(Duration.ofDays(6));
		web.put(ALL.url(), rss(item("alt", "Alt", old), item("neu", "Neu", START), item("ohne", "Ohne Zeit", null),
				item("uralt", "Uralt", START.minus(Duration.ofDays(8)))));
		NewsService s = service();
		assertEquals(3, s.run().added(), "older than 7 days is not stored");
		Path oldDay = dataDir.resolve("news/2026-12-22.json");
		assertTrue(Files.exists(oldDay));

		now = old.plus(Duration.ofDays(7));
		assertEquals(0, s.run().deleted(), "exactly 7 days");
		now = now.plusSeconds(1);
		assertEquals(1, s.run().deleted());
		assertFalse(Files.exists(oldDay), "the empty day is gone");

		now = START.plus(Duration.ofDays(7)).plusSeconds(1);
		assertEquals(2, s.run().deleted(),
				"without a time the first fetch counts");
		assertEquals(0, s.run().added(), "still delivered, but not new again");
		assertEquals(0, service().run().added(), "also after a restart");
	}

	@Test
	void survivesARestart() throws Exception {
		web.put(ALL.url(), rss(item("1", "Eins", START), item("2", "Zwei", null)));
		NewsService s = service();
		s.run();
		web.remove(ALL.url());
		NewsService again = service();
		assertEquals(all(s), all(again));
		NewsService.Summary summary = again.run();
		assertEquals(1, summary.unchanged());
		assertEquals("\"1\"", sentEtags.get(ALL.url()));
		assertEquals(2, again.size());
	}

	@Test
	void aDamagedDayIsSetAsideAndReadAgain() throws Exception {
		web.put(ALL.url(), rss(item("1", "Eins", START)));
		service().run();
		Path day = dataDir.resolve("news/2026-12-28.json");
		Files.writeString(day, "{ kaputt");
		NewsService s = service();
		assertEquals(0, s.size());
		assertTrue(Files.exists(day.resolveSibling("2026-12-28.json.broken")));
		s.run();
		assertEquals("-", sentEtags.get(ALL.url()), "read in full");
		assertEquals(1, s.size());
	}

	@Test
	void aFailingFeedDoesNotStopTheOthers() {
		web.put(ALL.url(), new IllegalStateException("HTTP 500"));
		web.put(INLAND.url(), "<html/>");
		web.put(OTHER.url(), rss(item("1", "Eins", START)));
		NewsService s = service();
		assertEquals(new NewsService.Summary(1, 0, 1, 0, 0, 0, 2), s.run());
		NewsService.FeedStatus failed = s.feeds().getFirst();
		assertTrue(failed.failing());
		assertEquals("HTTP 500", failed.lastError());
		assertNull(failed.lastSuccess());
		assertTrue(s.feeds().get(1).lastError().startsWith("not a readable feed"), s.feeds().get(1).lastError());

		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss());
		s.run();
		assertFalse(s.feeds().getFirst().failing());
		assertEquals(now, s.feeds().getFirst().lastSuccess());
		assertEquals(START, s.feeds().getFirst().lastErrorAt(), "the last error stays visible");
	}

	@Test
	void findsByPeriodSectionAndText() {
		web.put(ALL.url(), rss(item("1", "Bundestag stimmt ab", START.minusSeconds(3600)),
				item("2", "Übung der Feuerwehr", START.minusSeconds(7200))));
		web.put(INLAND.url(), rss(item("2", "Übung der Feuerwehr", START.minusSeconds(7200))));
		NewsService s = service();
		s.run();
		assertEquals("2", s.find(null, null, null, "inland", null, 10).items().getFirst().id());
		assertEquals("2", s.find(null, null, null, null, "übung", 10).items().getFirst().id());
		assertEquals(2, s.find(null, null, null, null, "text zu", 10).total(), "also in the summary");
		assertEquals(1, s.find(START.minusSeconds(3600), null, null, null, null, 10).total(), "from is inclusive");
		assertEquals(1, s.find(null, START.minusSeconds(3600), null, null, null, 10).total(), "to is exclusive");
		NewsService.Found limited = s.find(null, null, null, null, null, 1);
		assertEquals(2, limited.total());
		assertEquals("1", limited.items().getFirst().id());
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
		NewsService s = service();
		s.run();
		assertNull(s.feeds().getFirst().possibleGap(), "the first fetch says nothing");
		now = now.plusSeconds(1800);
		web.put(ALL.url(), rss(later));
		s.run();
		assertEquals(now, s.feeds().getFirst().possibleGap());
	}

	@Test
	void runsAtTheIntervalAndOnRequest() {
		web.put(ALL.url(), rss(item("1", "Eins", START)));
		NewsService s = service();
		s.tick();
		web.put(ALL.url(), rss(item("1", "Eins", START), item("2", "Zwei", START)));
		now = START.plusSeconds(30 * 60 - 1);
		s.tick();
		assertEquals(1, s.size());
		now = START.plusSeconds(30 * 60);
		s.tick();
		assertEquals(2, s.size());

		// A changed name: read in full at once, although the feed itself has not changed
		s.save(new NewsConfig(30, 7, List.of(new NewsFeed("ARD", "Alle", ALL.url(), true),
				new NewsFeed("FAZ", "Politik", OTHER.url(), false))));
		sentEtags.clear();
		s.tick();
		assertEquals(Map.of(ALL.url(), "-"), sentEtags, "inactive and removed feeds are not fetched");
		assertEquals(2, s.find(null, null, "ARD", null, null, 10).total());
		assertEquals(s.config(), NewsConfig.load(dataDir));
	}

	@Test
	void configuration() throws Exception {
		Files.delete(dataDir.resolve(NewsConfig.FILE));
		NewsConfig c = NewsConfig.load(dataDir);
		assertEquals(28, c.feeds().size(), "the feeds shipped with the housekeeper");
		assertEquals(30, c.intervalMinutes());
		assertEquals(7, c.retentionDays());
		assertTrue(Files.exists(dataDir.resolve(NewsConfig.FILE)));
		assertNotNull(c.feed("https://newsfeed.zeit.de/index"));

		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(4, 7, List.of()));
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(30, 0, List.of()));
		assertThrows(IllegalArgumentException.class, () -> new NewsConfig(30, 7, List.of(ALL, ALL)));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed("A", "B", "file:///etc/passwd", true));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed("A", "B", "https://u:p@a.example/", true));
		assertThrows(IllegalArgumentException.class, () -> new NewsFeed(" ", "B", "https://a.example/", true));
		Files.writeString(dataDir.resolve(NewsConfig.FILE), "{\"intervalMinutes\": 1}");
		assertThrows(IllegalStateException.class, () -> NewsConfig.load(dataDir));
	}

}
