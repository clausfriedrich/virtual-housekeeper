package de.clausfriedrich.virtualhousekeeper.variables;

/** Snapshot of one variable: definition from code, settings from the admin, current value. */
public record Variable(VariableDefinition definition, VariableSettings settings, VariableValue value) {

	/** Text for display: the value, or {@code ***} for secret variables, or empty. */
	public String displayValue() {
		if (definition.visibility() == Visibility.SECRET) {
			return value.value() == null ? "" : "***";
		}
		return value.value() == null ? "" : value.value();
	}

}
