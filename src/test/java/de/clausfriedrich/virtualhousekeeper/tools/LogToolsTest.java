package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class LogToolsTest {

	@TempDir
	Path dataDir;

	private Path logs;

	private VariableRegistry registry;

	private LogTools tools;

	@BeforeEach
	void setUp() throws IOException {
		logs = Files.createDirectories(dataDir.resolve("logs"));
		registry = VariableRegistry.open(dataDir, List.of(),
				Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC));
		// 23:30 UTC on the 12th is already the 13th in Berlin.
		tools = new LogTools(registry, logs, Clock.fixed(Instant.parse("2026-12-12T23:30:00Z"), ZoneOffset.UTC),
				ZoneId.of("Europe/Berlin"), McpJsonDefaults.getMapper());
		Files.writeString(logs.resolve("housekeeper-2026-12-13.log"), """
				2026-12-13T08:00:00.000+01:00 [main] INFO  Server - started
				2026-12-13T08:00:01.000+01:00 [ccu] WARN  CcuSync - CCU not reachable
				2026-12-13T08:00:02.000+01:00 [ccu] ERROR CcuSync - failed
				java.io.IOException: timeout
				\tat Foo.bar(Foo.java:1)
				2026-12-13T08:00:03.000+01:00 [main] INFO  Server - running
				""");
		Files.writeString(logs.resolve("housekeeper-2026-12-12.log"), "old\n");
		Files.writeString(logs.resolve("events-2026-12-12.jsonl"), "{\"key\":\"presence.simulation\"}\n{\"key\":\"x\"}\n");
		Files.writeString(logs.resolve("reolink-raw.0.log"), "new body\n");
		Files.writeString(logs.resolve("reolink-raw.1.log"), "old body " + "x".repeat(5000) + "\n");
	}

	private void allow(boolean mcp, boolean logsAllowed) {
		registry.updateGlobal(new GlobalSettings(mcp, false, null, logsAllowed));
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	@Test
	void switchedOffByDefault() {
		CallToolResult result = tools.getLogs(Map.of("log", "operations"));
		assertTrue(result.isError());
		assertEquals(VariableTools.DISABLED, text(result));
	}

	@Test
	void needsItsOwnSwitch() {
		allow(true, false);
		CallToolResult result = tools.getLogs(Map.of("log", "operations"));
		assertTrue(result.isError());
		assertEquals(LogTools.LOGS_DISABLED, text(result));
	}

	@Test
	void readsTodayInTheServerZone() {
		allow(true, true);
		String json = text(tools.getLogs(Map.of("log", "operations")));
		assertTrue(json.contains("\"date\":\"2026-12-13\""), json);
		assertTrue(json.contains("\"availableDates\":[\"2026-12-13\",\"2026-12-12\"]"), json);
		assertTrue(json.contains("\"matchingLines\":6"), json);
		assertTrue(json.contains("running"), json);
	}

	@Test
	void minLevelKeepsStackTraces() {
		allow(true, true);
		String json = text(tools.getLogs(Map.of("log", "operations", "minLevel", "error")));
		assertTrue(json.contains("\"matchingLines\":3"), json);
		assertTrue(json.contains("java.io.IOException: timeout"), json);
		assertFalse(json.contains("CCU not reachable"), json);
		assertFalse(json.contains("running"), json);
	}

	@Test
	void containsAndMaxLines() {
		allow(true, true);
		String json = text(tools.getLogs(Map.of("log", "operations", "contains", "ccusync", "maxLines", 1)));
		assertTrue(json.contains("\"matchingLines\":2"), json);
		assertTrue(json.contains("\"returnedLines\":1"), json);
		assertTrue(json.contains("failed"), json);
		assertFalse(json.contains("not reachable"), json);
	}

	@Test
	void eventsOfAnotherDay() {
		allow(true, true);
		String json = text(tools.getLogs(Map.of("log", "events", "date", "2026-12-12")));
		assertTrue(json.contains("\"matchingLines\":2"), json);
		assertTrue(json.contains("presence.simulation"), json);
	}

	@Test
	void cameraFilesAndLongLinesAreCut() {
		allow(true, true);
		String json = text(tools.getLogs(Map.of("log", "camera", "file", 1)));
		assertTrue(json.contains("\"availableFiles\":[\"0\",\"1\"]"), json);
		assertTrue(json.contains("characters, cut"), json);
		assertFalse(json.contains("x".repeat(4500)), json);
	}

	@Test
	void missingFile() {
		allow(true, true);
		CallToolResult result = tools.getLogs(Map.of("log", "events", "date", "2026-01-01"));
		assertFalse(result.isError());
		assertTrue(text(result).contains("\"exists\":false"), text(result));
	}

	@Test
	void wrongInput() {
		allow(true, true);
		assertTrue(tools.getLogs(Map.of("log", "other")).isError());
		assertTrue(tools.getLogs(Map.of("log", "events", "minLevel", "WARN")).isError());
		assertTrue(tools.getLogs(Map.of("log", "events", "date", "13.12.2026")).isError());
		assertTrue(tools.getLogs(Map.of("log", "operations", "maxLines", 5000)).isError());
		assertTrue(tools.getLogs(Map.of()).isError());
	}

	@Test
	void readsTheValuesOfTheCameraPictures() throws Exception {
		allow(true, true);
		Files.writeString(logs.resolve("pictures-2026-12-12.log"), "camera=keller empty=12\ncamera=einfahrt empty=3\n");
		String text = text(tools.getLogs(Map.of("log", "pictures", "date", "2026-12-12", "contains", "keller")));
		assertTrue(text.contains("empty=12") && !text.contains("empty=3") && text.contains("2026-12-12"), text);
	}

}
