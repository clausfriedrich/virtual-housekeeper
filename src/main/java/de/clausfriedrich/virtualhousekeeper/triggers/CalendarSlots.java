package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The calendar entries {@code TR: <name>} that play calendar triggers. Without a calendar there
 * are none, and calendar triggers rest.
 */
public interface CalendarSlots {

	/** An entry for a calendar trigger. */
	record Slot(String triggerId, String key, Instant start, Instant end) {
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

}
