package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarConfig.Access;

class ExtraCalendarConfigTest {

	private static final CalendarConfig BASE = CalendarConfig.fromEnvironment(
			Map.of("CALENDAR_USER", "me@example.com", "CALENDAR_PASSWORD", "abcd-efgh", "CALENDAR_NAME", "Family"));

	@Test
	void offWithoutLists() {
		ExtraCalendarConfig c = ExtraCalendarConfig.fromEnvironment(Map.of(), BASE);
		assertFalse(c.enabled());
		assertFalse(ExtraCalendarConfig.fromEnvironment(Map.of("CALENDAR_EXTRA_READ", " , "), BASE).enabled());
	}

	@Test
	void readsThreeGroupsSeparatedByCommas() {
		ExtraCalendarConfig c = ExtraCalendarConfig.fromEnvironment(Map.of("CALENDAR_EXTRA_READ", "Arbeit, Feiertage",
				"CALENDAR_EXTRA_WRITE", " Privat ", "CALENDAR_EXTRA_DELETE", "Einkauf,Termine Claus"), BASE);
		assertTrue(c.enabled());
		assertEquals(List.of("Arbeit", "Feiertage", "Privat", "Einkauf", "Termine Claus"),
				List.copyOf(c.calendars().keySet()));
		assertEquals(Access.READ, c.calendars().get("Arbeit"));
		assertEquals(Access.WRITE, c.calendars().get("Privat"));
		assertEquals(Access.DELETE, c.calendars().get("Termine Claus"));
		assertFalse(Access.READ.mayWrite());
		assertTrue(Access.WRITE.mayWrite());
		assertFalse(Access.WRITE.mayDelete());
		assertTrue(Access.DELETE.mayWrite());
		assertTrue(Access.DELETE.mayDelete());
	}

	@Test
	void refusesNamesGivenTwice() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ExtraCalendarConfig
			.fromEnvironment(Map.of("CALENDAR_EXTRA_READ", "Privat", "CALENDAR_EXTRA_DELETE", "privat"), BASE));
		assertTrue(e.getMessage().contains("CALENDAR_EXTRA_READ and CALENDAR_EXTRA_DELETE"), e.getMessage());
		assertThrows(IllegalArgumentException.class,
				() -> ExtraCalendarConfig.fromEnvironment(Map.of("CALENDAR_EXTRA_READ", "A, A"), BASE));
	}

	@Test
	void refusesTheControllingCalendar() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> ExtraCalendarConfig.fromEnvironment(Map.of("CALENDAR_EXTRA_WRITE", "family"), BASE));
		assertTrue(e.getMessage().contains("controls the housekeeper"), e.getMessage());
	}

	@Test
	void needsTheLoginOfTheCalendar() {
		CalendarConfig off = CalendarConfig.fromEnvironment(Map.of());
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> ExtraCalendarConfig.fromEnvironment(Map.of("CALENDAR_EXTRA_READ", "Arbeit"), off));
		assertTrue(e.getMessage().contains("CALENDAR_USER"), e.getMessage());
	}

}
