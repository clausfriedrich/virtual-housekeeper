package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarConfig.Access;

class ExtraCalendarsTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	/** Wednesday, 16 December 2026, 08:30 in Berlin. */
	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T07:30:00Z"), ZoneOffset.UTC);

	/** A calendar in memory that stores the calendar objects as text, as a CalDAV server does. */
	static final class FakeClient implements ExtraCalendarClient {

		final Map<String, String> objects = new LinkedHashMap<>();

		final Map<String, String> etags = new HashMap<>();

		final List<String> deleted = new ArrayList<>();

		Instant lastFrom;

		Instant lastTo;

		boolean down;

		int version = 1;

		void put(String href, String text) {
			objects.put(href, text);
			etags.put(href, "\"" + version++ + "\"");
		}

		@Override
		public List<CalendarEntry> entries(Instant from, Instant to) {
			if (down) {
				throw new CalendarException("not reachable");
			}
			lastFrom = from;
			lastTo = to;
			List<CalendarEntry> result = new ArrayList<>();
			objects.forEach((href, text) -> result.addAll(ICal.parse(text, href, etags.get(href), BERLIN)));
			return result;
		}

		@Override
		public CalendarEntry create(CalendarEntry entry) {
			String href = "/cal/" + entry.uid() + ".ics";
			put(href, ICal.write(entry, CLOCK.instant(), BERLIN));
			return entry.withLocation(href, etags.get(href));
		}

		@Override
		public CalendarEntry update(CalendarEntry entry) {
			throw new AssertionError("further calendars are changed with get and replace");
		}

		@Override
		public void delete(CalendarEntry entry) {
			assertEquals(etags.get(entry.href()), entry.etag());
			objects.remove(entry.href());
			deleted.add(entry.href());
		}

		@Override
		public Raw get(String href) {
			return new Raw(objects.get(href), etags.get(href));
		}

		@Override
		public String replace(String href, String text, String etag) {
			if (!etags.get(href).equals(etag)) {
				throw new CalendarException("The entry was changed meanwhile; read the calendar again.");
			}
			put(href, text);
			return etags.get(href);
		}

	}

	private final Map<String, FakeClient> clients = new HashMap<>();

	private ExtraCalendars calendars;

	@BeforeEach
	void setUp() {
		Map<String, Access> config = new LinkedHashMap<>();
		config.put("Arbeit", Access.READ);
		config.put("Privat", Access.WRITE);
		config.put("Einkauf", Access.DELETE);
		calendars = new ExtraCalendars(new ExtraCalendarConfig(config), name -> {
			FakeClient c = new FakeClient();
			clients.put(name, c);
			return c;
		}, CLOCK, BERLIN);
		clients.get("Privat").put("/cal/f1.ics", """
				BEGIN:VCALENDAR\r
				VERSION:2.0\r
				BEGIN:VEVENT\r
				UID:F1\r
				DTSTART:20261218T150000Z\r
				DTEND:20261218T160000Z\r
				SUMMARY:Zahnarzt\r
				LOCATION:Hauptstraße 1\r
				END:VEVENT\r
				END:VCALENDAR\r
				""");
		clients.get("Privat").put("/cal/f2.ics", """
				BEGIN:VCALENDAR\r
				VERSION:2.0\r
				BEGIN:VEVENT\r
				UID:F2\r
				DTSTART;VALUE=DATE:20261216\r
				DTEND;VALUE=DATE:20261218\r
				SUMMARY:Besuch\r
				END:VEVENT\r
				END:VCALENDAR\r
				""");
		clients.get("Privat").put("/cal/f3.ics", """
				BEGIN:VCALENDAR\r
				VERSION:2.0\r
				BEGIN:VEVENT\r
				UID:F3\r
				DTSTART:20261216T170000Z\r
				DTEND:20261216T180000Z\r
				RRULE:FREQ=WEEKLY\r
				SUMMARY:Chor\r
				END:VEVENT\r
				END:VCALENDAR\r
				""");
	}

	@Test
	void readsTheDaysAskedForSortedAndFiltered() {
		ExtraCalendars.Result r = calendars.read(List.of("privat"), LocalDate.of(2026, 12, 16),
				LocalDate.of(2026, 12, 17));
		assertFalse(r.limited());
		assertEquals(1, r.calendars().size());
		ExtraCalendars.Read privat = r.calendars().getFirst();
		assertEquals("Privat", privat.calendar());
		assertNull(privat.error());
		assertEquals(List.of("F2", "F3"), privat.entries().stream().map(CalendarEntry::uid).toList());
		assertEquals(Instant.parse("2026-12-15T23:00:00Z"), clients.get("Privat").lastFrom);
		assertEquals(Instant.parse("2026-12-17T23:00:00Z"), clients.get("Privat").lastTo);
	}

	@Test
	void readsAllCalendarsAndReportsOneThatCannotBeRead() {
		clients.get("Arbeit").down = true;
		ExtraCalendars.Result r = calendars.read(null, LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 18));
		assertEquals(List.of("Arbeit", "Privat", "Einkauf"),
				r.calendars().stream().map(ExtraCalendars.Read::calendar).toList());
		assertEquals("not reachable", r.calendars().get(0).error());
		assertEquals(List.of("F1"), r.calendars().get(1).entries().stream().map(CalendarEntry::uid).toList());
	}

	@Test
	void limitsTheDaysToFourWeeksBackAndAhead() {
		ExtraCalendars.Result r = calendars.read(null, LocalDate.of(2026, 10, 1), LocalDate.of(2027, 3, 1));
		assertTrue(r.limited());
		assertEquals(LocalDate.of(2026, 11, 18), r.from());
		assertEquals(LocalDate.of(2027, 1, 13), r.to());
		assertThrows(IllegalArgumentException.class,
				() -> calendars.read(null, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 2)));
		assertThrows(IllegalArgumentException.class,
				() -> calendars.read(null, LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 16)));
		assertThrows(IllegalArgumentException.class,
				() -> calendars.read(List.of("Unbekannt"), LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 16)));
	}

	@Test
	void writesOnlyWhereAllowed() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> calendars.create("Arbeit", "Test", LocalDateTime.of(2026, 12, 17, 9, 0),
						LocalDateTime.of(2026, 12, 17, 10, 0), null, null, ""));
		assertTrue(e.getMessage().contains("may only be read"), e.getMessage());
		e = assertThrows(IllegalArgumentException.class, () -> calendars.delete("Privat", "F1"));
		assertTrue(e.getMessage().contains("may not be deleted"), e.getMessage());
		assertTrue(clients.get("Privat").deleted.isEmpty());
	}

	@Test
	void createsTimedAndAllDayEntries() {
		CalendarEntry timed = calendars.create("Privat", "Friseur", LocalDateTime.of(2026, 12, 17, 9, 0),
				LocalDateTime.of(2026, 12, 17, 10, 0), null, null, "Created by the AI.");
		assertEquals(Instant.parse("2026-12-17T08:00:00Z"), timed.start());
		String text = clients.get("Privat").objects.get(timed.href());
		assertTrue(text.contains("SUMMARY:Friseur"), text);
		assertTrue(text.contains("DTSTART;TZID=Europe/Berlin:20261217T090000"), text);

		CalendarEntry allDay = calendars.create("Einkauf", "Markt", null, null, LocalDate.of(2026, 12, 19), null, "");
		assertTrue(allDay.allDay());
		assertEquals(LocalDate.of(2026, 12, 19), allDay.lastDay());

		assertThrows(IllegalArgumentException.class, () -> calendars.create("Privat", "Ohne Zeit", null, null, null,
				null, ""));
		assertThrows(IllegalArgumentException.class, () -> calendars.create("Privat", "Falsch",
				LocalDateTime.of(2026, 12, 17, 10, 0), LocalDateTime.of(2026, 12, 17, 9, 0), null, null, ""));
	}

	@Test
	void changesAnEntryAndKeepsWhatTheHousekeeperDoesNotKnow() {
		CalendarEntry changed = calendars.update("Privat", "F1", "Zahnarzt Dr. Weber", null,
				LocalDateTime.of(2026, 12, 18, 17, 0), null, null, null);
		assertEquals("Zahnarzt Dr. Weber", changed.title());
		assertEquals(Instant.parse("2026-12-18T16:00:00Z"), changed.start());
		assertEquals(Instant.parse("2026-12-18T17:00:00Z"), changed.end(), "keeps the length of one hour");
		String text = clients.get("Privat").objects.get("/cal/f1.ics");
		assertTrue(text.contains("LOCATION:Hauptstraße 1"), text);
		assertTrue(text.contains("SUMMARY:Zahnarzt Dr. Weber"), text);

		CalendarEntry days = calendars.update("Privat", "F2", null, null, null, null, LocalDate.of(2026, 12, 20), null);
		assertEquals(LocalDate.of(2026, 12, 20), days.firstDay());
		assertEquals(LocalDate.of(2026, 12, 21), days.lastDay(), "keeps the number of days");

		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> calendars.update("Privat", "F3", "Neu", null, null, null, null, null));
		assertTrue(e.getMessage().contains("repeating"), e.getMessage());
		assertThrows(IllegalArgumentException.class,
				() -> calendars.update("Privat", "F1", null, null, null, null, null, null));
		assertThrows(IllegalArgumentException.class, () -> calendars.update("Privat", "F2", null, null,
				LocalDateTime.of(2026, 12, 18, 17, 0), null, null, null));
		assertThrows(IllegalArgumentException.class,
				() -> calendars.update("Privat", "XX", "Neu", null, null, null, null, null));
	}

	@Test
	void deletesWhereAllowed() {
		CalendarEntry created = calendars.create("Einkauf", "Markt", null, null, LocalDate.of(2026, 12, 19), null, "");
		CalendarEntry deleted = calendars.delete("einkauf", created.uid());
		assertEquals("Markt", deleted.title());
		assertEquals(List.of(created.href()), clients.get("Einkauf").deleted);
	}

}
