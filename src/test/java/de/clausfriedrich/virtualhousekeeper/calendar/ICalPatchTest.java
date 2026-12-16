package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Changing an entry someone else wrote keeps everything the housekeeper does not change. */
class ICalPatchTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final Instant NOW = Instant.parse("2026-12-16T07:30:00Z");

	private static final String FOREIGN = """
			BEGIN:VCALENDAR\r
			VERSION:2.0\r
			PRODID:-//Apple Inc.//iPhone OS 18//EN\r
			BEGIN:VEVENT\r
			UID:F1\r
			DTSTAMP:20261201T100000Z\r
			SEQUENCE:2\r
			DTSTART:20261218T150000Z\r
			DTEND:20261218T160000Z\r
			SUMMARY:Zahnarzt\r
			LOCATION:Hauptstraße 1\\, Leverkusen\r
			DESCRIPTION:Karte mitnehmen\r
			ATTENDEE;CN=Claus:mailto:claus@example.com\r
			X-APPLE-TRAVEL-ADVISORY-BEHAVIOR:AUTOMATIC\r
			BEGIN:VALARM\r
			TRIGGER:-PT30M\r
			ACTION:DISPLAY\r
			DESCRIPTION:Erinnerung\r
			END:VALARM\r
			END:VEVENT\r
			END:VCALENDAR\r
			""";

	@Test
	void changesTitleAndTimesAndKeepsTheRest() {
		CalendarEntry times = CalendarEntry.timed("F1", "x", "", Instant.parse("2026-12-18T16:00:00Z"),
				Instant.parse("2026-12-18T17:30:00Z"));
		String patched = ICal.patch(FOREIGN, "Zahnarzt Dr. Weber", null, times, NOW, BERLIN);

		assertTrue(patched.contains("LOCATION:Hauptstraße 1\\, Leverkusen\r\n"), patched);
		assertTrue(patched.contains("ATTENDEE;CN=Claus:mailto:claus@example.com\r\n"), patched);
		assertTrue(patched.contains("X-APPLE-TRAVEL-ADVISORY-BEHAVIOR:AUTOMATIC\r\n"), patched);
		assertTrue(patched.contains("BEGIN:VALARM\r\nTRIGGER:-PT30M\r\nACTION:DISPLAY\r\nDESCRIPTION:Erinnerung\r\n"
				+ "END:VALARM\r\n"), patched);
		assertTrue(patched.contains("DESCRIPTION:Karte mitnehmen\r\n"), patched);
		assertTrue(patched.contains("SUMMARY:Zahnarzt Dr. Weber\r\n"), patched);
		assertFalse(patched.contains("SUMMARY:Zahnarzt\r\n"), patched);
		assertTrue(patched.contains("DTSTART;TZID=Europe/Berlin:20261218T170000\r\n"), patched);
		assertTrue(patched.contains("DTEND;TZID=Europe/Berlin:20261218T183000\r\n"), patched);
		assertFalse(patched.contains("DTSTART:20261218T150000Z"), patched);
		assertTrue(patched.contains("SEQUENCE:3\r\n"), patched);
		assertFalse(patched.contains("SEQUENCE:2"), patched);
		assertTrue(patched.contains("DTSTAMP:20261216T073000Z\r\n"), patched);
		assertEquals(1, count(patched, "DTSTAMP:"));
		assertTrue(patched.contains("BEGIN:VTIMEZONE\r\nTZID:Europe/Berlin\r\n"), patched);
		assertTrue(patched.indexOf("BEGIN:VTIMEZONE") < patched.indexOf("BEGIN:VEVENT"), patched);

		List<CalendarEntry> read = ICal.parse(patched, "/cal/f1.ics", null, BERLIN);
		assertEquals(1, read.size());
		assertEquals("Zahnarzt Dr. Weber", read.getFirst().title());
		assertEquals("Karte mitnehmen", read.getFirst().description());
		assertEquals(Instant.parse("2026-12-18T16:00:00Z"), read.getFirst().start());
		assertEquals(Instant.parse("2026-12-18T17:30:00Z"), read.getFirst().end());
	}

	@Test
	void changesOnlyTheDescriptionAndKeepsTimes() {
		String patched = ICal.patch(FOREIGN, null, "Neue Notiz, mit Komma", null, NOW, BERLIN);
		assertTrue(patched.contains("DTSTART:20261218T150000Z\r\n"), patched);
		assertTrue(patched.contains("SUMMARY:Zahnarzt\r\n"), patched);
		assertTrue(patched.contains("DESCRIPTION:Neue Notiz\\, mit Komma\r\n"), patched);
		assertFalse(patched.contains("DESCRIPTION:Karte mitnehmen"), patched);
		assertTrue(patched.contains("DESCRIPTION:Erinnerung"), "the alarm keeps its description: " + patched);
		assertFalse(patched.contains("BEGIN:VTIMEZONE"), patched);
	}

	@Test
	void emptyDescriptionRemovesIt() {
		String patched = ICal.patch(FOREIGN, null, "", null, NOW, BERLIN);
		assertFalse(patched.contains("DESCRIPTION:Karte mitnehmen"), patched);
		assertTrue(patched.contains("DESCRIPTION:Erinnerung"), patched);
	}

	@Test
	void keepsAnExistingTimeZoneAndAddsNoSecond() {
		String withZone = FOREIGN.replace("BEGIN:VEVENT\r\n", """
				BEGIN:VTIMEZONE\r
				TZID:Europe/Berlin\r
				BEGIN:STANDARD\r
				DTSTART:19701025T030000\r
				TZOFFSETFROM:+0200\r
				TZOFFSETTO:+0100\r
				END:STANDARD\r
				END:VTIMEZONE\r
				BEGIN:VEVENT\r
				""");
		CalendarEntry times = CalendarEntry.timed("F1", "x", "", Instant.parse("2026-12-18T16:00:00Z"),
				Instant.parse("2026-12-18T17:00:00Z"));
		String patched = ICal.patch(withZone, null, null, times, NOW, BERLIN);
		assertEquals(1, count(patched, "BEGIN:VTIMEZONE"), patched);
	}

	@Test
	void changesAllDayDays() {
		String allDay = FOREIGN.replace("DTSTART:20261218T150000Z", "DTSTART;VALUE=DATE:20261218")
			.replace("DTEND:20261218T160000Z", "DTEND;VALUE=DATE:20261219");
		CalendarEntry days = CalendarEntry.allDay("F1", "x", "", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 21));
		String patched = ICal.patch(allDay, null, null, days, NOW, BERLIN);
		assertTrue(patched.contains("DTSTART;VALUE=DATE:20261220\r\n"), patched);
		assertTrue(patched.contains("DTEND;VALUE=DATE:20261222\r\n"), patched);
		assertFalse(patched.contains("20261218"), patched);
		assertFalse(patched.contains("BEGIN:VTIMEZONE"), patched);
	}

	@Test
	void refusesRepeatingEvents() {
		String repeating = FOREIGN.replace("SUMMARY:Zahnarzt\r\n", "SUMMARY:Zahnarzt\r\nRRULE:FREQ=WEEKLY\r\n");
		assertThrows(CalendarException.class, () -> ICal.patch(repeating, "x", null, null, NOW, BERLIN));
		String twoEvents = FOREIGN.replace("END:VCALENDAR", "BEGIN:VEVENT\r\nUID:F1\r\nRECURRENCE-ID:20261225T150000Z\r\n"
				+ "DTSTART:20261225T150000Z\r\nEND:VEVENT\r\nEND:VCALENDAR");
		assertThrows(CalendarException.class, () -> ICal.patch(twoEvents, "x", null, null, NOW, BERLIN));
	}

	private static int count(String text, String part) {
		int n = 0;
		for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
			n++;
		}
		return n;
	}

}
