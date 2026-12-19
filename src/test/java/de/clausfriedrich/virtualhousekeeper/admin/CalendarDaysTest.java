package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;

class CalendarDaysTest {

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	private static final Instant NOW = LocalDateTime.of(2026, 12, 17, 20, 0).atZone(ZONE).toInstant();

	private static Instant at(int day, int hour, int minute) {
		return LocalDateTime.of(2026, 12, day, hour, minute).atZone(ZONE).toInstant();
	}

	private static String render(List<CalendarEntry> entries) {
		return CalendarDays.section(entries,
				e -> e.title().startsWith("TR:") ? CalendarService.Kind.TRIGGER
						: e.allDay() ? CalendarService.Kind.DAY_STATUS : CalendarService.Kind.INFO,
				NOW, ZONE);
	}

	@Test
	void showsThreeDaysWithTheirEntries() {
		String html = render(List.of(CalendarEntry.timed("a", "TR: Licht", "", at(16, 18, 0), at(16, 19, 30)),
				CalendarEntry.timed("b", "Arzt", "", at(17, 9, 0), at(17, 10, 0)),
				CalendarEntry.allDay("c", "Urlaub", "", LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 20)),
				CalendarEntry.timed("d", "Next week", "", at(24, 9, 0), at(24, 10, 0))));
		assertTrue(html.contains("Yesterday") && html.contains("Today") && html.contains("Tomorrow"));
		assertTrue(html.contains("Wed 16 Dec") && html.contains("Fri 18 Dec"), html);
		assertTrue(html.contains("cal-entry trigger") && html.contains("18:00–19:30"), html);
		assertTrue(html.contains("09:00–10:00 Arzt"), html);
		assertTrue(html.contains(">Urlaub</span>"), html);
		assertFalse(html.contains("Next week"), html);
		assertTrue(html.contains("cal-now"), html);
	}

	@Test
	void cutsEntriesAtMidnightAndWidensTheHours() {
		String html = render(List.of(CalendarEntry.timed("a", "Night", "", at(17, 23, 0), at(18, 2, 0))));
		assertTrue(html.contains("23:00–24:00 Night"), html);
		assertTrue(html.contains("00:00–02:00 Night"), html);
		assertTrue(html.contains(">00:00</span>"), "grid starts at midnight: " + html);
	}

	@Test
	void putsOverlappingEntriesSideBySide() {
		String html = render(List.of(CalendarEntry.timed("a", "One", "", at(17, 9, 0), at(17, 11, 0)),
				CalendarEntry.timed("b", "Two", "", at(17, 10, 0), at(17, 12, 0))));
		Matcher m = Pattern.compile("left:([0-9.]+)%;width:([0-9.]+)%").matcher(html);
		assertTrue(m.find());
		assertEquals("0.000", m.group(1));
		assertEquals("50.000", m.group(2));
		assertTrue(m.find());
		assertEquals("50.000", m.group(1));
	}

	@Test
	void escapesTitles() {
		String html = render(List.of(CalendarEntry.timed("a", "<b>x</b>", "", at(17, 9, 0), at(17, 10, 0))));
		assertFalse(html.contains("<b>x</b>"));
	}

	@Test
	void saysWhenEmpty() {
		assertTrue(render(List.of()).contains("No entries from yesterday to tomorrow."));
	}

}
