package de.clausfriedrich.virtualhousekeeper.calendar;

import java.time.Instant;
import java.util.List;

/** Reads and writes the entries of one calendar. */
public interface CalDavClient {

	/**
	 * The entries that touch the range; repeating events as their instances if the server expands
	 * them.
	 *
	 * @throws CalendarException if the calendar cannot be read
	 */
	List<CalendarEntry> entries(Instant from, Instant to);

	/** Saves a new entry; returns it with its address. */
	CalendarEntry create(CalendarEntry entry);

	/** Replaces an entry that has an address. */
	CalendarEntry update(CalendarEntry entry);

	/** Deletes an entry by its address. */
	void delete(CalendarEntry entry);

}
