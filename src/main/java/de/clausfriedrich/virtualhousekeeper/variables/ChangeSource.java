package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.Locale;

/** Who changed a value; recorded with the value and in the event log. */
public enum ChangeSource {

	ADMIN, AI, CCU, HOUSEKEEPER,

	/** One of the housekeeper's own triggers; its name goes into the event log. */
	TRIGGER,

	/** A camera detection (or its hold time running out). */
	CAMERA,

	/** An all-day entry of the calendar (day status). */
	CALENDAR,

	/** The rain logic of the weather (forecast and weather station). */
	WEATHER,

	/** The presence detection (phones in the WLAN, motion and outer doors). */
	PRESENCE,

	/**
	 * A value measured again and again, e.g. every minute. Such changes are not written to the event log and
	 * to the operations log only at DEBUG, because they would bury everything else there.
	 */
	MEASUREMENT;

	/** The name as written to the event log, e.g. {@code "ai"}. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

}
