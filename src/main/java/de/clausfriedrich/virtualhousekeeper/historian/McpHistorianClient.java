package de.clausfriedrich.virtualhousekeeper.historian;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls the tool {@code get_statistics} of the CCU-Historian's MCP server. The connection is made
 * when first needed and made again after an error.
 */
public final class McpHistorianClient implements HistorianClient {

	static final String TOOL = "get_statistics";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HistorianConfig config;

	private McpSyncClient client;

	public McpHistorianClient(HistorianConfig config) {
		this.config = config;
	}

	@Override
	public synchronized Map<Long, Statistics> statistics(List<Long> ids, int hours) {
		try {
			if (client == null) {
				client = connect();
			}
			CallToolResult result = client.callTool(CallToolRequest.builder()
				.name(TOOL)
				.arguments(Map.of("ids", ids, "begin", "-" + hours + "h"))
				.build());
			String text = result.content().isEmpty() || !(result.content().get(0) instanceof TextContent t) ? ""
					: t.text();
			if (Boolean.TRUE.equals(result.isError())) {
				// "has no values" is an answer, not an error of the connection.
				if (text.contains("has no values")) {
					return Map.of();
				}
				throw new IllegalStateException("CCU-Historian: " + text);
			}
			return parse(text);
		}
		catch (RuntimeException e) {
			close();
			throw e;
		}
	}

	/** Reads the answer of {@code get_statistics}: one interval per data point. */
	static Map<Long, Statistics> parse(String json) {
		Map<Long, Statistics> result = new LinkedHashMap<>();
		JsonNode root = JSON.readTree(json);
		for (JsonNode dp : root.path("dataPoints")) {
			JsonNode interval = dp.path("intervals").path(0);
			if (interval.path("count").asLong(0) == 0) {
				continue;
			}
			result.put(dp.path("id").asLong(), new Statistics(number(interval.get("min")),
					number(interval.get("max")), number(interval.get("mean"))));
		}
		return result;
	}

	private static BigDecimal number(JsonNode node) {
		return node == null || !node.isNumber() ? null : node.decimalValue();
	}

	private McpSyncClient connect() {
		HttpClientStreamableHttpTransport.Builder builder = HttpClientStreamableHttpTransport.builder(config.base())
			.endpoint(config.endpoint());
		if (config.token() != null) {
			builder.httpRequestCustomizer((request, method, endpoint, body, context) -> request
				.header("Authorization", "Bearer " + config.token()));
		}
		McpSyncClient c = McpClient.sync(builder.build()).requestTimeout(Duration.ofSeconds(20)).build();
		c.initialize();
		return c;
	}

	@Override
	public synchronized void close() {
		if (client != null) {
			try {
				client.close();
			}
			catch (RuntimeException e) {
				// nothing to do
			}
			client = null;
		}
	}

}
