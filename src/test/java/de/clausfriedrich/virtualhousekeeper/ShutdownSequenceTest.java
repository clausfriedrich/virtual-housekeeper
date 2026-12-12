package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class ShutdownSequenceTest {

	@Test
	void stopsInReverseOrderThenWritesTheStopEventThenStopsLogging() {
		List<String> calls = new ArrayList<>();
		ShutdownSequence shutdown = new ShutdownSequence(() -> calls.add("logging"));
		shutdown.add("ccu", () -> calls.add("ccu"));
		shutdown.add("admin", () -> {
			calls.add("admin");
			throw new IllegalStateException("port busy");
		});
		shutdown.add("scheduler", () -> calls.add("scheduler"));
		shutdown.writeLastWith(() -> calls.add("stop event"));

		shutdown.run();

		assertEquals(List.of("scheduler", "admin", "ccu", "stop event", "logging"), calls);
	}

	@Test
	void withoutStartNoStopEvent() {
		List<String> calls = new ArrayList<>();
		ShutdownSequence shutdown = new ShutdownSequence(() -> calls.add("logging"));
		shutdown.add("ccu", () -> calls.add("ccu"));

		shutdown.run();

		assertEquals(List.of("ccu", "logging"), calls);
	}

}
