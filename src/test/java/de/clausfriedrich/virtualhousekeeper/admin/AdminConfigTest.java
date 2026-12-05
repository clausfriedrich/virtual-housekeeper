package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AdminConfigTest {

	private static final String PASSWORD = "correct-horse-battery";

	@Test
	void disabledWithoutPassword() {
		AdminConfig config = AdminConfig.fromEnvironment(Map.of());

		assertFalse(config.enabled());
		assertEquals(Path.of("data"), config.dataDir());
	}

	@Test
	void defaults() {
		AdminConfig config = AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD));

		assertTrue(config.enabled());
		assertEquals("admin", config.user());
		assertEquals(PASSWORD, config.password());
		assertEquals("0.0.0.0", config.bindAddress());
		assertEquals(8080, config.httpPort());
		assertEquals(8443, config.httpsPort());
		assertEquals(8443, config.publicHttpsPort(), "public port defaults to the HTTPS port");
		assertEquals(Path.of("data", "tls"), config.tlsDirectory());
	}

	@Test
	void customValues() {
		AdminConfig config = AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD, "ADMIN_USER", "claus",
				"ADMIN_HTTP_PORT", "8081", "ADMIN_HTTPS_PORT", "8444", "ADMIN_PUBLIC_HTTPS_PORT", "443",
				"ADMIN_BIND_ADDRESS", "127.0.0.1", "DATA_DIR", "/data"));

		assertEquals("claus", config.user());
		assertEquals(8081, config.httpPort());
		assertEquals(8444, config.httpsPort());
		assertEquals(443, config.publicHttpsPort());
		assertEquals("127.0.0.1", config.bindAddress());
		assertEquals(Path.of("/data"), config.dataDir());
	}

	@Test
	void passwordMustNotBeTooShort() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", "short")));

		assertTrue(e.getMessage().contains("12"), e.getMessage());
	}

	@Test
	void rejectsInvalidPorts() {
		assertThrows(IllegalArgumentException.class,
				() -> AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD, "ADMIN_HTTP_PORT", "abc")));
		assertThrows(IllegalArgumentException.class,
				() -> AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD, "ADMIN_HTTPS_PORT", "0")));
		assertThrows(IllegalArgumentException.class, () -> AdminConfig
			.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD, "ADMIN_HTTP_PORT", "9000", "ADMIN_HTTPS_PORT", "9000")));
	}

	@Test
	void toStringHidesPassword() {
		AdminConfig config = AdminConfig.fromEnvironment(Map.of("ADMIN_PASSWORD", PASSWORD));

		assertFalse(config.toString().contains(PASSWORD));
	}

}
