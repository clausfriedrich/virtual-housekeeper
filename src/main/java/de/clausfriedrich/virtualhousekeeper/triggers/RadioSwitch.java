package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Instant;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/**
 * Plays the radio for the triggers. Starting and ending return at once; what became of them is
 * reported as {@link Event}, because a speaker may take a while or not be reachable.
 */
public interface RadioSwitch {

	/**
	 * One window of a trigger with radio.
	 *
	 * @param holder   the window, the same after a restart
	 * @param target   speakers and stations in the drawn order
	 * @param variable is on while the radio plays, {@code null} for none
	 * @param until    end of the window
	 */
	record Run(String holder, String triggerId, String triggerName, boolean notifyPhone, RadioTarget target,
			String variable, String value, String endValue, Instant until) {
	}

	/** What happened to a run. */
	enum Kind {
		STARTED,
		/** It did not start, and there are no further attempts. */
		SKIPPED,
		/** It stopped at the end of the window or because the scheduler ended it. */
		ENDED,
		/** It stopped before the end of the window for another reason, e.g. the quiet hours. */
		ENDED_EARLY,
		/** The speaker could not be stopped so far; further attempts follow. */
		END_FAILED
	}

	/**
	 * @param device room and station
	 * @param detail the reason
	 */
	record Event(Run run, Kind kind, String device, String detail) {
	}

	/**
	 * Starts a run, or gives a run that is already on, e.g. after a restart, its new end.
	 *
	 * @return {@code true} if the run is already on
	 */
	boolean start(Run run);

	/** Ends the run of the window. Unknown holders are ignored. */
	void end(String holder, String reason);

	/** The simulation was stopped: ends what the AI has started as well. */
	void simulationStopped();

	/**
	 * A source of random numbers that gives the same numbers for the same text, also after a restart,
	 * so that a day is not drawn anew. Other installations get other numbers.
	 */
	RandomGenerator random(String text);

	/** Name of the room that is next in the order of the target. */
	String room(RadioTarget target);

	/** Name of the station that is next in the order of the target. */
	String station(RadioTarget target);

	/** Is told what happened; called without a lock held. */
	void addListener(Consumer<Event> listener);

}
