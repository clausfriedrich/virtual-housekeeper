package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.ServerConfig.Transport;

class ServerConfigTest {

	private static final String TOKEN = "0123456789abcdef0123456789abcdef";

	@Test
	void defaultsToStdio() {
		ServerConfig config = ServerConfig.fromEnvironment(Map.of());

		assertEquals(Transport.STDIO, config.transport());
	}

	@Test
	void httpWithDefaults() {
		ServerConfig config = ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "HTTP", "MCP_AUTH_TOKEN", TOKEN));

		assertEquals(Transport.HTTP, config.transport());
		assertEquals("0.0.0.0", config.bindAddress());
		assertEquals(8765, config.port());
		assertEquals(TOKEN, config.authToken());
	}

	@Test
	void httpWithPortAndBindAddress() {
		ServerConfig config = ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN,
				"MCP_PORT", "9000", "MCP_BIND_ADDRESS", "127.0.0.1"));

		assertEquals(9000, config.port());
		assertEquals("127.0.0.1", config.bindAddress());
	}

	@Test
	void httpRequiresToken() {
		assertThrows(IllegalArgumentException.class,
				() -> ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "http")));
	}

	@Test
	void tokenMustNotBeTooShort() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", "short")));

		assertTrue(e.getMessage().contains("32"), e.getMessage());
	}

	@Test
	void rejectsUnknownTransport() {
		assertThrows(IllegalArgumentException.class,
				() -> ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "sse")));
	}

	@Test
	void rejectsInvalidPort() {
		assertThrows(IllegalArgumentException.class, () -> ServerConfig
			.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN, "MCP_PORT", "abc")));
		assertThrows(IllegalArgumentException.class, () -> ServerConfig
			.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN, "MCP_PORT", "70000")));
	}

	@Test
	void toStringHidesToken() {
		ServerConfig config = ServerConfig.fromEnvironment(Map.of("MCP_TRANSPORT", "http", "MCP_AUTH_TOKEN", TOKEN));

		assertFalse(config.toString().contains(TOKEN));
	}

}
