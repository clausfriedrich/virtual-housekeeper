package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The part of a variable that is fixed in code: what it is, whether it can be written at all,
 * and who may see it. What the admin decides is in {@link VariableSettings}.
 *
 * @param key          unique, stable name, e.g. {@code presence.away}; lower case, digits, {@code .} and {@code _}
 * @param group        group for the overview, e.g. {@code Presence}
 * @param type         data type
 * @param unit         display unit, {@code null} or empty for none
 * @param writable     whether the value can be changed at all
 * @param visibility   who may see the value
 * @param defaultValue value before anything was set, {@code null} for none
 * @param description  short explanation for the admin and the AI
 */
public record VariableDefinition(String key, String group, VariableType type, String unit, boolean writable,
		Visibility visibility, String defaultValue, String description) {

	private static final Pattern KEY = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

	public VariableDefinition {
		Objects.requireNonNull(key, "key");
		if (!KEY.matcher(key).matches()) {
			throw new IllegalArgumentException("Invalid variable key '" + key + "'.");
		}
		Objects.requireNonNull(group, "group");
		Objects.requireNonNull(type, "type");
		Objects.requireNonNull(visibility, "visibility");
		unit = unit == null ? "" : unit;
		description = description == null ? "" : description;
		if (defaultValue != null) {
			defaultValue = type.normalize(defaultValue);
		}
	}

	/** Whether the admin may allow the AI to set this variable directly. */
	public boolean aiMaySetAllowed() {
		return writable && visibility != Visibility.SECRET;
	}

}
