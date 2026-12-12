package de.clausfriedrich.virtualhousekeeper.events;

import java.util.Objects;

/**
 * One event for the {@link EventLog}. Build it with {@link #of(EventGroup, String)} and the
 * {@code with...} methods; fields left {@code null} are not written.
 * <p>
 * Values of secret variables must already be masked by the caller; the event log writes what it gets.
 *
 * @param group       one of the five groups
 * @param type        what happened within the group, e.g. {@code "changed"} or {@code "started"}
 * @param operationId same for all events of one chain, from the cause to writing into the CCU;
 *                    {@code null} lets the event log create a new one
 * @param by          who caused it: {@code ai}, {@code admin}, {@code trigger}, {@code ccu},
 *                    {@code webhook} or {@code housekeeper}
 * @param trigger     name of the trigger involved
 * @param variable    key of the variable
 * @param oldValue    value before
 * @param newValue    value after
 * @param camera      name of the camera
 * @param category    category of a camera event, e.g. person
 * @param note        optional text
 */
public record Event(EventGroup group, String type, String operationId, String by, String trigger, String variable,
		String oldValue, String newValue, String camera, String category, String note) {

	public Event {
		Objects.requireNonNull(group, "group");
		Objects.requireNonNull(type, "type");
	}

	public static Event of(EventGroup group, String type) {
		return new Event(group, type, null, null, null, null, null, null, null, null, null);
	}

	public Event withOperationId(String value) {
		return new Event(group, type, value, by, trigger, variable, oldValue, newValue, camera, category, note);
	}

	public Event withBy(String value) {
		return new Event(group, type, operationId, value, trigger, variable, oldValue, newValue, camera, category, note);
	}

	public Event withTrigger(String value) {
		return new Event(group, type, operationId, by, value, variable, oldValue, newValue, camera, category, note);
	}

	public Event withVariable(String value) {
		return new Event(group, type, operationId, by, trigger, value, oldValue, newValue, camera, category, note);
	}

	public Event withValues(String oldValue, String newValue) {
		return new Event(group, type, operationId, by, trigger, variable, oldValue, newValue, camera, category, note);
	}

	public Event withCamera(String camera, String category) {
		return new Event(group, type, operationId, by, trigger, variable, oldValue, newValue, camera, category, note);
	}

	public Event withNote(String value) {
		return new Event(group, type, operationId, by, trigger, variable, oldValue, newValue, camera, category, value);
	}

}
