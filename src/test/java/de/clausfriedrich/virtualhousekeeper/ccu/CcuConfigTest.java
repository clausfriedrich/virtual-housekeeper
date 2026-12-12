package de.clausfriedrich.virtualhousekeeper.ccu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class CcuConfigTest {

	@Test
	void isDisabledWithoutUrl() {
		CcuConfig config = CcuConfig.fromEnvironment(Map.of());
		assertFalse(config.enabled());
		assertEquals("CcuConfig[disabled]", config.toString());
	}

	@Test
	void readsUrlAndCredentials() {
		CcuConfig config = CcuConfig.fromEnvironment(Map.of("CCU_URL", "https://ccu.example/ ",
				"CCU_USER", "housekeeper", "CCU_PASSWORD", "secret"));
		assertTrue(config.enabled());
		assertEquals("https://ccu.example", config.url().toString());
		assertEquals("housekeeper", config.user());
		assertFalse(config.toString().contains("secret"));
	}

	@Test
	void rejectsInvalidSettings() {
		assertThrows(IllegalArgumentException.class, () -> CcuConfig.fromEnvironment(Map.of("CCU_URL", "ccu.example")));
		assertThrows(IllegalArgumentException.class,
				() -> CcuConfig.fromEnvironment(Map.of("CCU_URL", "http://ccu", "CCU_USER", "housekeeper")));
	}

}
