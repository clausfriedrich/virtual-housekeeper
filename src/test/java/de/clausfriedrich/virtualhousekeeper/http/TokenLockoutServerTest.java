package de.clausfriedrich.virtualhousekeeper.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.McpJsonMapper;

/** The real HTTP server with a lockout after three wrong tokens. */
class TokenLockoutServerTest {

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
		TokenLockout lockout = new TokenLockout(
				new LockoutConfig(3, Duration.ofMinutes(10), Duration.ofMinutes(30)), Clock.systemUTC());
		server = HttpTransportServer.start("127.0.0.1", 0, TOKEN, lockout, jsonMapper,
				spec -> VirtualHousekeeperServer.configure(spec, jsonMapper, housekeeper(registry)).build());
		baseUrl = "http://127.0.0.1:" + server.port();
	}

	private static VirtualHousekeeperServer.Housekeeper housekeeper(VariableRegistry registry) {
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		ZoneId zone = ZoneId.of("Europe/Berlin");
		return new VirtualHousekeeperServer.Housekeeper(registry, triggers, new TriggerScheduler(registry, triggers,
				date -> Optional.empty(), Clock.systemUTC(), zone, new Random(1)), zone);
	}

	@AfterAll
	static void stop() throws Exception {
		server.close();
	}

	private HttpResponse<String> post(String token, String clientIp) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + HttpTransportServer.MCP_ENDPOINT))
			.header("Content-Type", "application/json")
			.header("Accept", "application/json, text/event-stream")
			.header("Authorization", "Bearer " + token)
			.header("CF-Connecting-IP", clientIp)
			.POST(HttpRequest.BodyPublishers.ofString(
					"{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":"
							+ "\"2025-11-25\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"1\"}}}"));
		return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void locksOnlyTheAddressThatSentWrongTokens() throws Exception {
		assertEquals(401, post("wrong-1", "203.0.113.7").statusCode());
		assertEquals(401, post("wrong-2", "203.0.113.7").statusCode());
		assertEquals(401, post("wrong-3", "203.0.113.7").statusCode());

		HttpResponse<String> locked = post(TOKEN, "203.0.113.7");
		assertEquals(429, locked.statusCode(), "locked even with the right token");
		long retryAfter = Long.parseLong(locked.headers().firstValue("Retry-After").orElse("0"));
		assertTrue(retryAfter > 1700 && retryAfter <= 1800, Long.toString(retryAfter));

		int other = post(TOKEN, "198.51.100.1").statusCode();
		assertTrue(other != 401 && other != 429, "another address still gets in: " + other);
	}

}
