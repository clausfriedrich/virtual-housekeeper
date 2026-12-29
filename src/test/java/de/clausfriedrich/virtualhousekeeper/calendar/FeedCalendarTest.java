package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

class FeedCalendarTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Reads January to April 2027; each entry as "start title". */
	private static List<String> read(String... events) {
		return result(events).entries().stream().map(e -> (e.allDay() ? e.firstDay() : e.start()) + " " + e.title()).toList();
	}

	private static FeedCalendar.Result result(String... events) {
		StringBuilder text = new StringBuilder("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n");
		for (String e : events) {
			text.append("BEGIN:VEVENT\r\n").append(e.replace("|", "\r\n")).append("\r\nEND:VEVENT\r\n");
		}
		return FeedCalendar.read(text + "END:VCALENDAR\r\n", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 4, 30), BERLIN);
	}

	@Test
	void singleEventsWithTheSameUidStaySeparate() {
		assertEquals(List.of("2027-01-08 Restmüll", "2027-01-15 Papier"), read(
				"UID:x|SUMMARY:Papier|DTSTART;VALUE=DATE:20270115|DTEND;VALUE=DATE:20270116",
				"UID:x|SUMMARY:Restmüll|DTSTART;VALUE=DATE:20270108",
				"UID:x|SUMMARY:Alt|DTSTART;VALUE=DATE:20261215"));
	}

	@Test
	void anEntryThatBeganEarlierIsKeptWhileItLasts() {
		assertEquals(List.of("2026-12-21 Ferien"),
				read("UID:f|SUMMARY:Ferien|DTSTART;VALUE=DATE:20261221|DTEND;VALUE=DATE:20270109"));
		assertEquals(List.of(), read("UID:f|SUMMARY:Ferien|DTSTART;VALUE=DATE:20261221|DTEND;VALUE=DATE:20270101"));
	}

	@Test
	void repeatsWithIntervalFromLongAgoWithExceptionAndMovedDate() {
		// Every four weeks on Friday since 2020-01-03: 2027-01-22, 02-19, 03-19, 04-16
		assertEquals(List.of("2027-01-22 Bio", "2027-02-20 Bio verschoben", "2027-04-16 Bio"), read(
				"UID:b|SUMMARY:Bio|DTSTART;VALUE=DATE:20200103|RRULE:FREQ=WEEKLY;INTERVAL=4;BYDAY=FR|EXDATE;VALUE=DATE:20270319",
				"UID:b|SUMMARY:Bio verschoben|RECURRENCE-ID;VALUE=DATE:20270219|DTSTART;VALUE=DATE:20270220"));
	}

	@Test
	void repeatsKeepTheirLocalTimeInSummer() {
		assertEquals(List.of("2027-03-22T18:00:00Z Chor", "2027-03-29T17:00:00Z Chor"), read(
				"UID:c|SUMMARY:Chor|DTSTART;TZID=Europe/Berlin:20270322T190000|DTEND;TZID=Europe/Berlin:20270322T200000"
						+ "|RRULE:FREQ=WEEKLY;UNTIL=20270329T170000Z"));
	}

	@Test
	void countUntilRdateAndCancelled() {
		assertEquals(List.of("2027-01-01 A", "2027-01-02 A", "2027-01-10 B", "2027-01-11 B", "2027-02-01 C",
				"2027-02-09 C"), read("UID:a|SUMMARY:A|DTSTART;VALUE=DATE:20261230|RRULE:FREQ=DAILY;COUNT=4",
						"UID:b|SUMMARY:B|DTSTART;VALUE=DATE:20270110|RRULE:FREQ=DAILY;UNTIL=20270111",
						"UID:c|SUMMARY:C|DTSTART;VALUE=DATE:20270201|RDATE;VALUE=DATE:20270209",
						"UID:d|SUMMARY:D|STATUS:CANCELLED|DTSTART;VALUE=DATE:20270110"));
	}

	@Test
	void yearlyAndLastWeekdayOfTheMonth() {
		assertEquals(List.of("2027-01-29 M", "2027-02-03 J", "2027-02-26 M", "2027-03-26 M", "2027-04-30 M"),
				read("UID:j|SUMMARY:J|DTSTART;VALUE=DATE:19850203|RRULE:FREQ=YEARLY",
						"UID:m|SUMMARY:M|DTSTART;VALUE=DATE:20200131|RRULE:FREQ=MONTHLY;BYDAY=-1FR"));
	}

	@Test
	void unreadableEventsAreCountedAndDoNotAffectTheOthers() {
		FeedCalendar.Result r = result("UID:a|SUMMARY:kaputt|DTSTART:morgen", "UID:b|SUMMARY:ohne Beginn",
				"UID:c|SUMMARY:Regel|DTSTART;VALUE=DATE:20270101|RRULE:FREQ=NIE",
				"UID:d|SUMMARY:jede Sekunde|DTSTART:19700101T000000Z|RRULE:FREQ=SECONDLY",
				"UID:e|SUMMARY:gut|DTSTART;VALUE=DATE:20270102");
		assertEquals(4, r.skipped());
		assertEquals(List.of("gut"), r.entries().stream().map(CalendarEntry::title).toList());
	}

	@Test
	void aWebPageIsNoCalendar() {
		assertThrows(CalendarException.class, () -> FeedCalendar.read("<!DOCTYPE html><html></html>",
				LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 2), BERLIN));
	}

	@Test
	void decodesUtf8WithMarkAndWindows1252() {
		assertEquals("Restmüll", FeedCalendar.decode("\uFEFFRestmüll".getBytes(StandardCharsets.UTF_8)));
		assertEquals("Restmüll", FeedCalendar.decode("Restmüll".getBytes(Charset.forName("windows-1252"))));
	}

}
