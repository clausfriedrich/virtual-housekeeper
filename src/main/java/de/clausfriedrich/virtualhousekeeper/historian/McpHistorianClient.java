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
 * Calls the tools {@code get_statistics}, {@code get_counter_delta}, {@code get_timeseries} and
 * {@code search_datapoints} of the CCU-Historian's MCP server. The connection is
 * made when first needed and made again after an error.
 */
public final class McpHistorianClient implements HistorianClient {

	static final String TOOL = "get_statistics";

	static final String COUNTER_TOOL = "get_counter_delta";

	static final String TIMESERIES_TOOL = "get_timeseries";

	static final String SEARCH_TOOL = "search_datapoints";

	/** Largest {@code limit} the tool {@code search_datapoints} takes. */
	static final int SEARCH_LIMIT = 500;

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
	public synchronized Map<Long, BigDecimal> counterDelta(List<Long> ids, int hours) {
		String text = call(COUNTER_TOOL, Map.of("ids", ids, "begin", "-" + hours + "h"));
		return text == null ? Map.of() : parseDelta(text);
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

	/**
	 * {@code search_datapoints} returns at most {@value #SEARCH_LIMIT} matches and has no paging. If
	 * there are more, the data points are fetched once more per interface (the part of the ISE name
	 * before the first dot, e.g. {@code HmIP-RF}, {@code SysVar}), and all answers are merged.
	 */
	@Override
	public synchronized List<DataPoint> dataPoints() {
		Map<Long, DataPoint> all = new LinkedHashMap<>();
		JsonNode first = JSON.readTree(nonNull(call(SEARCH_TOOL, Map.of("limit", SEARCH_LIMIT))));
		parseDataPoints(first).forEach(d -> all.put(d.id(), d));
		if (first.path("totalMatches").asLong(0) > all.size()) {
			List<String> interfaces = all.values().stream().map(d -> iface(d.iseName())).distinct().toList();
			for (String i : interfaces) {
				JsonNode answer = JSON.readTree(nonNull(call(SEARCH_TOOL, Map.of("device", i, "limit", SEARCH_LIMIT))));
				parseDataPoints(answer).stream()
					.filter(d -> iface(d.iseName()).equals(i))
					.forEach(d -> all.putIfAbsent(d.id(), d));
			}
		}
		return new ArrayList<>(all.values());
	}

	@Override
	public synchronized List<Sample> timeseries(long id, Instant begin, int limit) {
		String text = call(TIMESERIES_TOOL, Map.of("id", id, "begin", begin.toString(), "limit", limit));
		return text == null ? List.of() : parseTimeseries(text);
	}

	/** Reads the answer of {@code get_timeseries}. */
	static List<Sample> parseTimeseries(String json) {
		JsonNode values = JSON.readTree(json).path("values");
		if (!values.isArray()) {
			throw new IllegalStateException("CCU-Historian: answer without values");
		}
		List<Sample> result = new ArrayList<>();
		for (JsonNode v : values) {
			result.add(new Sample(OffsetDateTime.parse(v.path("timestamp").asString()).toInstant(),
					number(v.get("value")), v.path("state").asInt(0)));
		}
		return result;
	}

	@Override
	public synchronized List<LatestValue> presenceSensors() {
		Map<Long, LatestValue> all = new LinkedHashMap<>();
		for (String kind : List.of("MOTION", "PRESENCE_DETECTION_STATE", "STATE")) {
			parseLatest(nonNull(call(SEARCH_TOOL,
					Map.of("text", kind, "includeLatestValue", true, "limit", SEARCH_LIMIT)))).stream()
				.filter(l -> l.dataPoint().iseName().endsWith("." + kind) && !l.dataPoint().iseName().startsWith("SysVar."))
				.forEach(l -> all.putIfAbsent(l.dataPoint().id(), l));
		}
		return List.copyOf(all.values());
	}

	/** Reads the answer of {@code search_datapoints} with {@code includeLatestValue}. */
	static List<LatestValue> parseLatest(String json) {
		JsonNode root = JSON.readTree(json);
		Map<Long, JsonNode> nodes = new LinkedHashMap<>();
		root.path("dataPoints").forEach(n -> nodes.put(n.path("id").asLong(), n));
		return parseDataPoints(root).stream().map(d -> {
			JsonNode n = nodes.get(d.id());
			String time = text(n, "timestamp", null);
			return new LatestValue(d, time == null ? null : OffsetDateTime.parse(time).toInstant(),
					number(n.get("value")));
		}).toList();
	}

	private static String iface(String iseName) {
		int dot = iseName.indexOf('.');
		return dot < 0 ? iseName : iseName.substring(0, dot);
	}

	private static String nonNull(String text) {
		return text == null || text.isBlank() ? "{}" : text;
	}

	/** Reads the answer of {@code search_datapoints}. */
	static List<DataPoint> parseDataPoints(String json) {
		return parseDataPoints(JSON.readTree(json));
	}

	private static List<DataPoint> parseDataPoints(JsonNode root) {
		List<DataPoint> result = new ArrayList<>();
		for (JsonNode dp : root.path("dataPoints")) {
			if (!dp.path("id").isNumber()) {
				continue;
			}
			result.add(new DataPoint(dp.path("id").asLong(), text(dp, "iseName", ""), text(dp, "displayName", null),
					text(dp, "room", null), text(dp, "function", null), text(dp, "unit", null),
					text(dp, "type", null)));
		}
		return result;
	}

	private static String text(JsonNode node, String field, String fallback) {
		JsonNode value = node.get(field);
		return value == null || !value.isString() || value.asString().isBlank() ? fallback : value.asString();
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

	/** Reads the answer of {@code get_counter_delta} without {@code interval}: one interval per data point. */
	static Map<Long, BigDecimal> parseDelta(String json) {
		Map<Long, BigDecimal> result = new LinkedHashMap<>();
		parseSeries(json).forEach((id, buckets) -> {
			if (!buckets.isEmpty() && buckets.get(0).count() > 0 && buckets.get(0).delta() != null) {
				result.put(id, buckets.get(0).delta());
			}
		});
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
