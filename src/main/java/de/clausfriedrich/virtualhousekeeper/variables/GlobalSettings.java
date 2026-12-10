package de.clausfriedrich.virtualhousekeeper.variables;

/**
 * Settings that apply to the whole housekeeper, changed in the admin interface.
 *
 * @param mcpEnabled                 the AI may use the variable tools over MCP at all; off by default
 * @param mcpMayChangeConfiguration  the AI may change the configuration over MCP; off by default
 *                                   (stored only: no tool changes configuration yet)
 */
public record GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration) {

	public static final GlobalSettings DEFAULT = new GlobalSettings(false, false);

}
