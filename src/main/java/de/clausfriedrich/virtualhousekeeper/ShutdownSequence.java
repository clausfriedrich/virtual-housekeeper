package de.clausfriedrich.virtualhousekeeper;

import java.util.ArrayDeque;
import java.util.Deque;

import org.slf4j.ILoggerFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.LoggerContext;

/**
 * One shutdown hook for everything, in a fixed order. The JVM runs separate hooks at the same time
 * and in no particular order; then the stop event could not reliably be the last line of the event
 * log. Here the parts are stopped in reverse order of their start, then the stop event is written,
 * and only then Logback is stopped, which flushes and closes the log files.
 */
final class ShutdownSequence {

	private static final Logger log = LoggerFactory.getLogger(ShutdownSequence.class);

	/** One part to stop. */
	@FunctionalInterface
	interface Step {

		void run() throws Exception;

	}

	private record NamedStep(String name, Step step) {
	}

	private final Deque<NamedStep> steps = new ArrayDeque<>();

	private Runnable lastWrite;

	private final Runnable stopLogging;

	ShutdownSequence() {
		this(ShutdownSequence::stopLogging);
	}

	/** @param stopLogging runs at the very end (tests pass something harmless) */
	ShutdownSequence(Runnable stopLogging) {
		this.stopLogging = stopLogging;
	}

	/** Registers the JVM shutdown hook. */
	void install() {
		Runtime.getRuntime().addShutdownHook(new Thread(this::run, "shutdown"));
	}

	/** Adds a part; parts added later are stopped earlier. */
	synchronized void add(String name, Step step) {
		steps.addFirst(new NamedStep(name, step));
	}

	/** What to write after all parts are stopped, e.g. the stop event. */
	synchronized void writeLastWith(Runnable write) {
		this.lastWrite = write;
	}

	synchronized void run() {
		for (NamedStep s : steps) {
			try {
				s.step().run();
			}
			catch (Exception e) {
				log.warn("Error while stopping the {}: {}", s.name(), e.toString());
			}
		}
		if (lastWrite != null) {
			lastWrite.run();
		}
		log.info("Stopped.");
		stopLogging.run();
	}

	/** Flushes and closes the log files. */
	static void stopLogging() {
		ILoggerFactory factory = LoggerFactory.getILoggerFactory();
		if (factory instanceof LoggerContext context) {
			context.stop();
		}
	}

}
