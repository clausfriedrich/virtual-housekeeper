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

	/**
	 * Why a variable cannot be the target of a trigger or a camera assignment, or {@code null}.
	 * {@value #PRESENCE_SIMULATION} is the main switch; only the calendar's day status, the automatic
	 * simulation of the presence detection, the CCU, the admin and the AI tools set it.
	 */
	public static String blockedTarget(String key) {
		if (PRESENCE_SIMULATION.equals(key)) {
			return "'" + PRESENCE_SIMULATION + "' is the main switch of the presence simulation and cannot be "
					+ "switched by a trigger or a camera.";
		}
		return null;
	}

	/** All built-in variables. */
	public static List<VariableDefinition> builtIn() {
		return List.of(new VariableDefinition(PRESENCE_SIMULATION, "Presence", VariableType.BOOLEAN, null, true,
				Visibility.PUBLIC, "false", "Presence simulation is running. Triggers marked 'only during "
						+ "simulation' switch only while this is true; switching it off sets their running windows "
						+ "to the end value."));
	}

}
