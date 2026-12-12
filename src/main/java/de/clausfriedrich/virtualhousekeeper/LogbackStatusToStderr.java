package de.clausfriedrich.virtualhousekeeper;

import ch.qos.logback.core.status.Status;
import ch.qos.logback.core.status.StatusListener;

/**
 * Prints Logback's own warnings and errors (e.g. a log file that cannot be written) to stderr.
 * Registered in {@code logback.xml}. Without a listener Logback prints such messages to stdout,
 * which belongs to the MCP protocol in STDIO mode; the listeners that come with Logback also print
 * every informational message.
 */
public final class LogbackStatusToStderr implements StatusListener {

	@Override
	public void addStatusEvent(Status status) {
		if (status.getEffectiveLevel() >= Status.WARN) {
			System.err.println("Logback " + (status.getEffectiveLevel() == Status.ERROR ? "ERROR" : "WARN") + ": "
					+ status.getMessage() + (status.getThrowable() != null ? " (" + status.getThrowable() + ")" : ""));
		}
	}

	@Override
	public boolean isResetResistant() {
		return true;
	}

}
