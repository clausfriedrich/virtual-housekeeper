package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.List;

/**
 * The variables the housekeeper defines in code. New variables are added to this list; the
 * admin interface and the MCP tools pick them up automatically.
 */
public final class Variables {

	private Variables() {
	}

	/** Key of the switch of the presence simulation. */
	public static final String PRESENCE_SIMULATION = "presence.simulation";

	/** All built-in variables. */
	public static List<VariableDefinition> builtIn() {
		return List.of(new VariableDefinition(PRESENCE_SIMULATION, "Presence", VariableType.BOOLEAN, null, true,
				Visibility.PUBLIC, "false", "Presence simulation is running. Triggers marked 'only during "
						+ "simulation' switch only while this is true; switching it off sets their running windows "
						+ "to the end value."));
	}

}
