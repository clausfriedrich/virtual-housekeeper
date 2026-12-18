package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarException;
import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarClient;
import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarConfig;
import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarConfig.Access;
import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendars;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class ExtraCalendarToolsTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T07:30:00Z"), ZoneOffset.UTC);

	/** Entries in memory. */
	private static final class Fake implements ExtraCalendarClient {

		final List<CalendarEntry> entries = new ArrayList<>();

		String failure;

		@Override
		public List<CalendarEntry> entries(Instant from, Instant to) {
			if (failure != null) {
				throw new CalendarException(failure);
			}
			return List.copyOf(entries);
		}

		@Override
		public CalendarEntry create(CalendarEntry e) {
			CalendarEntry saved = new CalendarEntry(e.uid(), "/cal/" + e.uid() + ".ics", "\"1\"", e.title(),
					e.description(), e.allDay(), e.firstDay(), e.endDay(), e.start(), e.end(), false);
			entries.add(saved);
			return saved;
		}

		@Override
		public CalendarEntry update(CalendarEntry entry) {
			throw new AssertionError();
		}

		@Override
		public void delete(CalendarEntry entry) {
			entries.removeIf(e -> e.uid().equals(entry.uid()));
		}

		@Override
		public Raw get(String href) {
			throw new AssertionError();
		}

		@Override
		public String replace(String href, String text, String etag) {
			throw new AssertionError();
		}

	}

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private final Map<String, Fake> fakes = new LinkedHashMap<>();

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
		registry.grantAiWrite("test");
	}

	private Map<String, SyncToolSpecification> tools(Map<String, Access> config) {
		ExtraCalendars calendars = new ExtraCalendars(new ExtraCalendarConfig(config), name -> {
			Fake f = new Fake();
			fakes.put(name, f);
			return f;
		}, CLOCK, BERLIN);
		Map<String, SyncToolSpecification> specs = new LinkedHashMap<>();
		for (SyncToolSpecification s : new ExtraCalendarTools(registry, calendars, CLOCK, McpJsonDefaults.getMapper())
			.specifications()) {
			specs.put(s.tool().name(), s);
		}
		return specs;
	}

	private static CallToolResult call(Map<String, SyncToolSpecification> specs, String name, Map<String, Object> args) {
		return specs.get(name).callHandler().apply(null, CallToolRequest.builder().name(name).arguments(args).build());
	}

	private static String text(CallToolResult result) {
		return ((TextContent) result.content().get(0)).text();
	}

	@Test
	void offersWritingAndDeletingOnlyWhereAllowed() {
		assertEquals(List.of(ExtraCalendarTools.LIST), List.copyOf(tools(Map.of("Arbeit", Access.READ)).keySet()));
		assertEquals(List.of(ExtraCalendarTools.LIST, ExtraCalendarTools.CREATE, ExtraCalendarTools.UPDATE),
				List.copyOf(tools(Map.of("Arbeit", Access.READ, "Privat", Access.WRITE)).keySet()));
		assertEquals(
				List.of(ExtraCalendarTools.LIST, ExtraCalendarTools.CREATE, ExtraCalendarTools.UPDATE,
						ExtraCalendarTools.DELETE),
				List.copyOf(tools(Map.of("Einkauf", Access.DELETE)).keySet()));
	}

	@Test
	void needsMcpAccess() {
		registry.updateGlobal(new GlobalSettings(false, false, null));
		CallToolResult r = call(tools(Map.of("Arbeit", Access.READ)), ExtraCalendarTools.LIST,
				Map.of("from", "2026-12-16", "to", "2026-12-17"));
		assertTrue(r.isError());
	}

	@Test
	void listsTheEntriesOfTheDaysAskedFor() {
		Map<String, SyncToolSpecification> specs = tools(Map.of("Privat", Access.WRITE));
		fakes.get("Privat").entries.add(CalendarEntry.timed("A", "Zahnarzt", "Karte mitnehmen",
				Instant.parse("2026-12-16T15:00:00Z"), Instant.parse("2026-12-16T16:00:00Z")));
		fakes.get("Privat").entries.add(CalendarEntry.allDay("B", "Besuch", "", LocalDate.of(2026, 12, 17),
				LocalDate.of(2026, 12, 18)));
		fakes.get("Privat").entries.add(CalendarEntry.timed("C", "Später", "", Instant.parse("2026-12-20T15:00:00Z"),
				Instant.parse("2026-12-20T16:00:00Z")));
		CallToolResult r = call(specs, ExtraCalendarTools.LIST, Map.of("from", "2026-12-16", "to", "2026-12-17"));
		assertFalse(r.isError() != null && r.isError(), text(r));
		String json = text(r);
		assertTrue(json.contains("\"calendar\":\"Privat\""), json);
		assertTrue(json.contains("\"mayWrite\":true"), json);
		assertTrue(json.contains("\"mayDelete\":false"), json);
		assertTrue(json.contains("\"start\":\"2026-12-16T16:00\""), json);
		assertTrue(json.contains("\"title\":\"Besuch\""), json);
		assertTrue(json.contains("\"lastDay\":\"2026-12-18\""), json);
		assertFalse(json.contains("Später"), json);
		assertTrue(json.contains("\"complete\":true"), json);
		assertFalse(json.contains("warning"), json);
	}

	@Test
	void saysClearlyWhenACalendarCannotBeRead() {
		Map<String, SyncToolSpecification> specs = tools(Map.of("Privat", Access.READ));
		fakes.get("Privat").failure = "The calendar refuses the login (HTTP 401); for iCloud an app-specific password "
				+ "is needed.";
		CallToolResult r = call(specs, ExtraCalendarTools.LIST, Map.of("from", "2026-12-16", "to", "2026-12-17"));
		String json = text(r);
		assertTrue(json.contains("\"complete\":false"), json);
		assertTrue(json.contains("\"warning\":\"Not readable: Privat."), json);
		assertTrue(json.contains("\"readable\":false"), json);
		assertTrue(json.contains("refuses the login"), json);
	}

	@Test
	void createsAnEntryMarkedAsWrittenByTheAi() {
		Map<String, SyncToolSpecification> specs = tools(Map.of("Arbeit", Access.READ, "Privat", Access.WRITE));
		CallToolResult r = call(specs, ExtraCalendarTools.CREATE, Map.of("calendar", "Privat", "title", "Friseur",
				"start", "2026-12-17T09:00", "end", "2026-12-17T10:00", "description", "Kurz"));
		assertFalse(r.isError() != null && r.isError(), text(r));
		CalendarEntry saved = fakes.get("Privat").entries.getFirst();
		assertEquals("Friseur", saved.title());
		assertEquals("Kurz\n\nCreated by the AI on 2026-12-16 08:30.", saved.description());

		CallToolResult refused = call(specs, ExtraCalendarTools.CREATE, Map.of("calendar", "Arbeit", "title", "x",
				"start", "2026-12-17T09:00", "end", "2026-12-17T10:00"));
		assertTrue(refused.isError());
		assertTrue(text(refused).contains("may only be read"), text(refused));
	}

	@Test
	void deletesWhereAllowed() {
		Map<String, SyncToolSpecification> specs = tools(Map.of("Einkauf", Access.DELETE));
		fakes.get("Einkauf").create(CalendarEntry.allDay("M", "Markt", "", LocalDate.of(2026, 12, 19),
				LocalDate.of(2026, 12, 19)));
		CallToolResult r = call(specs, ExtraCalendarTools.DELETE, Map.of("calendar", "Einkauf", "uid", "M"));
		assertFalse(r.isError() != null && r.isError(), text(r));
		assertTrue(fakes.get("Einkauf").entries.isEmpty());
	}

}
