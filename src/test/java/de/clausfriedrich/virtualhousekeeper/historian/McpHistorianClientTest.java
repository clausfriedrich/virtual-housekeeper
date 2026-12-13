package de.clausfriedrich.virtualhousekeeper.historian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Map;

import org.junit.jupiter.api.Test;

class McpHistorianClientTest {

	@Test
	void readsTheAnswerOfGetStatistics() {
		Map<Long, HistorianClient.Statistics> result = McpHistorianClient.parse("""
				{"timeZone":"Europe/Berlin","dataPoints":[
				{"id":32,"intervals":[{"count":558,"min":15.2,"max":17.4,"mean":16.9779}]},
				{"id":33,"intervals":[{"count":0}]}]}""");
		assertEquals(1, result.size());
		assertEquals(new BigDecimal("15.2"), result.get(32L).min());
		assertEquals(new BigDecimal("16.9779"), result.get(32L).mean());
	}

	@Test
	void configuration() {
		HistorianConfig c = HistorianConfig.fromEnvironment(Map.of("HISTORIAN_MCP_URL", "https://h.example:8443/mcp"));
		assertTrue(c.enabled());
		assertEquals("https://h.example:8443", c.base());
		assertEquals("/mcp", c.endpoint());
		assertEquals("/mcp", HistorianConfig.fromEnvironment(Map.of("HISTORIAN_MCP_URL", "http://h")).endpoint());
		assertFalse(HistorianConfig.fromEnvironment(Map.of()).enabled());
		assertThrows(IllegalArgumentException.class,
				() -> HistorianConfig.fromEnvironment(Map.of("HISTORIAN_MCP_URL", "ftp://h")));
	}

}
