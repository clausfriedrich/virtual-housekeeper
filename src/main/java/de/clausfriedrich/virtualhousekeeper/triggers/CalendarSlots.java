package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The calendar entries that play calendar triggers ({@link Trigger#calendarTitle()}). Without a calendar there
 * are none, and calendar triggers rest.
 */
public interface CalendarSlots {

	/**
	 * An entry for a calendar trigger.
	 *
	 * @param uid the entry's UID; stays the same when the entry's times change
	 * @param key the entry with its times; changes when the times change
	 */
	record Slot(String triggerId, String uid, String key, Instant start, Instant end) {
	}

	CalendarSlots NONE = new CalendarSlots() {

		@Override
		public List<Slot> slots(LocalDate date) {
			return List.of();
		}

		@Override
		public void addListener(Runnable listener) {
		}

	};

	/** The entries that start on the day (in the housekeeper's zone). */
	List<Slot> slots(LocalDate date);

	/** Called after the entries changed. */
	void addListener(Runnable listener);

	/**
	 * Adds a line to the description of the entry, e.g. what the trigger actually did. Returns at
	 * once; writing happens later and never changes the entry's times.
	 *
	 * @param uid  the entry's UID
	 * @param line one line of text
	 */
	default void note(String uid, String line) {
	}

}
