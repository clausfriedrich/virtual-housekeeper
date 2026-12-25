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
	 * @param ran whether the entry is marked as {@link CalendarMark#RAN}
	 */
	record Slot(String triggerId, String uid, String key, Instant start, Instant end, boolean ran) {

		public Slot(String triggerId, String uid, String key, Instant start, Instant end) {
			this(triggerId, uid, key, start, end, false);
		}

	}

	/**
	 * What became of an entry.
	 *
	 * @param mark    the sign for the entry's title
	 * @param stopped when the trigger stopped before the planned end, {@code null} otherwise; the
	 *                entry is shortened to it
	 * @param settled whether the trigger certainly stays off until the planned end; if not, the
	 *                entry is shortened only after its planned end, unless the trigger started again
	 */
	record Outcome(CalendarMark mark, Instant stopped, boolean settled) {

		public static Outcome of(CalendarMark mark) {
			return new Outcome(mark, null, false);
		}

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
	 * Adds a line to the description of the entry, e.g. what the trigger actually did, and shows the
	 * outcome in the entry itself. Returns at once; writing happens later.
	 *
	 * @param slot    the entry with the times that were played
	 * @param line    one line of text
	 * @param outcome sign and stop time, {@code null} to leave title and times as they are
	 */
	default void note(Slot slot, String line, Outcome outcome) {
	}

}
