package de.clausfriedrich.virtualhousekeeper.variables;

import java.time.Instant;

/**
 * One line of the change log. Values of secret variables are stored as {@code ***}.
 *
 * @param time     when
 * @param key      which variable
 * @param source   who
 * @param oldValue value before, {@code null} if none
 * @param newValue value after
 */
public record ChangeLogEntry(Instant time, String key, ChangeSource source, String oldValue, String newValue) {

}
