package de.clausfriedrich.virtualhousekeeper.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class EventLogTest {

	private static final Clock WINTER = Clock.fixed(Instant.parse("2026-12-12T07:30:15.123456Z"), ZoneOffset.UTC);

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	@Test
	void writesOneLineWithVersionOffsetAndOnlyTheFieldsThatAreSet() {
		List<String> lines = new ArrayList<>();
		EventLog log = new EventLog(WINTER, BERLIN, lines::add);

		log.write(Event.of(EventGroup.VARIABLE, "changed").withOperationId("abc").withBy("ai")
			.withVariable("light.living").withValues("false", "true"));

		assertEquals(List.of("{\"v\":1,\"time\":\"2026-12-12T08:30:15.123+01:00\",\"op\":\"abc\",\"group\":\"variable\","
				+ "\"type\":\"changed\",\"by\":\"ai\",\"variable\":\"light.living\",\"old\":\"false\",\"new\":\"true\"}"),
				lines);
	}

	@Test
	void summerTimeHasItsOwnOffset() {
		List<String> lines = new ArrayList<>();
		new EventLog(Clock.fixed(Instant.parse("2026-07-01T10:00:00Z"), ZoneOffset.UTC), BERLIN, lines::add)
			.write(Event.of(EventGroup.ADMIN, "started"));

		assertTrue(lines.getFirst().contains("\"time\":\"2026-07-01T12:00:00.000+02:00\""), lines.getFirst());
	}

	@Test
	void allFieldsInTheDocumentedOrder() {
		List<String> lines = new ArrayList<>();
		new EventLog(WINTER, ZoneOffset.UTC, lines::add).write(Event.of(EventGroup.CAMERA, "detected")
			.withOperationId("op1").withBy("webhook").withTrigger("Garden").withVariable("camera.garden")
			.withValues("false", "true").withCamera("terrasse", "person").withNote("with \"quotes\" and\nbreak"));

		assertEquals("{\"v\":1,\"time\":\"2026-12-12T07:30:15.123Z\",\"op\":\"op1\",\"group\":\"camera\","
				+ "\"type\":\"detected\",\"by\":\"webhook\",\"trigger\":\"Garden\",\"variable\":\"camera.garden\","
				+ "\"old\":\"false\",\"new\":\"true\",\"camera\":\"terrasse\",\"category\":\"person\","
				+ "\"note\":\"with \\\"quotes\\\" and\\nbreak\"}", lines.getFirst());
	}

	@Test
	void createsAnOperationIdIfNoneIsGiven() {
		List<String> lines = new ArrayList<>();
		EventLog log = new EventLog(WINTER, BERLIN, lines::add);

		String first = log.write(Event.of(EventGroup.ADMIN, "started"));
		String second = log.write(Event.of(EventGroup.ADMIN, "stopped"));

		assertEquals(12, first.length());
		assertNotEquals(first, second);
		assertTrue(lines.getFirst().contains("\"op\":\"" + first + "\""));
	}

	@Test
	void aFailingSinkDoesNotThrow() {
		EventLog log = new EventLog(WINTER, BERLIN, line -> {
			throw new IllegalStateException("disk full");
		});

		assertEquals("x", log.write(Event.of(EventGroup.ADMIN, "started").withOperationId("x")));
	}

}
