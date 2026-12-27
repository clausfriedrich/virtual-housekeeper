package de.clausfriedrich.virtualhousekeeper.triggers;

import java.util.function.Consumer;

/**
 * Switches the air conditioners for the triggers. All calls return at once; what became of them is
 * reported as {@link Event}, because Sensibo may take a while or not be reachable.
 */
public interface ClimateSwitch {

	/**
	 * One window of a trigger with an air conditioner.
	 *
	 * @param holder   the window, the same after a restart
	 * @param variable is kept in step with the device, {@code null} for none
	 * @param value    of the variable while the device runs
	 * @param endValue of the variable while it does not, also during the run-on
	 */
	record Run(String holder, String triggerId, String triggerName, boolean notifyPhone, ClimateTarget target,
			String variable, String value, String endValue) {
	}

	/** What happened to a run. */
	enum Kind {
		/** Sensibo has switched the device on. */
		STARTED,
		/** The device could not be switched on so far; further attempts follow. */
		START_FAILED,
		/** The window is over, the device runs on in fan-only mode. */
		RUN_ON,
		/** The device is off, or was left to a user who changed it by hand. */
		ENDED,
		/** The device could not be switched off so far; further attempts follow. */
		END_FAILED
	}

	/** @param detail the reason of a failure, or how the run ended */
	record Event(Run run, Kind kind, String detail) {
	}

	/**
	 * Starts a run. It replaces another run of the same device.
	 *
	 * @return {@code true} if this run is already on, e.g. after a restart, so that nothing is sent
	 */
	boolean start(Run run);

	/** Ends the run of the window, with run-on if it has one. Unknown holders are ignored. */
	void end(String holder);

	/** Is told what happened; called without a lock held. */
	void addListener(Consumer<Event> listener);

}
