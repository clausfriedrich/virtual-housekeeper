package de.clausfriedrich.virtualhousekeeper.variables;

import java.time.Duration;
import java.time.Instant;

/**
 * Settings that apply to the whole housekeeper, changed in the admin interface.
 *
 * @param mcpEnabled                 the AI may use the variable tools over MCP at all; off by default
 * @param mcpMayChangeConfiguration  the AI may change the configuration over MCP; off by default
 *                                   (stored only: no tool changes configuration yet)
 * @param timeZone                   time zone ID such as {@code Europe/Berlin}, {@code null} if not set;
 *                                   read once at start, before logging starts, so a change takes
 *                                   effect after a restart
 * @param mcpMayReadLogs             the AI may read the log files over MCP ({@code get_logs}); off by
 *                                   default and only in effect while {@code mcpEnabled} is on
 * @param aiWriteUntil               until when the AI may change anything over MCP (set variables,
 *                                   start and stop the simulation, write calendars); {@code null} or
 *                                   in the past: the AI may only read. Set by the admin for
 *                                   {@link #AI_WRITE_DURATION} at a time.
 * @param overviewTriggerSwitches    logged-in users may switch the triggers marked for it active and
 *                                   inactive on the overview; off by default
 */
public record GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration, String timeZone,
		boolean mcpMayReadLogs, Instant aiWriteUntil, boolean overviewTriggerSwitches) {

	/** How long write access lasts after the admin switched it on. */
	public static final Duration AI_WRITE_DURATION = Duration.ofHours(24);

	public static final GlobalSettings DEFAULT = new GlobalSettings(false, false, null, false, null, false);

	/** Without trigger switches on the overview. */
	public GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration, String timeZone,
			boolean mcpMayReadLogs, Instant aiWriteUntil) {
		this(mcpEnabled, mcpMayChangeConfiguration, timeZone, mcpMayReadLogs, aiWriteUntil, false);
	}

	/** Without the log switch and without write access. */
	public GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration, String timeZone) {
		this(mcpEnabled, mcpMayChangeConfiguration, timeZone, false, null);
	}

	/** Without write access. */
	public GlobalSettings(boolean mcpEnabled, boolean mcpMayChangeConfiguration, String timeZone,
			boolean mcpMayReadLogs) {
		this(mcpEnabled, mcpMayChangeConfiguration, timeZone, mcpMayReadLogs, null);
	}

	/** The same settings with another time zone. */
	public GlobalSettings withTimeZone(String value) {
		return new GlobalSettings(mcpEnabled, mcpMayChangeConfiguration, value, mcpMayReadLogs, aiWriteUntil, overviewTriggerSwitches);
	}

	/** The same settings with the log switch set. */
	public GlobalSettings withMcpMayReadLogs(boolean value) {
		return new GlobalSettings(mcpEnabled, mcpMayChangeConfiguration, timeZone, value, aiWriteUntil, overviewTriggerSwitches);
	}

	/** The same settings with another end of the write access, {@code null} for none. */
	public GlobalSettings withAiWriteUntil(Instant value) {
		return new GlobalSettings(mcpEnabled, mcpMayChangeConfiguration, timeZone, mcpMayReadLogs, value, overviewTriggerSwitches);
	}

	/** Whether the AI may change anything at {@code now}: MCP on and write access not yet expired. */
	public boolean aiMayWriteAt(Instant now) {
		return mcpEnabled && aiWriteUntil != null && now.isBefore(aiWriteUntil);
	}

}
