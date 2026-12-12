package de.clausfriedrich.virtualhousekeeper.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;

class WebhookConfigTest {

	private static final Path DATA = Path.of("/data");

	@Test
	void disabledWithoutPort() {
		WebhookConfig config = WebhookConfig.fromEnvironment(Map.of(), DATA);
		assertFalse(config.enabled());
		assertEquals("WebhookConfig[disabled]", config.toString());
	}

	@Test
	void enabledWithPort() {
		WebhookConfig config = WebhookConfig.fromEnvironment(Map.of("REOLINK_WEBHOOK_PORT", " 8768 "), DATA);
		assertTrue(config.enabled());
		assertEquals(8768, config.port());
		assertEquals("0.0.0.0", config.bindAddress());
		assertEquals(DATA.resolve("logs").resolve("reolink-raw.log"), config.logFile());
	}

	@Test
	void bindAddressCanBeSet() {
		WebhookConfig config = WebhookConfig.fromEnvironment(
				Map.of("REOLINK_WEBHOOK_PORT", "8768", "REOLINK_WEBHOOK_BIND_ADDRESS", "192.168.0.10"), DATA);
		assertEquals("192.168.0.10", config.bindAddress());
	}

	@Test
	void rejectsInvalidPort() {
		assertThrows(IllegalArgumentException.class,
				() -> WebhookConfig.fromEnvironment(Map.of("REOLINK_WEBHOOK_PORT", "abc"), DATA));
		assertThrows(IllegalArgumentException.class,
				() -> WebhookConfig.fromEnvironment(Map.of("REOLINK_WEBHOOK_PORT", "0"), DATA));
		assertThrows(IllegalArgumentException.class,
				() -> WebhookConfig.fromEnvironment(Map.of("REOLINK_WEBHOOK_PORT", "70000"), DATA));
	}

}
