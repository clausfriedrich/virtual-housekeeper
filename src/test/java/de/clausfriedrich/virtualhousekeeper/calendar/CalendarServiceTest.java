package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarMark;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarSlots;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarSymbol;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.TemperatureDuration;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.WindowTimes;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class CalendarServiceTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final LocalDate DAY = LocalDate.of(2026, 12, 14); // a Monday

	private static final class TestClock extends Clock {

		Instant now;

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

	/** The calendar in memory. */
	private static final class FakeCalendar implements CalDavClient {

		final List<CalendarEntry> entries = new ArrayList<>();

		boolean down;

		Instant lastFrom;

		Instant lastTo;

		@Override
		public List<CalendarEntry> entries(Instant from, Instant to) {
			if (down) {
				throw new CalendarException("not reachable");
			}
			lastFrom = from;
			lastTo = to;
			return List.copyOf(entries);
		}

		@Override
		public CalendarEntry create(CalendarEntry entry) {
			CalendarEntry saved = entry.withLocation("/cal/" + entry.uid() + ".ics", "\"1\"");
			entries.add(saved);
			return saved;
		}

		@Override
		public CalendarEntry update(CalendarEntry entry) {
			if (down) {
				throw new CalendarException("not reachable");
			}
			entries.removeIf(e -> e.uid().equals(entry.uid()));
			entries.add(entry);
			return entry;
		}

		@Override
		public void delete(CalendarEntry entry) {
			entries.removeIf(e -> e.uid().equals(entry.uid()));
		}

	}

	@TempDir
	Path dataDir;

	private final TestClock clock = new TestClock();

	private final FakeCalendar fake = new FakeCalendar();

	private VariableRegistry registry;

	private TriggerRepository triggers;

	private CalendarService service;

	private static Instant at(LocalDate date, int hour, int minute) {
		return LocalDateTime.of(date, LocalTime.of(hour, minute)).atZone(BERLIN).toInstant();
	}

	@BeforeEach
	void setUp() {
		clock.now = at(DAY, 12, 0);
		List<VariableDefinition> definitions = new ArrayList<>(Variables.builtIn());
		definitions.add(new VariableDefinition("eg.wohnen", "Living", VariableType.BOOLEAN, null, true,
				Visibility.PUBLIC, "false", null));
		registry = VariableRegistry.open(dataDir, definitions, clock);
		triggers = TriggerRepository.open(dataDir, registry);
		triggers.save(new Trigger("wohnen", "Erdgeschoss Wohnen", true, false, false,
				EnumSet.of(DayOfWeek.TUESDAY), "eg.wohnen", "true", "",
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(19, 0), 0, 0),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(21, 0), 0, 0), null,
				Condition.parseLines("presence.simulation on"), true));
		service = newService();
		service.saveSettings(new CalendarSettings(Map.of("Urlaub", Variables.PRESENCE_SIMULATION), null, true));
	}

	private CalendarService newService() {
		return new CalendarService(fake, "Family", dataDir, triggers, registry, date -> Optional.empty(), clock, BERLIN);
	}

	private String simulation() {
		return registry.get(Variables.PRESENCE_SIMULATION).orElseThrow().value().value();
	}

	@Test
	void classifiesEntries() {
		fake.entries.add(CalendarEntry.timed("1", "tr: erdgeschoss wohnen", "", at(DAY, 19, 0), at(DAY, 21, 0)));
		fake.entries.add(CalendarEntry.timed("2", "TR: Keller", "", at(DAY, 19, 0), at(DAY, 21, 0)));
		fake.entries.add(CalendarEntry.allDay("3", "TR: Erdgeschoss Wohnen", "", DAY, DAY));
		fake.entries.add(CalendarEntry.allDay("4", "urlaub", "", DAY, DAY));
		fake.entries.add(CalendarEntry.allDay("5", "Geplant", "", DAY, DAY));
		fake.entries.add(CalendarEntry.timed("6", "Zahnarzt", "", at(DAY, 9, 0), at(DAY, 10, 0)));
		service.refresh();
		List<CalendarService.Kind> kinds = service.entries().stream().map(e -> service.classify(e).kind()).toList();
		assertEquals(List.of(CalendarService.Kind.IGNORED, CalendarService.Kind.DAY_STATUS,
				CalendarService.Kind.PLANNED, CalendarService.Kind.INFO, CalendarService.Kind.TRIGGER,
				CalendarService.Kind.IGNORED), kinds);
		assertEquals(1, service.slots(DAY).size());
		assertEquals("wohnen", service.slots(DAY).getFirst().triggerId());
		List<String> warnings = service.status().warnings();
		assertTrue(warnings.stream().anyMatch(w -> w.contains("names no trigger")), warnings.toString());
		assertTrue(warnings.stream().anyMatch(w -> w.contains("all-day")), warnings.toString());
	}

	private void useSymbol(CalendarSymbol symbol) {
		Trigger t = triggers.get("wohnen").orElseThrow();
		triggers.save(new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(), t.conditions(), t.calendar(),
				t.onOverview(), symbol));
	}

	private CalendarService.Classified classify(String title) {
		return service.classify(CalendarEntry.timed("1", title, "", at(DAY, 19, 0), at(DAY, 21, 0)));
	}

	@Test
	void aSymbolMarksATriggerEntryLikeTr() {
		useSymbol(CalendarSymbol.THERMOMETER);
		for (String title : List.of("🌡\uFE0F Erdgeschoss Wohnen", "🌡 erdgeschoss wohnen", "🌡\uFE0FErdgeschoss Wohnen",
				"💡 Erdgeschoss Wohnen", "TR: Erdgeschoss Wohnen")) {
			assertEquals("wohnen", classify(title).target(), title);
		}
		assertEquals(CalendarService.Kind.INFO, classify("Erdgeschoss Wohnen").kind(), "the name alone plays nothing");
		assertEquals(CalendarService.Kind.INFO, classify("🎄 Erdgeschoss Wohnen").kind(), "not a symbol of the list");
		assertEquals(CalendarService.Kind.IGNORED, classify("🌡\uFE0F Keller").kind(), "misspelled");
		assertEquals(CalendarService.Kind.INFO, classify("🔥 Grillen").kind(), "no trigger uses this symbol");
		assertEquals(CalendarService.Kind.IGNORED, service
			.classify(CalendarEntry.allDay("1", "🌡\uFE0F Erdgeschoss Wohnen", "", DAY, DAY)).kind());
	}

	@Test
	void aDayStatusMayStartWithASymbol() {
		useSymbol(CalendarSymbol.HOUSE);
		service.saveSettings(new CalendarSettings(Map.of("🏠 Urlaub", Variables.PRESENCE_SIMULATION), null, true));
		assertEquals(CalendarService.Kind.DAY_STATUS,
				service.classify(CalendarEntry.allDay("1", "🏠 Urlaub", "", DAY, DAY)).kind());
		assertEquals("🏠 Urlaub", service.create("🏠 Urlaub", null, null, DAY, DAY, "").title());
	}

	@Test
	void writesTheSymbolAndDoesNotPlanAnOldTrEntryTwice() {
		useSymbol(CalendarSymbol.WATER);
		LocalDate next = DAY.plusDays(1);
		assertEquals("💧 Erdgeschoss Wohnen", service.create("💧 erdgeschoss wohnen", LocalDateTime.of(DAY, LocalTime.of(19, 0)),
				LocalDateTime.of(DAY, LocalTime.of(20, 0)), null, null, "").title());
		fake.entries.clear();
		fake.entries.add(CalendarEntry.timed("old", "TR: Erdgeschoss Wohnen", "", at(next, 8, 0), at(next, 9, 0)));
		clock.now = at(DAY, 18, 0);
		service.tick();
		assertEquals(List.of("TR: Erdgeschoss Wohnen", "Geplant"),
				fake.entries.stream().map(CalendarEntry::title).toList());
	}

	@Test
	void thePlanningWritesTheSymbolAndItSurvivesARestart() {
		useSymbol(CalendarSymbol.WATER);
		triggers = TriggerRepository.open(dataDir, registry);
		service = newService();
		clock.now = at(DAY, 18, 0);
		service.tick();
		assertEquals("💧 Erdgeschoss Wohnen", fake.entries.getFirst().title());
		assertEquals("wohnen", service.slots(DAY.plusDays(1)).getFirst().triggerId());
	}

	@Test
	void readsFromAWeekAgoToFourWeeksAhead() {
		service.refresh();
		assertEquals(DAY.minusDays(7).atStartOfDay(BERLIN).toInstant(), fake.lastFrom);
		assertEquals(DAY.plusDays(29).atStartOfDay(BERLIN).toInstant(), fake.lastTo);
	}

	@Test
	void dayStatusOnEachDayAndOffAfterTheLast() {
		fake.entries.add(CalendarEntry.allDay("u", "Urlaub", "", DAY, DAY.plusDays(1)));
		service.tick();
		assertEquals("true", simulation());
		assertEquals(ChangeSource.CALENDAR, registry.get(Variables.PRESENCE_SIMULATION).orElseThrow().value().source());

		registry.set(Variables.PRESENCE_SIMULATION, "false", ChangeSource.CCU);
		clock.now = at(DAY, 23, 0);
		service.tick();
		assertEquals("false", simulation(), "a manual switch-off holds until midnight");

		// After a restart on the same day nothing is set again.
		service = newService();
		service.tick();
		assertEquals("false", simulation());

		clock.now = at(DAY.plusDays(1), 0, 0);
		service.tick();
		assertEquals("true", simulation(), "on again on the next day of the entry");

		clock.now = at(DAY.plusDays(2), 0, 0);
		service.tick();
		assertEquals("false", simulation(), "off after the last day");
	}

	@Test
	void nothingIsSetBeforeTheCalendarWasRead() {
		fake.down = true;
		service.tick();
		assertEquals("false", simulation());
		assertTrue(service.status().warnings().getFirst().contains("not readable"));
	}

	@Test
	void plansTheNextDayAt18() {
		clock.now = at(DAY, 17, 59);
		service.tick();
		assertTrue(fake.entries.isEmpty());
		clock.now = at(DAY, 18, 0);
		service.tick();
		assertEquals(2, fake.entries.size(), fake.entries.toString());
		CalendarEntry tr = fake.entries.stream().filter(e -> !e.allDay()).findFirst().orElseThrow();
		assertEquals("TR: Erdgeschoss Wohnen", tr.title());
		assertEquals(at(DAY.plusDays(1), 19, 0), tr.start());
		assertEquals(at(DAY.plusDays(1), 21, 0), tr.end());
		assertTrue(fake.entries.stream().anyMatch(e -> e.allDay() && e.title().equals("Geplant")
				&& e.covers(DAY.plusDays(1))));
		clock.now = at(DAY, 20, 0);
		service.tick();
		assertEquals(2, fake.entries.size(), "planned once");
	}

	@Test
	void aPlannedDayIsLeftAlone() {
		fake.entries.add(CalendarEntry.allDay("p", "geplant", "by the AI", DAY.plusDays(1), DAY.plusDays(1)));
		clock.now = at(DAY, 18, 30);
		service.tick();
		assertEquals(1, fake.entries.size());
	}

	/** Plans the next day (standard: 19:00 to 21:00) with this forecast; returns the trigger entry. */
	private CalendarEntry planned(String temperature) {
		Trigger t = triggers.get("wohnen").orElseThrow();
		triggers.save(new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(), t.conditions(), true, false, null,
				new TemperatureDuration(new BigDecimal("20"), new BigDecimal("5"), 60, 180)));
		service.useTemperatures(date -> date.equals(DAY.plusDays(1)) && temperature != null
				? Optional.of(new BigDecimal(temperature)) : Optional.empty());
		clock.now = at(DAY, 18, 0);
		service.tick();
		assertEquals(t.end(), triggers.get("wohnen").orElseThrow().end(), "the trigger itself stays as it is");
		return fake.entries.stream().filter(e -> !e.allDay()).findFirst().orElseThrow();
	}

	@Test
	void aHotDayGetsALongerEntry() {
		CalendarEntry e = planned("24.0");
		assertEquals(at(DAY.plusDays(1), 19, 0), e.start());
		assertEquals(at(DAY.plusDays(1), 21, 24), e.end());
		assertTrue(e.description().endsWith("\nDuration 144 min instead of 120 min: up to 24 °C forecast, +20 % "
				+ "(5 % per degree from 20 °C)."), e.description());
	}

	@Test
	void aColdDayStillGetsTheShortestDuration() {
		CalendarEntry e = planned("-5");
		assertEquals(at(DAY.plusDays(1), 20, 0), e.end());
		assertTrue(e.description().contains("raised to the shortest duration"), e.description());
	}

	@Test
	void withoutAForecastTheNormalDurationApplies() {
		CalendarEntry e = planned(null);
		assertEquals(at(DAY.plusDays(1), 21, 0), e.end());
		assertTrue(e.description().contains("Normal duration of 120 min: no temperature forecast."), e.description());
	}

	@Test
	void standardTimesIncludeTheOffsetButNoScatter() {
		Trigger t = new Trigger("wohnen", "Erdgeschoss Wohnen", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"eg.wohnen", "true", "", new TimePoint(TimePoint.Kind.TIME, LocalTime.of(19, 0), 15, 20),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(21, 0), -30, 30), null,
				Condition.parseLines("presence.simulation on"), true);
		WindowTimes.Times times = service.standardTimes(t, DAY);
		assertEquals(at(DAY, 19, 15), times.start());
		assertEquals(at(DAY, 20, 30), times.end());
	}

	@Test
	void noEntryIsPlannedWhenTheEndLiesBeforeTheStartOnlyInSummer() {
		SunTimesSource sun = SunTimesSource.calculated(Optional.of(new Location(52.52, 13.405)), BERLIN);
		service = new CalendarService(fake, "Family", dataDir, triggers, registry, sun, clock, BERLIN);
		triggers.save(new Trigger("wohnen", "Erdgeschoss Wohnen", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"eg.wohnen", "true", "", new TimePoint(TimePoint.Kind.SUNSET, null, 60, 0),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(22, 30), 0, 0), null,
				Condition.parseLines("presence.simulation on"), true));
		LocalDate june = LocalDate.of(2027, 6, 20);
		clock.now = at(june, 18, 0);
		service.tick();
		assertEquals(List.of("Geplant"), fake.entries.stream().map(CalendarEntry::title).toList());
		clock.now = at(DAY.plusYears(1), 18, 0);
		service.tick();
		assertEquals(3, fake.entries.size(), "planned in December");
	}

	@Test
	void standardTimesWithADurationEndAfterTheStart() {
		Trigger t = new Trigger("bew", "BEW Kreis 1", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"eg.wohnen", "true", "", new TimePoint(TimePoint.Kind.TIME, LocalTime.of(23, 30), 15, 20),
				new TimePoint(TimePoint.Kind.DURATION, null, 40, 5), null,
				Condition.parseLines("presence.simulation on"), true);
		WindowTimes.Times times = service.standardTimes(t, DAY);
		assertEquals(at(DAY, 23, 45), times.start());
		assertEquals(at(DAY.plusDays(1), 0, 25), times.end());
	}

	@Test
	void createWritesTheTitle() {
		service.create("erdgeschoss wohnen", LocalDateTime.of(DAY, LocalTime.of(19, 0)),
				LocalDateTime.of(DAY, LocalTime.of(20, 0)), null, null, "x");
		service.create("URLAUB", null, null, DAY, DAY.plusDays(3), "");
		assertEquals(List.of("TR: Erdgeschoss Wohnen", "Urlaub"), fake.entries.stream().map(CalendarEntry::title).toList());
		assertThrows(IllegalArgumentException.class, () -> service.create("Keller", null, null, DAY, DAY, ""));
		assertThrows(IllegalArgumentException.class, () -> service.saveSettings(
				new CalendarSettings(Map.of("Urlaub", "missing"), null, false)));
	}

	@Test
	void theSchedulerPlaysTheEntriesOfCalendarTriggers() {
		TriggerScheduler scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, BERLIN,
				new Random(1));
		scheduler.useCalendar(service);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		service.refresh();
		scheduler.tick();
		clock.now = at(DAY, 19, 30);
		scheduler.tick();
		assertEquals("false", registry.get("eg.wohnen").orElseThrow().value().value(), "no entry, the trigger rests");

		service.create("Erdgeschoss Wohnen", LocalDateTime.of(DAY, LocalTime.of(19, 0)),
				LocalDateTime.of(DAY, LocalTime.of(20, 0)), null, null, "");
		assertEquals("true", registry.get("eg.wohnen").orElseThrow().value().value(), "a running entry switches at once");
		clock.now = at(DAY, 20, 0);
		scheduler.tick();
		assertEquals("false", registry.get("eg.wohnen").orElseThrow().value().value());

		clock.now = at(DAY, 19, 30);
		service.create("Erdgeschoss Wohnen", LocalDateTime.of(DAY, LocalTime.of(19, 15)),
				LocalDateTime.of(DAY, LocalTime.of(22, 0)), null, null, "");
		scheduler.tick();
		assertEquals("true", registry.get("eg.wohnen").orElseThrow().value().value());
		String uid = fake.entries.getLast().uid();
		service.delete(uid);
		assertFalse(Boolean.parseBoolean(registry.get("eg.wohnen").orElseThrow().value().value()),
				"a removed entry ends at once");
	}

	@Test
	void calendarTriggersNeedAStatusVariable() {
		Trigger t = triggers.get("wohnen").orElseThrow();
		assertThrows(IllegalArgumentException.class, () -> triggers.save(new Trigger("x", "X", true, false, false,
				t.weekdays(), "eg.wohnen", "true", "", t.start(), t.end(), null, List.of(), true)));
		assertThrows(IllegalArgumentException.class, () -> triggers.save(new Trigger("x", "erdgeschoss wohnen", true,
				false, false, t.weekdays(), "eg.wohnen", "true", "", t.start(), t.end(), null, t.conditions(), true)));
	}

	@Test
	void mcpToolsNeedTheirSwitches() {
		var tools = new de.clausfriedrich.virtualhousekeeper.tools.CalendarToolsAccess(registry, service, triggers, clock,
				BERLIN);
		assertTrue(tools.list().isError(), "MCP off");
		registry.updateGlobal(new de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings(true, false, null, false));
		assertFalse(tools.list().isError());
		service.saveSettings(new CalendarSettings(Map.of(), null, false));
		assertTrue(tools.create(Map.of("name", "Geplant", "firstDay", "2026-12-15", "lastDay", "2026-12-15")).isError());
		service.saveSettings(new CalendarSettings(Map.of(), null, true));
		assertTrue(tools.create(Map.of("name", "Geplant", "firstDay", "2026-12-15", "lastDay", "2026-12-15")).isError(),
				"write access off");
		registry.grantAiWrite("test");
		assertFalse(tools.create(Map.of("name", "Geplant", "firstDay", "2026-12-15", "lastDay", "2026-12-15")).isError());
		assertTrue(fake.entries.getFirst().description().startsWith("Planned by the AI"));
	}


	// --- notes on what happened --------------------------------------------------------------------

	@Test
	void aNoteIsAppendedBelowTheDescriptionAndTheTimesStay() {
		CalendarEntry entry = CalendarEntry.timed("1", "TR: Erdgeschoss Wohnen", "Planned by the AI", at(DAY, 19, 0),
				at(DAY, 21, 0)).withLocation("/cal/1.ics", "\"1\"");
		fake.entries.add(entry);
		service.refresh();
		note("19:00 started – presence.simulation on: true");
		note("21:00 ended");
		service.writeNotes();
		CalendarEntry saved = fake.entries.getFirst();
		assertEquals("Planned by the AI\n19:00 started – presence.simulation on: true\n21:00 ended",
				saved.description());
		assertEquals(entry.start(), saved.start());
		assertEquals(entry.end(), saved.end());
	}

	@Test
	void aNoteThatCannotBeWrittenIsTriedAgain() {
		fake.entries.add(CalendarEntry.timed("1", "TR: Erdgeschoss Wohnen", "", at(DAY, 19, 0), at(DAY, 21, 0))
			.withLocation("/cal/1.ics", "\"1\""));
		service.refresh();
		fake.down = true;
		note("19:00 started");
		service.writeNotes();
		assertEquals("", fake.entries.getFirst().description());
		fake.down = false;
		service.writeNotes();
		assertEquals("19:00 started", fake.entries.getFirst().description());
		service.writeNotes();
		assertEquals("19:00 started", fake.entries.getFirst().description(), "written only once");
	}


	@Test
	void onTheServerOnlyTheDescriptionChangesAndAnAlarmStays() {
		String ics = String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT", "UID:1",
				"SUMMARY:TR: Erdgeschoss Wohnen", "DESCRIPTION:Planned by Claus", "DTSTART:20261215T180000Z",
				"DTEND:20261215T200000Z", "BEGIN:VALARM", "ACTION:DISPLAY", "TRIGGER:-PT10M", "END:VALARM",
				"END:VEVENT", "END:VCALENDAR", "");
		String[] stored = { ics };
		ExtraCalendarClient server = new ExtraCalendarClient() {

			@Override
			public List<CalendarEntry> entries(Instant from, Instant to) {
				return ICal.parse(stored[0], "/cal/1.ics", "\"1\"", BERLIN);
			}

			@Override
			public CalendarEntry create(CalendarEntry entry) {
				throw new UnsupportedOperationException();
			}

			@Override
			public CalendarEntry update(CalendarEntry entry) {
				throw new UnsupportedOperationException("must patch, not rewrite");
			}

			@Override
			public void delete(CalendarEntry entry) {
				throw new UnsupportedOperationException();
			}

			@Override
			public Raw get(String href) {
				return new Raw(stored[0], "\"1\"");
			}

			@Override
			public String replace(String href, String text, String etag) {
				stored[0] = text;
				return "\"2\"";
			}

		};
		CalendarService s = new CalendarService(server, "Family", dataDir, triggers, registry, date -> Optional.empty(),
				clock, BERLIN);
		s.refresh();
		s.note(s.slots(LocalDate.of(2026, 12, 15)).getFirst(), "19:00 started",
				CalendarSlots.Outcome.of(CalendarMark.SKIPPED));
		s.writeNotes();
		CalendarEntry saved = ICal.parse(stored[0], "/cal/1.ics", null, BERLIN).getFirst();
		assertEquals("Planned by Claus\n19:00 started", saved.description());
		assertEquals(Instant.parse("2026-12-15T18:00:00Z"), saved.start());
		assertEquals("TR: Erdgeschoss Wohnen ⏭\uFE0F", saved.title());
		assertTrue(stored[0].contains("BEGIN:VALARM"));

		s.note(s.slots(LocalDate.of(2026, 12, 15)).getFirst(), "19:40 ended early",
				new CalendarSlots.Outcome(CalendarMark.RAN, Instant.parse("2026-12-15T18:40:20Z"), true));
		clock.now = Instant.parse("2026-12-15T18:40:20Z");
		s.writeNotes();
		saved = ICal.parse(stored[0], "/cal/1.ics", null, BERLIN).getFirst();
		assertEquals("TR: Erdgeschoss Wohnen ✅", saved.title());
		assertEquals(Instant.parse("2026-12-15T18:00:00Z"), saved.start());
		assertEquals(Instant.parse("2026-12-15T18:40:00Z"), saved.end());
		assertTrue(stored[0].contains("BEGIN:VALARM"));
	}

	private void note(String line) {
		note(line, null);
	}

	private void note(String line, CalendarSlots.Outcome outcome) {
		service.note(service.slots(DAY).getFirst(), line, outcome);
	}

	private void addEntry() {
		useSymbol(CalendarSymbol.WATER);
		fake.entries.add(CalendarEntry.timed("1", "💧 Erdgeschoss Wohnen", "", at(DAY, 19, 0), at(DAY, 21, 0))
			.withLocation("/cal/1.ics", "\"1\""));
		service.refresh();
	}

	private static CalendarSlots.Outcome stopped(int hour, int minute, boolean settled) {
		return new CalendarSlots.Outcome(CalendarMark.RAN, at(DAY, hour, minute).plusSeconds(20), settled);
	}

	@Test
	void theSignIsNoPartOfTheTriggersName() {
		useSymbol(CalendarSymbol.WATER);
		for (String title : List.of("💧 Erdgeschoss Wohnen ✅", "💧 Erdgeschoss Wohnen ⏭\uFE0F",
				"💧 Erdgeschoss Wohnen ⏭", "TR: Erdgeschoss Wohnen ✅", "💧 erdgeschoss wohnen✅")) {
			assertEquals("wohnen", classify(title).target(), title);
		}
		assertEquals(CalendarService.Kind.INFO, classify("Erdgeschoss Wohnen ✅").kind());
		assertEquals("💧 Erdgeschoss Wohnen", service.create("💧 Erdgeschoss Wohnen ✅",
				LocalDateTime.of(DAY, LocalTime.of(19, 0)), LocalDateTime.of(DAY, LocalTime.of(20, 0)), null, null, "")
			.title());
	}

	@Test
	void theSignFollowsTheLastOutcome() {
		addEntry();
		String key = service.slots(DAY).getFirst().key();
		note("19:00 not started", CalendarSlots.Outcome.of(CalendarMark.SKIPPED));
		service.writeNotes();
		assertEquals("💧 Erdgeschoss Wohnen ⏭\uFE0F", fake.entries.getFirst().title());
		assertFalse(service.slots(DAY).getFirst().ran());
		note("19:30 started", CalendarSlots.Outcome.of(CalendarMark.NONE));
		service.writeNotes();
		assertEquals("💧 Erdgeschoss Wohnen", fake.entries.getFirst().title());
		note("21:00 ended", CalendarSlots.Outcome.of(CalendarMark.RAN));
		service.writeNotes();
		assertEquals("💧 Erdgeschoss Wohnen ✅", fake.entries.getFirst().title());
		assertEquals(at(DAY, 21, 0), fake.entries.getFirst().end());
		assertEquals(key, service.slots(DAY).getFirst().key(), "a sign is no change of the entry");
		assertTrue(service.slots(DAY).getFirst().ran());
	}

	@Test
	void anEntryThatCertainlyStoppedIsShortenedAtOnce() {
		addEntry();
		clock.now = at(DAY, 19, 40).plusSeconds(20);
		note("19:40 ended early", stopped(19, 40, true));
		service.writeNotes();
		assertEquals(at(DAY, 19, 0), fake.entries.getFirst().start());
		assertEquals(at(DAY, 19, 40), fake.entries.getFirst().end());
		assertEquals("💧 Erdgeschoss Wohnen ✅", fake.entries.getFirst().title());
	}

	@Test
	void anEntryStoppedWithinItsFirstMinuteKeepsOneMinute() {
		addEntry();
		clock.now = at(DAY, 19, 0).plusSeconds(20);
		note("19:00 ended early", stopped(19, 0, true));
		service.writeNotes();
		assertEquals(at(DAY, 21, 0), fake.entries.getFirst().end(), "the new end is still to come");
		clock.now = at(DAY, 19, 1);
		service.writeNotes();
		assertEquals(at(DAY, 19, 1), fake.entries.getFirst().end());
		assertEquals("19:00 ended early", fake.entries.getFirst().description(), "written only once");
	}

	@Test
	void anEntryThatMayStartAgainIsShortenedAfterItsPlannedEnd() {
		addEntry();
		clock.now = at(DAY, 19, 41);
		note("19:40 ended early", stopped(19, 40, false));
		service.writeNotes();
		assertEquals("💧 Erdgeschoss Wohnen ✅", fake.entries.getFirst().title());
		assertEquals(at(DAY, 21, 0), fake.entries.getFirst().end());
		clock.now = at(DAY, 21, 0);
		service.writeNotes();
		assertEquals(at(DAY, 19, 40), fake.entries.getFirst().end());
	}

	@Test
	void anEntryThatStartedAgainIsNotShortened() {
		addEntry();
		clock.now = at(DAY, 19, 41);
		note("19:40 ended early", stopped(19, 40, false));
		service.writeNotes();
		note("19:50 started", CalendarSlots.Outcome.of(CalendarMark.NONE));
		service.writeNotes();
		clock.now = at(DAY, 21, 1);
		note("21:00 ended", CalendarSlots.Outcome.of(CalendarMark.RAN));
		service.writeNotes();
		assertEquals(at(DAY, 21, 0), fake.entries.getFirst().end());
		assertEquals("💧 Erdgeschoss Wohnen ✅", fake.entries.getFirst().title());
	}

	@Test
	void timesChangedMeanwhileStay() {
		addEntry();
		clock.now = at(DAY, 19, 41);
		note("19:40 ended early", stopped(19, 40, true));
		fake.entries.set(0, CalendarEntry.timed("1", "💧 Erdgeschoss Wohnen", "", at(DAY, 20, 0), at(DAY, 22, 0))
			.withLocation("/cal/1.ics", "\"1\""));
		service.refresh();
		service.writeNotes();
		assertEquals(at(DAY, 20, 0), fake.entries.getFirst().start());
		assertEquals(at(DAY, 22, 0), fake.entries.getFirst().end());
	}

}
