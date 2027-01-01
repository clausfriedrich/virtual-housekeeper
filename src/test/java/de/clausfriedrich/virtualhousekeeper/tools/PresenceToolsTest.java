package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class PresenceToolsTest {

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private PresenceTools tools;

	@BeforeEach
	void setUp() {
		Clock clock = Clock.fixed(Instant.parse("2026-12-12T12:00:00Z"), ZoneOffset.UTC);
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), clock);
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		ZoneId zone = ZoneId.of("Europe/Berlin");
		TriggerScheduler scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, zone,
				new Random(1));
		tools = new PresenceTools(registry, triggers, scheduler, zone, null, McpJsonDefaults.getMapper());
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	private boolean simulation() {
		return "true".equals(registry.get(Variables.PRESENCE_SIMULATION).orElseThrow().value().value());
	}

	@Test
	void allToolsAreSwitchedOffWithMcpAccess() {
		for (CallToolResult result : List.of(tools.setSimulation(PresenceTools.START, true), tools.status(),
				tools.listTriggers())) {
			assertTrue(result.isError());
			assertTrue(text(result).contains("switched off"), text(result));
		}
		assertFalse(simulation());
	}

	@Test
	void startNeedsAiMaySetOnTheSimulationVariable() {
		registry.updateGlobal(new GlobalSettings(true, false, null));
		CallToolResult locked = tools.setSimulation(PresenceTools.START, true);
		assertTrue(locked.isError());
		assertTrue(text(locked).contains("Write access for the AI is switched off"), text(locked));
		registry.grantAiWrite("test");

		CallToolResult refused = tools.setSimulation(PresenceTools.START, true);
		assertTrue(refused.isError());
		assertTrue(text(refused).contains("not allowed"), text(refused));
		assertFalse(simulation());

		registry.updateSettings(Map.of(Variables.PRESENCE_SIMULATION,
				new VariableSettings(true, false, null, null, null, null)));
		CallToolResult started = tools.setSimulation(PresenceTools.START, true);
		assertFalse(started.isError(), text(started));
		assertTrue(text(started).contains("\"simulationRunning\":true"), text(started));
		assertTrue(simulation());

		CallToolResult stopped = tools.setSimulation(PresenceTools.STOP, false);
		assertFalse(stopped.isError(), text(stopped));
		assertFalse(simulation());
	}

	@Test
	void statusAndTriggerList() {
		registry.updateGlobal(new GlobalSettings(true, false, null));

		assertTrue(text(tools.status()).contains("\"timeZone\":\"Europe/Berlin\""));
		assertEquals("{\"triggers\":[]}", text(tools.listTriggers()));
	}

}
