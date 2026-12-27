package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.climate.AirConditioner;
import de.clausfriedrich.virtualhousekeeper.climate.ClimateService;
import de.clausfriedrich.virtualhousekeeper.climate.SensiboException;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class ClimateToolsTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
	}

	private CallToolResult call(java.util.function.Supplier<List<AirConditioner>> source) throws Exception {
		try (ClimateService climate = new ClimateService(source, CLOCK)) {
			climate.start();
			long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
			while (climate.status().lastSuccess() == null && climate.status().error() == null
					&& System.nanoTime() < end) {
				Thread.sleep(5);
			}
			SyncToolSpecification spec = new ClimateTools(registry, climate, McpJsonDefaults.getMapper()).specification();
			assertTrue(spec.tool().annotations().readOnlyHint());
			return spec.callHandler()
				.apply(null, CallToolRequest.builder().name(ClimateTools.STATUS).arguments(Map.of()).build());
		}
	}

	private static String text(CallToolResult r) {
		return ((TextContent) r.content().getFirst()).text();
	}

	@Test
	void givesTheDevices() throws Exception {
		assertEquals("{\"readAt\":\"2026-12-27T10:00:00Z\",\"devices\":[{\"room\":\"Büro\",\"online\":true,\"on\":true,"
				+ "\"mode\":\"heat\",\"targetTemperature\":21,\"targetUnit\":\"C\",\"fanLevel\":\"auto\","
				+ "\"temperature\":19.5,\"humidity\":40}]}",
				text(call(() -> List.of(new AirConditioner("x", "Büro", true, true, "heat", new BigDecimal("21"), "C",
						"auto", new BigDecimal("19.5"), new BigDecimal("40"))))));
	}

	@Test
	void errors() throws Exception {
		CallToolResult r = call(() -> {
			throw new SensiboException("HTTP 500");
		});
		assertTrue(r.isError());
		assertTrue(text(r).contains("HTTP 500"));
		registry.updateGlobal(new GlobalSettings(false, false, null));
		assertTrue(call(List::of).isError(), "MCP access is off");
	}

}
