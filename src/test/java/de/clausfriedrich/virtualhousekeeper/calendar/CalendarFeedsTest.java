package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CalendarFeedsTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final String URL = "https://cal.example/secret-key.ics";

	@TempDir
	Path dataDir;

	/** 2027-01-07 12:00 in Berlin. */
	private Instant now = Instant.parse("2027-01-07T11:00:00Z");

	private String file = CalendarFeedsAccess.file("Restmüll", "2027-01-08").replace("END:VCALENDAR",
			"BEGIN:VEVENT\r\nUID:p\r\nSUMMARY:Papier\r\nDTSTART;VALUE=DATE:20270108\r\nEND:VEVENT\r\nBEGIN:VEVENT\r\n"
					+ "UID:t\r\nSUMMARY:Sperrmüll\r\nDTSTART;TZID=Europe/Berlin:20270109T070000\r\nEND:VEVENT\r\nEND:VCALENDAR");

	private String failure;

	private int fetches;

	private final List<String> sent = new ArrayList<>();

	private CalendarFeeds open() {
		Clock clock = new Clock() {
			@Override
			public ZoneId getZone() {
				return BERLIN;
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
		return CalendarFeedsAccess.open(dataDir, url -> {
			fetches++;
			if (failure != null) {
				throw new IllegalStateException(failure);
			}
			return file;
		}, (time, text) -> sent.add(text), clock, BERLIN);
	}

	private static CalendarFeed feed(String id, String name, boolean remind, int days) {
		return new CalendarFeed(id, name, URL, true, false, remind, days, LocalTime.of(18, 0));
	}

	private void at(String time) {
		now = Instant.parse(time);
	}

	@Test
	void remindsOnceOnTheEveningBeforeAlsoAfterARestart() {
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "Abfall", true, 1));
		feeds.tick();
		assertEquals(List.of(), sent);
		at("2027-01-07T17:00:10Z");
		feeds.tick();
		feeds.tick();
		assertEquals(List.of("Abfall morgen: Papier, Restmüll"), sent);
		open().tick();
		assertEquals(1, sent.size(), "a restart does not repeat it");
		at("2027-01-08T17:00:10Z");
		open().tick();
		assertEquals("Abfall morgen: 07:00 Sperrmüll", sent.get(1));
		at("2027-01-09T17:00:10Z");
		open().tick();
		assertEquals(2, sent.size(), "nothing to report");
	}

	@Test
	void theReminderFollowsWhenTheFeedCanBeReadAgain() {
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "Abfall", true, 1));
		failure = "HTTP 500";
		at("2027-01-07T17:30:00Z");
		feeds.tick();
		assertEquals(List.of(), sent);
		failure = null;
		at("2027-01-07T18:01:00Z");
		feeds.tick();
		assertEquals(1, sent.size());
	}

	@Test
	void aTimeThatHasPassedTodayCountsFromTomorrow() {
		at("2027-01-07T19:00:00Z");
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "Abfall", true, 1));
		feeds.tick();
		assertEquals(List.of(), sent);
		feeds.save(new CalendarFeed("a", "Abfall", URL, true, false, true, 1, LocalTime.of(21, 0)));
		at("2027-01-07T20:00:00Z");
		feeds.tick();
		assertEquals(1, sent.size(), "a later time today still counts");
	}

	@Test
	void otherDaysBeforeAndSwitchedOff() {
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "Aus", false, 1));
		feeds.save(feed("b", "Heute", true, 0));
		feeds.save(feed("c", "Zwei", true, 2));
		at("2027-01-07T17:00:00Z");
		feeds.tick();
		assertEquals(List.of("Zwei am Samstag, 9. Januar: 07:00 Sperrmüll"), sent);
		at("2027-01-08T17:00:00Z");
		feeds.tick();
		assertEquals("Heute heute: Papier, Restmüll", sent.get(1));
	}

	@Test
	void keepsTheEntriesWhenAFetchFailsAndHidesTheAddress() {
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "Abfall", false, 1));
		feeds.tick();
		feeds.tick();
		assertEquals(1, fetches);
		failure = "not reachable: " + URL;
		now = now.plus(CalendarFeeds.INTERVAL);
		feeds.tick();
		assertEquals("not reachable: address", feeds.state("a").error());
		assertEquals(3, feeds.state("a").entries().size());
		assertEquals(0, feeds.failingLong());
		now = now.plus(Duration.ofHours(25));
		feeds.tick();
		assertEquals(1, feeds.failingLong());
		assertEquals(3, fetches);
		failure = null;
		now = now.plus(CalendarFeeds.RETRY);
		feeds.tick();
		assertNull(feeds.state("a").error());
		assertEquals(0, feeds.failingLong());
	}

	@Test
	void savesReplacesAndDeletes() throws Exception {
		CalendarFeeds feeds = open();
		feeds.save(new CalendarFeed("a", " Abfall ", "webcal://cal.example/a.ics", true, true, true, 1, LocalTime.of(18, 30)));
		assertEquals("https://cal.example/a.ics", feeds.feed("a").url());
		assertEquals(feeds.feeds(), open().feeds());
		assertThrows(IllegalArgumentException.class, () -> feeds.save(feed("b", "abfall", false, 1)));
		feeds.tick();
		assertEquals(3, feeds.state("a").entries().size());
		feeds.save(feed("a", "Müll", false, 1));
		assertTrue(feeds.state("a").entries().isEmpty(), "another address");
		assertEquals(1, feeds.feeds().size());
		feeds.delete("a");
		assertTrue(open().feeds().isEmpty());
		assertFalse(Files.readString(dataDir.resolve(CalendarFeedStore.STATE_FILE)).contains("\"a\""));
	}

	@Test
	void refusesOtherAddresses() {
		for (String url : List.of("ftp://a.example/x", "file:///etc/passwd", "https://user:pw@a.example/x", "https://", "",
				"https://a b")) {
			assertThrows(IllegalArgumentException.class,
					() -> new CalendarFeed("a", "A", url, false, false, false, 1, LocalTime.NOON), url);
		}
	}

	@Test
	void entriesThatEndAtMidnightDoNotTouchTheNextDay() {
		file = "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:x\r\nSUMMARY:Abend\r\nDTSTART:20270107T190000Z\r\n"
				+ "DTEND:20270107T230000Z\r\nEND:VEVENT\r\nEND:VCALENDAR";
		CalendarFeeds feeds = open();
		feeds.save(feed("a", "A", false, 1));
		feeds.tick();
		LocalDate day = LocalDate.of(2027, 1, 7);
		assertEquals(1, feeds.entries(f -> true, day, day).size());
		assertEquals(0, feeds.entries(f -> true, day.plusDays(1), day.plusDays(1)).size());
	}

}
