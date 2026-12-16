package de.clausfriedrich.virtualhousekeeper.calendar;

/**
 * A calendar the housekeeper did not write itself. Changing an entry there must keep everything
 * the housekeeper does not know (place, alarms, attendees ...), so the entry is read as it is and
 * written back with only the changed lines.
 */
public interface ExtraCalendarClient extends CalDavClient {

	/** A calendar object as the server stores it. */
	record Raw(String text, String etag) {
	}

	/**
	 * @throws CalendarException if it cannot be read
	 */
	Raw get(String href);

	/**
	 * Replaces the calendar object if it still has {@code etag}.
	 *
	 * @return the new etag, {@code null} if the server names none
	 * @throws CalendarException if it was changed meanwhile or cannot be written
	 */
	String replace(String href, String text, String etag);

}
