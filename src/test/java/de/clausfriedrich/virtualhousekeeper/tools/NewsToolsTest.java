package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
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

	private NewsService news;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
		ZoneId zone = ZoneId.of("Europe/Berlin");
		news = NewsServiceAccess.withFeed(dataDir,
				new NewsFeed("Tagesschau", "Inland", "https://a.example/rss", true, true), XML, CLOCK, zone);
		tools = new NewsTools(registry, news, zone, McpJsonDefaults.getMapper());
	}

	@AfterEach
	void close() {
		news.close();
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
	void searchesWithoutTheText() {
		assertEquals("{\"total\":1,\"returned\":1,\"items\":[{\"id\":1,\"source\":\"Tagesschau\","
				+ "\"sections\":[\"Inland\"],\"title\":\"Weihnachten\",\"summary\":\"Text\","
				+ "\"link\":\"https://a.example/1\",\"top\":true,\"published\":\"2026-12-25T23:30+01:00\","
				+ "\"textStatus\":\"complete\"}]}",
				text(call(NewsTools.SEARCH, Map.of("from", "2026-12-24", "to", "2026-12-25", "topOnly", true))));
		assertTrue(text(call(NewsTools.SEARCH, Map.of("query", "artikeltext"))).contains("\"total\":2"));
	}

	@Test
	void givesTheArticle() {
		String answer = text(call(NewsTools.GET, Map.of("id", 1)));
		assertTrue(answer.contains("\"text\":\"Der Artikeltext"), answer);
		assertTrue(answer.contains("\"guid\":\"1\"") && answer.contains("\"fetched\":\"2026-12-28T11:00+01:00\""), answer);
		assertTrue(call(NewsTools.GET, Map.of("id", 99)).isError());
		assertTrue(call(NewsTools.GET, Map.of()).isError());
	}

	@Test
	void limitsTheAnswer() {
		String answer = text(call(NewsTools.SEARCH, Map.of("maxItems", 1)));
		assertTrue(answer.contains("\"total\":2,\"returned\":1"), answer);
		assertTrue(answer.contains("Danach"), "the newest one: " + answer);
	}

	@Test
	void listsTheFeeds() {
		String answer = text(call(NewsTools.FEEDS, Map.of()));
		assertTrue(answer.startsWith("{\"intervalMinutes\":30,\"itemsInArchive\":2,\"databaseBytes\":"), answer);
		assertTrue(answer.endsWith("\"textsBySource\":{\"Tagesschau\":{\"complete\":2}},\"feeds\":[{"
				+ "\"source\":\"Tagesschau\",\"section\":\"Inland\",\"url\":\"https://a.example/rss\",\"active\":true,"
				+ "\"top\":true,\"lastSuccess\":\"2026-12-28T11:00+01:00\",\"failing\":false,\"items\":2}]}"), answer);
	}

	@Test
	void errors() {
		assertTrue(call(NewsTools.SEARCH, Map.of("from", "gestern")).isError());
		assertTrue(call(NewsTools.SEARCH, Map.of("from", "2026-12-26", "to", "2026-12-25")).isError());
		assertTrue(call(NewsTools.SEARCH, Map.of("maxItems", 501)).isError());
		assertTrue(call(NewsTools.SEARCH, Map.of("query", "\"-\"")).isError());
		registry.updateGlobal(new GlobalSettings(false, false, null));
		for (String tool : List.of(NewsTools.SEARCH, NewsTools.GET, NewsTools.FEEDS)) {
			assertTrue(call(tool, Map.of("id", 1)).isError(), "MCP access is off");
		}
	}

}
