package de.clausfriedrich.virtualhousekeeper.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.ServerConfig;

class HealthCheckTest {

	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	private static ServerConfig http(String bindAddress, String port) {
		return ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN,
				"MCP_BIND_ADDRESS", bindAddress, "MCP_PORT", port));
	}

	@Test
	void usesLoopbackWhenListeningOnAllInterfaces() throws Exception {
		assertEquals("http://127.0.0.1:8766/health", HealthCheck.healthUri(http("0.0.0.0", "8766")).toString());
		assertEquals("http://[::1]:9000/health", HealthCheck.healthUri(http("::", "9000")).toString());
	}

	@Test
	void usesConfiguredAddressOtherwise() throws Exception {
		assertEquals("http://192.0.2.10:8766/health", HealthCheck.healthUri(http("192.0.2.10", "8766")).toString());
	}

	@Test
	void rejectsStdio() {
		assertThrows(IllegalArgumentException.class,
				() -> HealthCheck.healthUri(ServerConfig.fromEnvironment(Map.of())));
	}

	@Test
	void failsWithoutValidConfiguration() {
		assertFalse(HealthCheck.check(Map.of("MCP_TRANSPORT", "http")));
	}

}
