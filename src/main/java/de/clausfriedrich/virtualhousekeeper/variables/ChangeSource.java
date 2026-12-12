package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.Locale;

/** Who changed a value; recorded with the value and in the event log. */
public enum ChangeSource {

	ADMIN, AI, CCU, HOUSEKEEPER,

	/** One of the housekeeper's own triggers; its name goes into the event log. */
	TRIGGER,

	/** A camera detection (or its hold time running out). */
	CAMERA;

	/** The name as written to the event log, e.g. {@code "ai"}. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

}
