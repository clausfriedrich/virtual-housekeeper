package de.clausfriedrich.virtualhousekeeper.ccu;

import java.util.Optional;

import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * A system variable as the CCU reports it.
 *
 * @param name  name in the CCU
 * @param type  type as the CCU names it: {@code LOGIC}, {@code NUMBER}, {@code LIST}, {@code STRING}, {@code ALARM}
 * @param value current value as text, e.g. {@code true} or {@code 16.000000}
 */
public record CcuSystemVariable(String name, String type, String value) {

	/** The variable type that can be kept in step with this system variable; empty if none can. */
	public Optional<VariableType> variableType() {
		return switch (type) {
			case "LOGIC" -> Optional.of(VariableType.BOOLEAN);
			case "NUMBER" -> Optional.of(VariableType.NUMBER);
			default -> Optional.empty();
		};
	}

}
