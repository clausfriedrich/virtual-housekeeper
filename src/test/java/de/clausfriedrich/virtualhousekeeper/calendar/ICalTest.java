package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

class ICalTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	@Test
	void readsTimedAllDayAndSkipsAlarms() {
		String text = """
				BEGIN:VCALENDAR\r
				VERSION:2.0\r
				BEGIN:VTIMEZONE\r
				TZID:Europe/Berlin\r
				END:VTIMEZONE\r
				BEGIN:VEVENT\r
				UID:A1\r
				DTSTART;TZID=Europe/Berlin:20261213T190000\r
				DTEND;TZID=Europe/Berlin:20261213T213000\r
				SUMMARY:TR: Erdgeschoss Wohnen\r
				DESCRIPTION:Geplant von KI\\, Test\\nZeile 2\r
				BEGIN:VALARM\r
				TRIGGER:-PT15M\r
				DESCRIPTION:Alarm\r
				END:VALARM\r
				END:VEVENT\r
				BEGIN:VEVENT\r
				UID:B2\r
				DTSTART;VALUE=DATE:20261220\r
				DTEND;VALUE=DATE:20261227\r
				SUMMARY:Urlaub\r
				END:VEVENT\r
				BEGIN:VEVENT\r
				UID:C3\r
				DTSTART:20261214T170000Z\r
				DURATION:PT1H\r
				RECURRENCE-ID:20261214T170000Z\r
				SUMMARY:Lang\r
				 er Titel\r
				END:VEVENT\r
				END:VCALENDAR\r
				""";
		List<CalendarEntry> list = ICal.parse(text, "/cal/a.ics", "\"e1\"", BERLIN);
		assertEquals(3, list.size());
		CalendarEntry a = list.get(0);
		assertEquals("TR: Erdgeschoss Wohnen", a.title());
		assertEquals("Geplant von KI, Test\nZeile 2", a.description());
		assertEquals(Instant.parse("2026-12-13T18:00:00Z"), a.start());
		assertEquals(Instant.parse("2026-12-13T20:30:00Z"), a.end());
		assertFalse(a.allDay());
		CalendarEntry b = list.get(1);
		assertTrue(b.allDay());
		assertEquals(LocalDate.of(2026, 12, 26), b.lastDay());
		assertTrue(b.covers(LocalDate.of(2026, 12, 20)));
		assertFalse(b.covers(LocalDate.of(2026, 12, 27)));
		CalendarEntry c = list.get(2);
		assertEquals("Langer Titel", c.title());
		assertEquals(Instant.parse("2026-12-14T18:00:00Z"), c.end());
		assertTrue(c.recurring());
	}

	@Test
	void writesWhatItReads() {
		CalendarEntry timed = CalendarEntry.timed("U1", "TR: Wohnen; Licht, an", "a\nb",
				Instant.parse("2026-12-13T18:00:00Z"), Instant.parse("2026-12-13T20:00:00Z"));
		CalendarEntry read = ICal.parse(ICal.write(timed, Instant.EPOCH, BERLIN), null, null, BERLIN).getFirst();
		assertEquals(timed, read);
		CalendarEntry allDay = CalendarEntry.allDay("U2", "Urlaub", "", LocalDate.of(2026, 12, 20),
				LocalDate.of(2026, 12, 26));
		assertEquals(allDay, ICal.parse(ICal.write(allDay, Instant.EPOCH, BERLIN), null, null, BERLIN).getFirst());
	}

	@Test
	void writesTimedEntriesInTheZone() {
		CalendarEntry timed = CalendarEntry.timed("U1", "TR: Wohnen", "", Instant.parse("2026-12-13T18:00:00Z"),
				Instant.parse("2026-12-13T20:00:00Z"));
		String text = ICal.write(timed, Instant.EPOCH, BERLIN);
		assertTrue(text.contains("DTSTART;TZID=Europe/Berlin:20261213T190000\r\n"), text);
		assertTrue(text.contains("DTEND;TZID=Europe/Berlin:20261213T210000\r\n"), text);
		assertTrue(text.contains("BEGIN:VTIMEZONE\r\nTZID:Europe/Berlin\r\nBEGIN:STANDARD\r\n"
				+ "DTSTART:20261025T030000\r\nTZOFFSETFROM:+0200\r\nTZOFFSETTO:+0100\r\nEND:STANDARD\r\n"
				+ "END:VTIMEZONE\r\n"), text);
		assertTrue(text.indexOf("END:VTIMEZONE") < text.indexOf("BEGIN:VEVENT"), text);
	}

	@Test
	void coversEveryOffsetChangeDuringTheEntry() {
		CalendarEntry timed = CalendarEntry.timed("U1", "Lang", "", Instant.parse("2026-03-28T12:00:00Z"),
				Instant.parse("2026-03-30T12:00:00Z"));
		String text = ICal.write(timed, Instant.EPOCH, BERLIN);
		assertTrue(text.contains("BEGIN:STANDARD\r\nDTSTART:20251026T030000\r\n"), text);
		assertTrue(text.contains("BEGIN:DAYLIGHT\r\nDTSTART:20260329T020000\r\nTZOFFSETFROM:+0100\r\n"
				+ "TZOFFSETTO:+0200\r\n"), text);
		assertTrue(text.contains("DTEND;TZID=Europe/Berlin:20260330T140000"), text);
		assertEquals(timed, ICal.parse(text, null, null, ZoneOffset.UTC).getFirst());
	}

	@Test
	void writesUtcForAZoneWithoutName() {
		CalendarEntry timed = CalendarEntry.timed("U1", "X", "", Instant.parse("2026-12-13T18:00:00Z"),
				Instant.parse("2026-12-13T20:00:00Z"));
		String text = ICal.write(timed, Instant.EPOCH, ZoneOffset.ofHours(1));
		assertTrue(text.contains("DTSTART:20261213T180000Z\r\n"), text);
		assertFalse(text.contains("VTIMEZONE"), text);
	}

	@Test
	void writesZonesWithoutChanges() {
		CalendarEntry timed = CalendarEntry.timed("U1", "X", "", Instant.parse("2026-12-13T18:00:00Z"),
				Instant.parse("2026-12-13T20:00:00Z"));
		String text = ICal.write(timed, Instant.EPOCH, ZoneId.of("UTC"));
		assertTrue(text.contains("BEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0000\r\n"
				+ "TZOFFSETTO:+0000\r\n"), text);
		assertTrue(text.contains("DTSTART;TZID=UTC:20261213T180000\r\n"), text);
	}

	@Test
	void writesOffsets() {
		assertEquals("-0330", ICal.offset(ZoneOffset.ofHoursMinutes(-3, -30)));
		assertEquals("+005328", ICal.offset(ZoneOffset.ofTotalSeconds(3208)));
	}

}
