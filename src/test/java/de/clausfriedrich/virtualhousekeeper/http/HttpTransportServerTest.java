package de.clausfriedrich.virtualhousekeeper.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ListToolsResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

/**
 * Starts the real HTTP server (Jetty + SDK transport) on a free local port and
 * talks to it with the SDK's own HTTP client, as Claude Code would.
 */
class HttpTransportServerTest {

	private static final String TOKEN = "test-token-0123456789abcdef012345";

	private static HttpTransportServer server;

	private static String baseUrl;

	@TempDir
	static Path dataDir;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeAll
	static void start() throws Exception {
		McpJsonMapper jsonMapper = McpJsonDefaults.getMapper();
		VariableRegistry registry = VariableRegistry.open(dataDir, List.of(), Clock.systemUTC());
		server = HttpTransportServer.start("127.0.0.1", 0, TOKEN, jsonMapper,
				spec -> VirtualHousekeeperServer.configure(spec, jsonMapper, housekeeper(registry)).build());
		baseUrl = "http://127.0.0.1:" + server.port();
	}

	static VirtualHousekeeperServer.Housekeeper housekeeper(VariableRegistry registry) {
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		ZoneId zone = ZoneId.of("Europe/Berlin");
		return new VirtualHousekeeperServer.Housekeeper(registry, triggers, new TriggerScheduler(registry, triggers,
				date -> Optional.empty(), Clock.systemUTC(), zone, new Random(1)), zone);
	}

	@AfterAll
	static void stop() throws Exception {
		server.close();
	}

	private static McpSyncClient client(String token) {
		HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(baseUrl)
			.endpoint(HttpTransportServer.MCP_ENDPOINT)
			.httpRequestCustomizer((builder, method, endpoint, body, context) -> builder.header("Authorization",
					"Bearer " + token))
			.build();
		return McpClient.sync(transport).requestTimeout(Duration.ofSeconds(10)).build();
	}

	@Test
	void mcpClientCanListAndCallTools() {
		try (McpSyncClient client = client(TOKEN)) {
			assertEquals("virtual-housekeeper", client.initialize().serverInfo().name());

			ListToolsResult tools = client.listTools();
			assertEquals(List.of("get_version", "list_variables", "get_variable", "set_variable",
					"start_presence_simulation", "stop_presence_simulation", "get_presence_simulation_status",
					"list_triggers", "get_logs"), tools.tools().stream().map(t -> t.name()).toList());

			CallToolResult result = client
				.callTool(CallToolRequest.builder().name("get_version").arguments(Map.of()).build());
			assertFalse(Boolean.TRUE.equals(result.isError()));
			String json = ((TextContent) result.content().get(0)).text();
			assertTrue(json.contains("\"name\":\"virtual-housekeeper\""), json);
			assertTrue(json.contains("\"version\":\"dev\""), json);
		}
	}

	@Test
	void rejectsRequestWithoutToken() throws Exception {
		assertEquals(401, post(null, null).statusCode());
	}

	@Test
	void rejectsRequestWithWrongToken() throws Exception {
		HttpResponse<String> response = post("wrong-token", null);

		assertEquals(401, response.statusCode());
		assertTrue(response.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Bearer"));
	}

	@Test
	void rejectsBrowserRequestWithOrigin() throws Exception {
		assertEquals(403, post(TOKEN, "http://evil.example").statusCode());
	}

	@Test
	void healthNeedsNoToken() throws Exception {
		HttpResponse<String> response = http.send(
				HttpRequest.newBuilder(URI.create(baseUrl + HttpTransportServer.HEALTH_ENDPOINT)).GET().build(),
				HttpResponse.BodyHandlers.ofString());

		assertEquals(200, response.statusCode());
		assertEquals("ok", response.body());
	}

	@Test
	void containerHealthCheckSeesRunningServer() {
		assertTrue(HealthCheck.check(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN, "MCP_BIND_ADDRESS",
				"127.0.0.1", "MCP_PORT", String.valueOf(server.port()))));
	}

	@Test
	void containerHealthCheckFailsWithoutServer() throws Exception {
		int freePort;
		try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
			freePort = socket.getLocalPort();
		}
		assertFalse(HealthCheck.check(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN, "MCP_BIND_ADDRESS",
				"127.0.0.1", "MCP_PORT", String.valueOf(freePort))));
	}

	/** Raw MCP "initialize" request, optionally with token and Origin header. */
	private HttpResponse<String> post(String token, String origin) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + HttpTransportServer.MCP_ENDPOINT))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.POST(HttpRequest.BodyPublishers.ofString("""
					{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25",\
					"capabilities":{},"clientInfo":{"name":"test","version":"1"}}}"""));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		if (origin != null) {
			request.header("Origin", origin);
		}
		return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

}
