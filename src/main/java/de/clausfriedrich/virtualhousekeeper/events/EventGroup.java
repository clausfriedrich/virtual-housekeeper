package de.clausfriedrich.virtualhousekeeper.events;

import java.util.Locale;

/** The six groups of events in the event log. Written in lower case, e.g. {@code "variable"}. */
public enum EventGroup {

	/** Every change of a variable's value. */
	VARIABLE,

	/** A trigger fired, or was changed or created by the AI. */
	TRIGGER,

	/** Writing to the CCU, values overwritten by the CCU, fallbacks, connection lost and back. */
	CCU,

	/** Events recognised by cameras. */
	CAMERA,

	/** Radio started, stopped or skipped on a speaker. */
	RADIO,

	/** Configuration changes in the admin interface, start and stop. */
	ADMIN;

	/** The name as written to the log. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** The group for a name from the log, or {@code null} if it is unknown. */
	public static EventGroup fromId(String id) {
		if (id == null) {
			return null;
		}
		for (EventGroup group : values()) {
			if (group.id().equals(id)) {
				return group;
			}
		}
		return null;
	}

}
