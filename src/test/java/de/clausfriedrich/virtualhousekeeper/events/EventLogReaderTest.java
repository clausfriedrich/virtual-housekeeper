package de.clausfriedrich.virtualhousekeeper.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventLogReaderTest {

	private static final LocalDate DAY = LocalDate.of(2026, 12, 12);

	@TempDir
	Path dir;

	private void write(LocalDate day, List<String> lines) throws Exception {
		Files.write(EventLogReader.file(dir, day), lines, StandardCharsets.UTF_8);
	}

	private static List<String> events(int count) {
		List<String> lines = new ArrayList<>();
		EventLog log = new EventLog(Clock.fixed(Instant.parse("2026-12-12T10:00:00Z"), ZoneOffset.UTC), ZoneOffset.UTC,
				lines::add);
		for (int i = 1; i <= count; i++) {
			log.write(Event.of(i % 2 == 0 ? EventGroup.VARIABLE : EventGroup.ADMIN, "e" + i));
		}
		return lines;
	}

	@Test
	void aDayWithoutFileIsEmpty() {
		EventLogReader.Page page = new EventLogReader(dir).read(DAY, null, 1, 10);

		assertFalse(page.fileExists());
		assertEquals(0, page.total());
		assertEquals(1, page.pageCount());
	}

	@Test
	void newestFirstInPages() throws Exception {
		write(DAY, events(25));
		EventLogReader reader = new EventLogReader(dir);

		EventLogReader.Page first = reader.read(DAY, null, 1, 10);
		assertEquals(25, first.total());
		assertEquals(3, first.pageCount());
		assertEquals("e25", first.entries().getFirst().type());
		assertEquals(10, first.entries().size());

		EventLogReader.Page last = reader.read(DAY, null, 3, 10);
		assertEquals(5, last.entries().size());
		assertEquals("e1", last.entries().getLast().type());

		assertEquals(3, reader.read(DAY, null, 99, 10).page(), "a page beyond the end shows the last one");
		assertEquals(1, reader.read(DAY, null, -1, 10).page());
	}

	@Test
	void filtersByGroup() throws Exception {
		write(DAY, events(6));

		EventLogReader.Page page = new EventLogReader(dir).read(DAY, EventGroup.VARIABLE, 1, 10);

		assertEquals(3, page.total());
		assertTrue(page.entries().stream().allMatch(e -> e.group().equals("variable")));
	}

	@Test
	void brokenLinesAndUnknownVersionsAreSkippedAndCounted() throws Exception {
		List<String> lines = new ArrayList<>(events(2));
		lines.add("{\"v\":2,\"time\":\"2026-12-12T10:00:00Z\",\"group\":\"admin\",\"type\":\"future\"}");
		lines.add("{\"v\":1,\"group\":\"admin\"");
		lines.add("not json at all");
		lines.add("[1,2,3]");
		lines.add("{\"v\":1,\"time\":\"x\"}");
		lines.add("");
		write(DAY, lines);

		EventLogReader.Page page = new EventLogReader(dir).read(DAY, null, 1, 10);

		assertEquals(2, page.total());
		assertEquals(5, page.skippedLines());
	}

	@Test
	void missingFieldsAreNull() {
		EventLogReader.Entry entry = EventLogReader.parse("{\"v\":1,\"group\":\"admin\",\"type\":\"started\"}");

		assertEquals("started", entry.type());
		assertNull(entry.time());
		assertNull(entry.variable());
	}

	@Test
	void listsTheDaysWithAFile() throws Exception {
		write(LocalDate.of(2026, 12, 11), events(1));
		write(DAY, events(1));
		Files.writeString(dir.resolve("events-2026-13-40.jsonl"), "");
		Files.writeString(dir.resolve("housekeeper-2026-12-12.log"), "");
		Files.writeString(dir.resolve("events-2026-12-10.jsonl.tmp"), "");

		assertEquals(List.of(LocalDate.of(2026, 12, 11), DAY), new EventLogReader(dir).days());
		assertEquals(List.of(), new EventLogReader(dir.resolve("missing")).days());
	}

	@Test
	void ofAVeryLargeFileOnlyTheEndIsRead() throws Exception {
		List<String> one = events(1);
		StringBuilder text = new StringBuilder();
		while (text.length() < EventLogReader.MAX_BYTES + 1000) {
			text.append(one.getFirst()).append('\n');
		}
		Files.writeString(EventLogReader.file(dir, DAY), text, StandardCharsets.UTF_8);

		EventLogReader.Page page = new EventLogReader(dir).read(DAY, null, 1, 10);

		assertTrue(page.truncated());
		assertEquals(0, page.skippedLines(), "the line cut at the start is dropped, not counted as broken");
		assertTrue(page.total() > 0);
	}

}
