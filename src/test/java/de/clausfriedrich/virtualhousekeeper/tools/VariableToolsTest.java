package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class VariableToolsTest {

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private VariableTools tools;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, List.of(
				new VariableDefinition("presence.away", "Presence", VariableType.BOOLEAN, null, true,
						Visibility.PUBLIC, "false", "Nobody is at home"),
				new VariableDefinition("secret.token", "Secrets", VariableType.STRING, null, true,
						Visibility.SECRET, null, null)),
				Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC));
		tools = new VariableTools(registry, McpJsonDefaults.getMapper());
	}

	private static CallToolRequest request(String name, Map<String, Object> args) {
		return CallToolRequest.builder().name(name).arguments(args).build();
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	@Test
	void allToolsAreSwitchedOffByDefault() {
		for (CallToolResult result : List.of(tools.list(request(VariableTools.LIST, Map.of())),
				tools.get(request(VariableTools.GET, Map.of("key", "presence.away"))),
				tools.set(request(VariableTools.SET, Map.of("key", "presence.away", "value", true))))) {
			assertTrue(result.isError());
			assertEquals(VariableTools.DISABLED, text(result));
		}
		assertEquals("false", registry.get("presence.away").orElseThrow().value().value());
	}

	@Test
	void listMasksSecrets() {
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.set("secret.token", "s3cr3t", ChangeSource.ADMIN);

		String json = text(tools.list(request(VariableTools.LIST, Map.of())));

		assertTrue(json.contains("\"key\":\"presence.away\""), json);
		assertTrue(json.contains("\"value\":false"), json);
		assertTrue(json.contains("\"value\":\"***\""), json);
		assertFalse(json.contains("s3cr3t"), json);
	}

	@Test
	void setNeedsWriteAccessAndThePerVariableSwitch() {
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.updateSettings(Map.of("presence.away", new VariableSettings(true, false, null, null, null, null)));
		CallToolResult locked = tools.set(request(VariableTools.SET, Map.of("key", "presence.away", "value", true)));
		assertTrue(locked.isError());
		assertTrue(text(locked).contains("Write access for the AI is switched off"), text(locked));
		assertTrue(text(tools.list(request(VariableTools.LIST, Map.of()))).contains("\"writeAccessUntil\":null"));

		registry.grantAiWrite("test");
		assertTrue(text(tools.list(request(VariableTools.LIST, Map.of())))
			.contains("\"writeAccessUntil\":\"2026-12-11T12:00:00Z\""));
		registry.updateSettings(Map.of("presence.away", new VariableSettings(false, false, null, null, null, null)));
		CallToolResult refused = tools.set(request(VariableTools.SET, Map.of("key", "presence.away", "value", true)));
		assertTrue(refused.isError());
		assertTrue(text(refused).contains("not allowed"), text(refused));

		registry.updateSettings(Map.of("presence.away", new VariableSettings(true, false, null, null, null, null)));
		CallToolResult result = tools.set(request(VariableTools.SET, Map.of("key", "presence.away", "value", true)));
		assertFalse(Boolean.TRUE.equals(result.isError()), text(result));
		assertTrue(text(result).contains("\"value\":true"), text(result));
		assertTrue(text(result).contains("\"changedBy\":\"AI\""), text(result));
	}

	@Test
	void getReportsUnknownKeys() {
		registry.updateGlobal(new GlobalSettings(true, false, null));

		CallToolResult result = tools.get(request(VariableTools.GET, Map.of("key", "nope")));

		assertTrue(result.isError());
		assertEquals("Unknown variable 'nope'.", text(result));
	}

	@Test
	void reportsTheCcuStateAndWarnsWhenTheCcuIsDown() {
		CcuStatus down = new CcuStatus() {

			@Override
			public boolean enabled() {
				return true;
			}

			@Override
			public boolean reachable() {
				return false;
			}

			@Override
			public Instant lastContact() {
				return null;
			}

			@Override
			public Optional<CcuSync.Status> status(String key) {
				return Optional.of(new CcuSync.Status(CcuSync.State.NOT_SYNCHRONIZED, "The CCU cannot be reached.",
						Instant.now()));
			}

			@Override
			public List<CcuSync.Warning> warnings() {
				return List.of();
			}

		};
		tools = new VariableTools(registry, McpJsonDefaults.getMapper(), down);
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.updateSettings(Map.of("presence.away", new VariableSettings(true, true, null, null, null, null)));
		registry.grantAiWrite("test");

		String got = text(tools.get(request(VariableTools.GET, Map.of("key", "presence.away"))));
		assertTrue(got.contains("\"ccu\":{\"state\":\"NOT_SYNCHRONIZED\""), got);

		CallToolResult result = tools.set(request(VariableTools.SET, Map.of("key", "presence.away", "value", true)));
		assertFalse(Boolean.TRUE.equals(result.isError()), text(result));
		assertTrue(text(result).contains("\"warnings\":[\"The CCU cannot be reached"), text(result));
	}

	@Test
	void showsNoCcuFieldsForOtherVariables() {
		registry.updateGlobal(new GlobalSettings(true, false, null));
		String got = text(tools.get(request(VariableTools.GET, Map.of("key", "presence.away"))));
		assertFalse(got.contains("\"ccu\""), got);
	}

}
