package de.clausfriedrich.virtualhousekeeper.variables;

import java.time.Instant;

/**
 * Current value of a variable with its last change.
 *
 * @param value     canonical value, {@code null} if never set and no default
 * @param changedAt time of the last change, {@code null} if never changed
 * @param source    who made the last change, {@code null} if never changed
 */
public record VariableValue(String value, Instant changedAt, ChangeSource source) {

}
