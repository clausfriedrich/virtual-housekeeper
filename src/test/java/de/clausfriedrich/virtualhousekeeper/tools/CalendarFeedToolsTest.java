package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeed;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeeds;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeedsAccess;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class CalendarFeedToolsTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-07T11:00:00Z"), ZoneOffset.UTC);

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private CalendarFeeds feeds;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
		feeds = CalendarFeedsAccess.open(dataDir, url -> {
			if (url.contains("broken")) {
				throw new IllegalStateException("HTTP 404");
			}
			return CalendarFeedsAccess.file(url.contains("private") ? "Geheim" : "Restmüll", "2027-01-08");
		}, null, CLOCK, ZoneId.of("Europe/Berlin"));
		add("a", "Abfall", "https://cal.example/waste", true);
		add("b", "Privat", "https://cal.example/private", false);
		CalendarFeedsAccess.tick(feeds);
	}

	private void add(String id, String name, String url, boolean ai) {
		feeds.save(new CalendarFeed(id, name, url, false, ai, false, 1, LocalTime.of(18, 0)));
	}

	private CallToolResult call(Map<String, Object> args) {
		return new CalendarFeedTools(registry, feeds, McpJsonDefaults.getMapper()).specification()
			.callHandler()
			.apply(null, CallToolRequest.builder().name(CalendarFeedTools.LIST).arguments(args).build());
	}

	private static String text(CallToolResult r) {
		return ((TextContent) r.content().get(0)).text();
	}

	@Test
	void givesOnlyReleasedCalendarsAndNoAddress() {
		String json = text(call(Map.of()));
		assertTrue(json.contains("\"title\":\"Restmüll\",\"firstDay\":\"2027-01-08\",\"lastDay\":\"2027-01-08\""), json);
		assertTrue(json.contains("\"complete\":true"), json);
		assertFalse(json.contains("Geheim") || json.contains("Privat") || json.contains("cal.example"), json);

		CallToolResult hidden = call(Map.of("calendars", List.of("Privat")));
		assertTrue(hidden.isError());
		assertTrue(text(hidden).contains("Available: Abfall."), text(hidden));
		assertFalse(text(call(Map.of("from", "2027-01-09", "to", "2027-01-10"))).contains("Restmüll"));
	}

	@Test
	void saysWhenACalendarCannotBeRead() {
		add("c", "Kaputt", "https://cal.example/broken", true);
		CalendarFeedsAccess.tick(feeds);
		String json = text(call(Map.of()));
		assertTrue(json.contains("\"complete\":false") && json.contains("\"error\":\"HTTP 404\""), json);
	}

	@Test
	void refusesWrongDaysAndNeedsMcpAccess() {
		assertTrue(call(Map.of("from", "morgen")).isError());
		assertTrue(call(Map.of("from", "2027-01-09", "to", "2027-01-08")).isError());
		assertTrue(call(Map.of("from", "2030-01-01")).isError());
		registry.updateGlobal(new GlobalSettings(false, false, null));
		assertTrue(call(Map.of()).isError());
	}

}
