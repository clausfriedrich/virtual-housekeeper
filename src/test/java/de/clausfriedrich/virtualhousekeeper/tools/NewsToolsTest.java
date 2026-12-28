package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.news.NewsFeed;
import de.clausfriedrich.virtualhousekeeper.news.NewsService;
import de.clausfriedrich.virtualhousekeeper.news.NewsServiceAccess;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class NewsToolsTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-28T10:00:00Z"), ZoneOffset.UTC);

	private static final String XML = """
			<rss><channel>
			<item><guid>1</guid><link>https://a.example/1</link><title>Weihnachten</title><description>Text</description>
			<pubDate>Fri, 25 Dec 2026 23:30:00 +0100</pubDate></item>
			<item><link>https://a.example/2</link><title>Danach</title><pubDate>Sat, 26 Dec 2026 00:00:00 +0100</pubDate></item>
			</channel></rss>""";

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private NewsTools tools;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
		ZoneId zone = ZoneId.of("Europe/Berlin");
		NewsService news = NewsServiceAccess.withFeed(dataDir,
				new NewsFeed("Tagesschau", "Inland", "https://a.example/rss", true), XML, CLOCK, zone);
		tools = new NewsTools(registry, news, zone, McpJsonDefaults.getMapper());
	}

	private CallToolResult call(String name, Map<String, Object> args) {
		SyncToolSpecification spec = tools.specifications().stream().filter(s -> s.tool().name().equals(name)).findFirst()
			.orElseThrow();
		assertTrue(spec.tool().annotations().readOnlyHint());
		return spec.callHandler().apply(null, CallToolRequest.builder().name(name).arguments(args).build());
	}

	private static String text(CallToolResult r) {
		return ((TextContent) r.content().getFirst()).text();
	}

	@Test
	void listsTheNewsOfADay() {
		assertEquals("{\"retentionDays\":7,\"total\":1,\"returned\":1,\"items\":[{\"source\":\"Tagesschau\","
				+ "\"sections\":[\"Inland\"],\"title\":\"Weihnachten\",\"summary\":\"Text\","
				+ "\"link\":\"https://a.example/1\",\"id\":\"1\",\"published\":\"2026-12-25T23:30+01:00\","
				+ "\"fetched\":\"2026-12-28T11:00+01:00\"}]}",
				text(call(NewsTools.LIST, Map.of("from", "2026-12-24", "to", "2026-12-25"))));
	}

	@Test
	void limitsTheAnswer() {
		String answer = text(call(NewsTools.LIST, Map.of("maxItems", 1)));
		assertTrue(answer.contains("\"total\":2,\"returned\":1"), answer);
		assertTrue(answer.contains("Danach"), "the newest one: " + answer);
	}

	@Test
	void listsTheFeeds() {
		assertEquals("{\"intervalMinutes\":30,\"retentionDays\":7,\"itemsInArchive\":2,\"feeds\":[{"
				+ "\"source\":\"Tagesschau\",\"section\":\"Inland\",\"url\":\"https://a.example/rss\",\"active\":true,"
				+ "\"lastSuccess\":\"2026-12-28T11:00+01:00\",\"failing\":false,\"items\":2}]}",
				text(call(NewsTools.FEEDS, Map.of())));
	}

	@Test
	void errors() {
		assertTrue(call(NewsTools.LIST, Map.of("from", "gestern")).isError());
		assertTrue(call(NewsTools.LIST, Map.of("from", "2026-12-26", "to", "2026-12-25")).isError());
		assertTrue(call(NewsTools.LIST, Map.of("maxItems", 501)).isError());
		registry.updateGlobal(new GlobalSettings(false, false, null));
		assertTrue(call(NewsTools.LIST, Map.of()).isError(), "MCP access is off");
		assertTrue(call(NewsTools.FEEDS, Map.of()).isError(), "MCP access is off");
	}

}
