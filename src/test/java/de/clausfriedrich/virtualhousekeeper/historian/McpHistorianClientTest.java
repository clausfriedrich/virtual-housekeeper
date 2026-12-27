package de.clausfriedrich.virtualhousekeeper.historian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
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
	void readsIntervalsOfStatisticsAndCounterDeltas() {
		Map<Long, List<HistorianClient.Bucket>> stats = McpHistorianClient.parseSeries("""
				{"dataPoints":[{"id":277,"intervals":[
				{"begin":"2026-12-15T03:00:00+01:00","end":"2026-12-15T04:00:00+01:00","count":23,"min":21.7,
				 "max":21.8,"mean":21.7251,"first":21.8,"last":21.7},
				{"begin":"2026-12-15T04:00:00+01:00","end":"2026-12-15T05:00:00+01:00","count":0}]}]}""");
		List<HistorianClient.Bucket> b = stats.get(277L);
		assertEquals(2, b.size());
		assertEquals(Instant.parse("2026-12-15T02:00:00Z"), b.get(0).begin());
		assertEquals(new BigDecimal("21.7251"), b.get(0).mean());
		assertEquals(new BigDecimal("21.7"), b.get(0).last());
		assertEquals(0, b.get(1).count());
		assertNull(b.get(1).mean());

		Map<Long, List<HistorianClient.Bucket>> deltas = McpHistorianClient.parseSeries("""
				{"dataPoints":[{"id":332,"intervals":[
				{"begin":"2026-12-15T03:00:00+01:00","end":"2026-12-15T04:00:00+01:00","delta":467.4,"values":9}]}]}""");
		assertEquals(new BigDecimal("467.4"), deltas.get(332L).get(0).delta());
		assertEquals(9, deltas.get(332L).get(0).count());
	}

	@Test
	void readsTheIncreaseOverTheWholePeriod() {
		Map<Long, BigDecimal> result = McpHistorianClient.parseDelta("""
				{"dataPoints":[{"id":1293,"startValue":0.3,"endValue":1.2,"totalDelta":0.9,"intervals":[
				{"begin":"2026-12-18T12:00:31.176+01:00","end":"2026-12-25T12:00:31.176+01:00","delta":0.9,"values":546}]},
				{"id":1294,"totalDelta":0,"intervals":[
				{"begin":"2026-12-18T12:00:31.176+01:00","end":"2026-12-25T12:00:31.176+01:00","delta":0,"values":0}]}]}""");
		assertEquals(Map.of(1293L, new BigDecimal("0.9")), result);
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

	@Test
	void readsTheAnswerOfSearchDatapoints() {
		List<HistorianClient.DataPoint> list = McpHistorianClient.parseDataPoints("""
				{"totalMatches":2,"returned":2,"dataPoints":[
				{"id":30,"iseName":"BidCos-RF.IEQ0207266:1.TEMPERATURE","displayName":"Aussen",
				 "function":"Umwelt","unit":"°C","type":"FLOAT"},
				{"id":1,"iseName":"SysVar.1386.VALUE","type":"ALARM"}]}""");
		assertEquals(2, list.size());
		assertEquals(new HistorianClient.DataPoint(30, "BidCos-RF.IEQ0207266:1.TEMPERATURE", "Aussen", null, "Umwelt",
				"°C", "FLOAT"), list.get(0));
		assertNull(list.get(1).displayName());
		assertNull(list.get(1).unit());
	}

	@Test
	void readsTheCourseOfADataPoint() {
		var samples = McpHistorianClient.parseTimeseries("""
				{"totalValues":2,"values":[
				{"timestamp":"2026-12-25T14:42:34.865+01:00","value":1,"label":"true","state":10},
				{"timestamp":"2026-12-25T14:43:20.865+01:00","value":0,"label":"false","state":0}]}""");
		assertEquals(java.time.Instant.parse("2026-12-25T13:42:34.865Z"), samples.get(0).time());
		assertTrue(samples.get(0).good());
		assertFalse(samples.get(1).good());
		assertThrows(IllegalStateException.class, () -> McpHistorianClient.parseTimeseries("{}"));
	}

	@Test
	void readsTheLatestValues() {
		var latest = McpHistorianClient.parseLatest("""
				{"dataPoints":[{"id":56,"iseName":"BidCos-RF.X:1.MOTION","displayName":"Flur OG","type":"BOOL",
				"value":1,"timestamp":"2026-12-26T11:12:15.853+01:00"},{"id":57,"iseName":"BidCos-RF.Y:1.MOTION"}]}""");
		assertEquals("Flur OG", latest.get(0).dataPoint().displayName());
		assertEquals(1, latest.get(0).value().intValue());
		assertEquals(null, latest.get(1).time());
	}

}
