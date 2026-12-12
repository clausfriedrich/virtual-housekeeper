package de.clausfriedrich.virtualhousekeeper.variables;

/**
 * Settings that apply to the whole housekeeper, changed in the admin interface.
 *
 * @param mcpEnabled                 the AI may use the variable tools over MCP at all; off by default
 * @param mcpMayChangeConfiguration  the AI may change the configuration over MCP; off by default
 *                                   (stored only: no tool changes configuration yet)
 * @param timeZone                   time zone ID such as {@code Europe/Berlin}, {@code null} if not set;
 *                                   read once at start, before logging starts, so a change takes
 *                                   effect after a restart
 */
public record GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration, String timeZone) {

	public static final GlobalSettings DEFAULT = new GlobalSettings(false, false, null);

	/** The same settings with another time zone. */
	public GlobalSettings withTimeZone(String value) {
		return new GlobalSettings(mcpEnabled, mcpMayChangeConfiguration, value);
	}

}
