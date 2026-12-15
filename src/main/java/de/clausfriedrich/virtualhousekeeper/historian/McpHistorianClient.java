package de.clausfriedrich.virtualhousekeeper.historian;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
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
 * Calls the tools {@code get_statistics} and {@code get_counter_delta} of the CCU-Historian's MCP server. The connection is made
 * when first needed and made again after an error.
 */
public final class McpHistorianClient implements HistorianClient {

	static final String TOOL = "get_statistics";

	static final String COUNTER_TOOL = "get_counter_delta";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final HistorianConfig config;

	private McpSyncClient client;

	public McpHistorianClient(HistorianConfig config) {
		this.config = config;
	}

	@Override
	public synchronized Map<Long, Statistics> statistics(List<Long> ids, int hours) {
		String text = call(TOOL, Map.of("ids", ids, "begin", "-" + hours + "h"));
		return text == null ? Map.of() : parse(text);
	}

	@Override
	public synchronized Map<Long, List<Bucket>> series(List<Long> ids, Instant begin, String interval) {
		String text = call(TOOL, Map.of("ids", ids, "begin", begin.toString(), "interval", interval));
		return text == null ? Map.of() : parseSeries(text);
	}

	@Override
	public synchronized Map<Long, List<Bucket>> counterDeltas(List<Long> ids, Instant begin, String interval) {
		String text = call(COUNTER_TOOL, Map.of("ids", ids, "begin", begin.toString(), "interval", interval));
		return text == null ? Map.of() : parseSeries(text);
	}

	/** Calls a tool; {@code null} if the data points have no values. */
	private String call(String tool, Map<String, Object> arguments) {
		try {
			if (client == null) {
				client = connect();
			}
			CallToolResult result = client.callTool(CallToolRequest.builder().name(tool).arguments(arguments).build());
			String text = result.content().isEmpty() || !(result.content().get(0) instanceof TextContent t) ? ""
					: t.text();
			if (Boolean.TRUE.equals(result.isError())) {
				// "has no values" is an answer, not an error of the connection.
				if (text.contains("has no values")) {
					return null;
				}
				throw new IllegalStateException("CCU-Historian: " + text);
			}
			return text;
		}
		catch (RuntimeException e) {
			close();
			throw e;
		}
	}

	/**
	 * Reads the intervals of {@code get_statistics} or {@code get_counter_delta}: per data point a list
	 * of intervals with {@code begin}, {@code end} and either {@code count}, {@code min}, {@code max},
	 * {@code mean}, {@code last} or {@code values}, {@code delta}.
	 */
	static Map<Long, List<Bucket>> parseSeries(String json) {
		Map<Long, List<Bucket>> result = new LinkedHashMap<>();
		JsonNode root = JSON.readTree(json);
		for (JsonNode dp : root.path("dataPoints")) {
			List<Bucket> buckets = new ArrayList<>();
			for (JsonNode i : dp.path("intervals")) {
				long count = i.has("values") ? i.path("values").asLong(0) : i.path("count").asLong(0);
				buckets.add(new Bucket(OffsetDateTime.parse(i.path("begin").asString()).toInstant(),
						OffsetDateTime.parse(i.path("end").asString()).toInstant(), count,
						number(i.get("min")), number(i.get("max")), number(i.get("mean")), number(i.get("last")),
						number(i.get("delta"))));
			}
			result.put(dp.path("id").asLong(), buckets);
		}
		return result;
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
