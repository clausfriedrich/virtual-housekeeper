package de.clausfriedrich.virtualhousekeeper.status;

import java.time.Duration;

/**
 * Limits from which a check reports {@code warn} or {@code down}. A {@code null} duration switches
 * that rule off.
 *
 * @param schedulerDownAfter no scheduler tick for this long: {@code down}
 * @param ccuWarnAfter       no answer from the CCU for this long: {@code warn}
 * @param ccuDownAfter       no answer from the CCU for this long: {@code down}
 * @param ccuWarningWindow   CCU warnings younger than this: {@code warn} (variables in state error always warn)
 * @param webhookQuietAfter  no camera request for this long: {@code warn}
 * @param minFreeMegabytes   less free space in the data directory: {@code warn}
 */
public record StatusThresholds(Duration schedulerDownAfter, Duration ccuWarnAfter, Duration ccuDownAfter,
		Duration ccuWarningWindow, Duration webhookQuietAfter, long minFreeMegabytes) {

	/** The limits in operation. */
	public static final StatusThresholds DEFAULT = new StatusThresholds(Duration.ofSeconds(60), Duration.ofMinutes(5),
			null, Duration.ofMinutes(15), null, 500);

}
