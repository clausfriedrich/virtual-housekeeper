package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.List;

/**
 * The variables the housekeeper defines in code. New variables are added to this list; the
 * admin interface and the MCP tools pick them up automatically.
 */
public final class Variables {

	private Variables() {
	}

	/** All built-in variables. Still empty: the first variables come with the housekeeper logic. */
	public static List<VariableDefinition> builtIn() {
		return List.of();
	}

}
