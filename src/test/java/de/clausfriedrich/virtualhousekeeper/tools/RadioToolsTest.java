package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.radio.FakeSonos;
import de.clausfriedrich.virtualhousekeeper.radio.RadioService;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class RadioToolsTest {

	@TempDir
	Path dataDir;

	private FakeSonos sonos;

	private RadioService radio;

	private VariableRegistry registry;

	private RadioTools tools;

	@BeforeEach
	void setUp() throws Exception {
		Files.writeString(dataDir.resolve("radio.json"), """
				{"formatVersion": 1, "maxVolume": 20, "maxMinutes": 60,
				 "speakers": [{"id": "kueche", "room": "Küche", "address": "127.0.0.1", "volume": 15, "aiMayControl": true},
				   {"id": "buero", "room": "Büro", "address": "127.0.0.2", "volume": 15}],
				 "stations": [{"id": "talk", "name": "Talk", "url": "http://radio.example/talk"}]}""");
		sonos = new FakeSonos("Küche", "Büro");
		sonos.grouped = false;
		Clock clock = Clock.systemUTC();
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), clock);
		radio = sonos.service(dataDir, EventLog.discarding(), clock, ZoneOffset.UTC);
		tools = new RadioTools(registry, radio, ZoneOffset.UTC, McpJsonDefaults.getMapper());
	}

	@AfterEach
	void close() {
		radio.close();
		sonos.close();
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	private static CallToolRequest request(String tool, Map<String, Object> args) {
		return CallToolRequest.builder(tool).arguments(args).build();
	}

	private CallToolResult start(Object speaker, Object minutes) {
		return tools.start(request(RadioTools.START,
				Map.of("speaker", speaker, "station", "talk", "minutes", minutes, "volume", 90)));
	}

	@Test
	void needsAccessWriteAccessAndTheReleaseOfTheSpeaker() {
		for (CallToolResult r : List.of(tools.listSpeakers(), tools.listStations(), start("Küche", 5))) {
			assertTrue(r.isError());
		}
		registry.updateGlobal(new GlobalSettings(true, false, null));
		assertTrue(text(tools.listStations()).contains("\"maxVolume\":20"));
		assertTrue(text(start("Küche", 5)).contains("Write access for the AI is switched off"));
		assertEquals("STOPPED", sonos.boxes.getFirst().state());

		registry.grantAiWrite("test");
		assertTrue(text(start("Büro", 5)).contains("not released the speaker in Büro"), text(start("Büro", 5)));
		assertTrue(text(start("Bad", 5)).contains("Known: Küche, Büro"));
		assertTrue(start("Küche", 0).isError());
		CallToolResult started = start("küche", 500);
		assertTrue(text(started).contains("\"volume\":20") && text(started).contains("\"startedBy\":\"ai\""), text(started));
		assertEquals("PLAYING", sonos.boxes.getFirst().state());
		assertTrue(text(tools.listSpeakers()).contains("\"state\":\"playing\",\"source\":\"Talk\""),
				text(tools.listSpeakers()));
		assertTrue(tools.stop(request(RadioTools.STOP, Map.of("speaker", "Büro"))).isError());
		assertEquals("{\"stopped\":\"Küche\"}", text(tools.stop(request(RadioTools.STOP, Map.of("speaker", "Küche")))));
		assertEquals("STOPPED", sonos.boxes.getFirst().state());
	}

}
