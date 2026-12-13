package de.clausfriedrich.virtualhousekeeper.calendar;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * An entry of the calendar. An all-day entry has dates, a timed entry instants.
 *
 * @param uid         UID of the event
 * @param href        address of the calendar object on the server, {@code null} before it is saved
 * @param etag        version on the server, {@code null} if unknown
 * @param title       SUMMARY
 * @param description DESCRIPTION, empty if none
 * @param allDay      whether it is an all-day entry
 * @param firstDay    all-day: first day
 * @param endDay      all-day: day after the last day (exclusive, as in iCalendar)
 * @param start       timed: start
 * @param end         timed: end
 * @param recurring   an instance of a repeating event (only shown, never changed)
 */
public record CalendarEntry(String uid, String href, String etag, String title, String description, boolean allDay,
		LocalDate firstDay, LocalDate endDay, Instant start, Instant end, boolean recurring) {

	public static CalendarEntry timed(String uid, String title, String description, Instant start, Instant end) {
		return new CalendarEntry(uid, null, null, title, description, false, null, null, start, end, false);
	}

	public static CalendarEntry allDay(String uid, String title, String description, LocalDate first,
			LocalDate last) {
		return new CalendarEntry(uid, null, null, title, description, true, first, last.plusDays(1), null, null,
				false);
	}

	/** Whether an all-day entry covers the day. */
	public boolean covers(LocalDate day) {
		return allDay && !day.isBefore(firstDay) && day.isBefore(endDay);
	}

	/** Whether the entry touches the day in the zone. */
	public boolean touches(LocalDate day, ZoneId zone) {
		if (allDay) {
			return covers(day);
		}
		Instant from = day.atStartOfDay(zone).toInstant();
		Instant to = day.plusDays(1).atStartOfDay(zone).toInstant();
		return start.isBefore(to) && end.isAfter(from) || start.equals(from);
	}

	/** The last day of an all-day entry. */
	public LocalDate lastDay() {
		return endDay.minusDays(1);
	}

	CalendarEntry withLocation(String newHref, String newEtag) {
		return new CalendarEntry(uid, newHref, newEtag, title, description, allDay, firstDay, endDay, start, end,
				recurring);
	}

}
