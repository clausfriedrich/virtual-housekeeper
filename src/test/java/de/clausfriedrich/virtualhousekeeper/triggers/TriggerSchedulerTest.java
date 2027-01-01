package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class TriggerSchedulerTest {

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final LocalDate DAY = LocalDate.of(2026, 12, 12);

	/** A clock the test moves forward. */
	private static final class TestClock extends Clock {

		Instant now;

		TestClock(Instant now) {
			this.now = now;
		}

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

	@TempDir
	Path dataDir;

	private TestClock clock;

	private VariableRegistry registry;

	private TriggerRepository triggers;

	private TriggerScheduler scheduler;

	private static Instant local(LocalDate date, int hour, int minute) {
		return ZonedDateTime.of(date, LocalTime.of(hour, minute), BERLIN).toInstant();
	}

	private final List<String> events = new java.util.ArrayList<>();

	@BeforeEach
	void setUp() {
		clock = new TestClock(local(DAY, 12, 0));
		List<VariableDefinition> definitions = new java.util.ArrayList<>(Variables.builtIn());
		definitions.add(new VariableDefinition("light.living", "Light", VariableType.BOOLEAN, null, true,
				Visibility.PUBLIC, "false", null));
		registry = VariableRegistry.open(dataDir, definitions, clock, new EventLog(clock, BERLIN, events::add));
		triggers = TriggerRepository.open(dataDir, registry);
		scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, BERLIN, new Random(1));
	}

	private Trigger window(int fromHour, int toHour, boolean onlyDuringSimulation) {
		return new Trigger("light", "Light living room", true, false, onlyDuringSimulation,
				EnumSet.allOf(DayOfWeek.class), "light.living", "true", "", DayPlannerTest.at(fromHour, 0, 0),
				DayPlannerTest.at(toHour, 0, 0), null);
	}

	private String light() {
		return registry.get("light.living").orElseThrow().value().value();
	}

	private void at(int hour, int minute) {
		clock.now = local(DAY, hour, minute);
		scheduler.tick();
	}

	@Test
	void lastTickIsNotedAfterEachTick() {
		assertNull(scheduler.lastTick());
		scheduler.tick();
		assertEquals(local(DAY, 12, 0), scheduler.lastTick());
		at(13, 0);
		scheduler.tick();
		assertEquals(local(DAY, 13, 0), scheduler.lastTick());
	}

	/** Notes what the scheduler asks for. */
	private static final class FakeClimate implements ClimateSwitch {

		final List<String> calls = new java.util.ArrayList<>();

		java.util.function.Consumer<Event> listener;

		Run run;

		@Override
		public boolean start(Run newRun) {
			run = newRun;
			calls.add("start " + newRun.target().describeSettings());
			return false;
		}

		@Override
		public void end(String holder) {
			calls.add("end " + holder);
		}

		@Override
		public void addListener(java.util.function.Consumer<Event> newListener) {
			listener = newListener;
		}

	}

	private static Trigger climateTrigger(int runOn) {
		return new Trigger("ac", "Kühlen", true, false, false, EnumSet.allOf(DayOfWeek.class), null, null, null,
				DayPlannerTest.at(14, 0, 0), DayPlannerTest.at(18, 0, 0), null, List.of(), false, false, null, null, true,
				new ClimateTarget("a", "Schlafzimmer", "cool", new java.math.BigDecimal("24"), "auto", runOn));
	}

	@Test
	void handsAnAirConditionerOverAndReportsWhatBecameOfIt() {
		FakeClimate climate = new FakeClimate();
		List<String> phone = new java.util.ArrayList<>();
		scheduler.useClimateSwitch(climate);
		scheduler.usePhone((time, text) -> phone.add(text));
		triggers.save(climateTrigger(15));
		scheduler.tick();
		assertEquals(List.of("Schlafzimmer: cool, 24 °, fan auto", "Schlafzimmer: fan only", "Schlafzimmer: off"),
				scheduler.status().plan().stream().map(TriggerScheduler.PlannedAction::device).toList());
		assertEquals(local(DAY, 18, 15), scheduler.status().plan().getLast().time());

		at(14, 0);
		assertEquals(List.of("start cool, 24 °, fan auto"), climate.calls);
		assertTrue(phone.isEmpty(), "not known yet");
		climate.listener.accept(new ClimateSwitch.Event(climate.run, ClimateSwitch.Kind.STARTED, "ok"));
		assertEquals(List.of("Kühlen gestartet"), phone);
		assertEquals("ok", scheduler.status().history().getFirst().result());
		at(16, 0);
		at(18, 0);
		assertEquals(List.of("start cool, 24 °, fan auto", "end trigger ac"), climate.calls);
		climate.listener.accept(new ClimateSwitch.Event(climate.run, ClimateSwitch.Kind.END_FAILED, "offline"));
		assertEquals("Kühlen: Klimagerät lässt sich nicht ausschalten, bitte prüfen", phone.getLast());
	}

	@Test
	void deletingATriggerEndsItsAirConditioner() {
		FakeClimate climate = new FakeClimate();
		scheduler.useClimateSwitch(climate);
		triggers.save(climateTrigger(0));
		at(14, 0);
		triggers.delete("ac");
		assertEquals("end trigger ac", climate.calls.getLast());
	}

	@Test
	void withoutSensiboTheTriggerFails() {
		triggers.save(climateTrigger(0));
		at(14, 0);
		assertEquals("error: Sensibo is not configured", scheduler.status().history().getFirst().result());
	}

	@Test
	void switchesAtStartAndEnd() {
		triggers.save(window(18, 22, false));
		scheduler.tick();
		assertEquals("false", light());

		at(18, 0);
		assertEquals("true", light());
		assertEquals(ChangeSource.TRIGGER, registry.get("light.living").orElseThrow().value().source());
		EventLogReader.Entry last = EventLogReader.parse(events.getLast());
		assertEquals("trigger", last.by());
		assertEquals("Light living room", last.trigger());
		assertEquals("light.living", last.variable());

		at(21, 59);
		assertEquals("true", light());
		at(22, 0);
		assertEquals("false", light());
	}

	@Test
	void savingATriggerInsideItsWindowSwitchesAtOnce() {
		scheduler.tick();
		triggers.save(window(10, 14, false));
		// Saving at 12:00 while the window runs switches it on at once
		assertEquals("true", light());

		registry.set("light.living", "false", ChangeSource.ADMIN);
		scheduler.tick();
		assertEquals("false", light(), "an action that was already carried out is not repeated");
	}

	@Test
	void startAfterRestartInsideWindowSwitchesOn() {
		triggers.save(window(18, 22, false));
		clock.now = local(DAY, 19, 0);
		TriggerScheduler restarted = new TriggerScheduler(registry, TriggerRepository.open(dataDir, registry),
				date -> Optional.empty(), clock, BERLIN, new Random(2));
		restarted.tick();
		assertEquals("true", light());
	}

	@Test
	void endedWindowIsNotTouchedAfterRestart() {
		triggers.save(window(8, 10, false));
		registry.set("light.living", "true", ChangeSource.ADMIN);
		scheduler.tick();
		assertEquals("true", light());
	}

	@Test
	void windowOverMidnightEndsNextDay() {
		triggers.save(window(22, 1, false));
		at(22, 0);
		assertEquals("true", light());
		clock.now = local(DAY.plusDays(1), 0, 30);
		scheduler.tick();
		assertEquals("true", light());
		clock.now = local(DAY.plusDays(1), 1, 0);
		scheduler.tick();
		assertEquals("false", light());
	}

	@Test
	void simulationOnlyTriggerWaitsForTheSimulation() {
		triggers.save(window(18, 22, true));
		at(18, 0);
		assertEquals("false", light());
		assertTrue(scheduler.status().history().getFirst().result().startsWith("skipped"));

		at(19, 0);
		scheduler.setSimulation(true, ChangeSource.ADMIN);
		assertEquals("true", light(), "starting the simulation switches a running window on");

		at(20, 0);
		scheduler.setSimulation(false, ChangeSource.ADMIN);
		assertEquals("false", light(), "stopping the simulation sets the end value");
		assertFalse(scheduler.status().simulationRunning());
	}

	@Test
	void simulationSwitchedByOtherMeansIsFollowedAtTheNextTick() {
		triggers.save(window(18, 22, true));
		at(19, 0);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		scheduler.tick();
		assertEquals("true", light());
	}

	@Test
	void switchingATriggerInactiveAndActiveInsideItsWindowFollowsAtOnce() {
		triggers.save(window(18, 22, false));
		at(19, 0);
		assertEquals("true", light());

		triggers.save(triggers.get("light").orElseThrow().withActive(false));
		assertEquals("false", light(), "switched inactive, the running window ends");
		at(20, 0);
		assertEquals("false", light());

		triggers.save(triggers.get("light").orElseThrow().withActive(true));
		assertEquals("true", light(), "switched active, the running window switches on again");
		at(22, 0);
		assertEquals("false", light(), "and ends as usual");
	}

	@Test
	void theOverviewMarkIsStored() {
		Trigger t = window(18, 22, false);
		triggers.save(new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(), t.conditions(), false, true, t.symbol()));
		assertTrue(TriggerRepository.open(dataDir, registry).get("light").orElseThrow().onOverview());
		assertTrue(triggers.get("light").orElseThrow().withActive(false).onOverview());
	}

	@Test
	void deletingARunningTriggerSwitchesItOff() {
		triggers.save(window(18, 22, false));
		at(19, 0);
		assertEquals("true", light());

		triggers.delete("light");
		assertEquals("false", light());
		assertTrue(scheduler.status().plan().isEmpty());
	}

	@Test
	void changingATriggerPlansItAnew() {
		triggers.save(window(18, 22, false));
		at(19, 0);
		triggers.save(window(20, 23, false));
		assertEquals("false", light(), "the old window is switched off; the new one has not started");
		at(20, 0);
		assertEquals("true", light());
	}

	@Test
	void statusShowsTodaysPlan() {
		triggers.save(window(18, 22, false));
		at(19, 0);
		List<TriggerScheduler.PlannedAction> plan = scheduler.status().plan();

		assertEquals(2, plan.size());
		assertTrue(plan.get(0).done());
		assertFalse(plan.get(1).done());
		assertEquals("false", plan.get(1).value());
	}

	@Test
	void deletedVariableIsReportedNotThrown() {
		triggers.save(window(18, 22, false));
		// The target variable disappears (a deleted custom variable); the scheduler records the error
		registry.addCustom(VariableDefinition.custom("temp.var", null, VariableType.BOOLEAN, Visibility.PUBLIC, null));
		triggers.save(new Trigger("temp", "Temp", true, false, false, EnumSet.allOf(DayOfWeek.class), "temp.var",
				"true", "", DayPlannerTest.at(18, 0, 0), DayPlannerTest.at(22, 0, 0), null));
		registry.removeCustom("temp.var");
		at(18, 0);

		assertTrue(scheduler.status().history().stream()
			.anyMatch(a -> a.triggerId().equals("temp") && a.result().startsWith("error")));
		assertEquals("true", light());
	}

	@Test
	void pausesSwitchOffAndOnAgain() {
		triggers.save(new Trigger("light", "Light", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"light.living", "true", "", DayPlannerTest.at(18, 0, 0), DayPlannerTest.at(23, 0, 0),
				new Pauses(20, 30, 5, 10)));
		boolean sawOff = false;
		at(18, 0);
		for (Instant t = local(DAY, 18, 0); t.isBefore(local(DAY, 23, 0)); t = t.plus(Duration.ofMinutes(1))) {
			clock.now = t;
			scheduler.tick();
			sawOff |= "false".equals(light());
		}
		assertTrue(sawOff, "expected a pause between 18:00 and 23:00");
		at(23, 0);
		assertEquals("false", light());
	}

	// --- shared hold rule and blocked targets ------------------------------------------------------

	private Trigger window(String id, int fromHour, int toHour) {
		return new Trigger(id, "Trigger " + id, true, false, false, EnumSet.allOf(DayOfWeek.class), "light.living",
				"true", "", DayPlannerTest.at(fromHour, 0, 0), DayPlannerTest.at(toHour, 0, 0), null);
	}

	@Test
	void variableStaysOnUntilTheLastTriggerEnds() {
		triggers.save(window("a", 18, 20));
		triggers.save(window("b", 19, 22));
		at(18, 0);
		assertEquals("true", light());
		at(19, 0);
		at(20, 0);
		assertEquals("true", light(), "b still holds the light");
		assertEquals("skipped: still held by trigger b", scheduler.status().history().getFirst().result());
		at(22, 0);
		assertEquals("false", light());
	}

	@Test
	void aCameraHoldKeepsTheVariableOn() {
		triggers.save(window("a", 18, 20));
		at(18, 0);
		registry.holds().hold("light.living", "camera keller/PERSON");
		at(20, 0);
		assertEquals("true", light());
		assertTrue(registry.holds().release("light.living", "camera keller/PERSON"));
	}

	@Test
	void aTriggerSetsItsValueEvenAfterAManualChange() {
		triggers.save(window("a", 18, 20));
		at(18, 0);
		registry.set("light.living", "false", ChangeSource.ADMIN);
		at(20, 0);
		assertEquals("false", light());
		triggers.save(window("a", 21, 22));
		at(21, 0);
		assertEquals("true", light());
	}

	@Test
	void theMainSwitchIsNeverATriggerTarget() {
		assertThrows(IllegalArgumentException.class, () -> triggers.save(new Trigger("sim", "Sim", true, false, false,
				EnumSet.allOf(DayOfWeek.class), Variables.PRESENCE_SIMULATION, "true", "", DayPlannerTest.at(18, 0, 0),
				DayPlannerTest.at(20, 0, 0), null)));
	}

	// --- conditions ---------------------------------------------------------------------------------

	private void addVariable(String key, VariableType type, String value) {
		registry.addCustom(VariableDefinition.custom(key, "Test", type, Visibility.PUBLIC, null));
		if (value != null) {
			registry.set(key, value, ChangeSource.ADMIN);
		}
	}

	private Trigger withConditions(String conditions) {
		Trigger t = window(18, 22, false);
		return new Trigger(t.id(), t.name(), true, false, false, t.weekdays(), t.variable(), "true", "", t.start(),
				t.end(), null, Condition.parseLines(conditions));
	}

	@Test
	void doesNotSwitchOnWhenAConditionFails() {
		addVariable("rain.enough", VariableType.BOOLEAN, "true");
		triggers.save(withConditions("rain.enough off"));
		at(18, 0);
		assertEquals("false", light());
		assertTrue(scheduler.status().history().getFirst().result().startsWith("skipped: condition not met"));
		registry.set("rain.enough", "false", ChangeSource.ADMIN);
		at(19, 0);
		assertEquals("false", light(), "a window that did not start stays off");
	}

	@Test
	void endsEarlyWhenAConditionFailsWhileRunning() {
		addVariable("rain.enough", VariableType.BOOLEAN, "false");
		triggers.save(withConditions("rain.enough off"));
		at(18, 0);
		assertEquals("true", light());
		registry.set("rain.enough", "true", ChangeSource.ADMIN);
		at(18, 10);
		assertEquals("false", light());
		registry.set("rain.enough", "false", ChangeSource.ADMIN);
		at(18, 20);
		assertEquals("false", light(), "no restart in the same window");
	}

	@Test
	void unknownValuesCountAsFulfilled() {
		addVariable("temperature", VariableType.NUMBER, null);
		triggers.save(withConditions("temperature < 5\nhistorian:32 min 24h < 5"));
		at(18, 0);
		assertEquals("true", light());
	}

	@Test
	void numbersAndHistorianValues() {
		addVariable("temperature", VariableType.NUMBER, "3");
		scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, BERLIN, new Random(1),
				(id, statistic, hours) -> Optional.of(new java.math.BigDecimal("7")));
		triggers.save(withConditions("temperature < 5\nhistorian:32 min 24h < 5"));
		at(18, 0);
		assertEquals("false", light(), "the historian minimum of 7 is not below 5");
	}

	@Test
	void unknownWeatherValuesCountAsFulfilled() {
		triggers.save(withConditions("weather:wind < 20\nweather:temp_max > 28"));
		at(18, 0);
		assertEquals("true", light(), "without Open-Meteo the trigger runs as planned");
	}

	@Test
	void weatherValues() {
		java.util.Map<Condition.Weather, java.math.BigDecimal> values = new java.util.EnumMap<>(
				Condition.Weather.class);
		values.put(Condition.Weather.WIND, new java.math.BigDecimal("12"));
		scheduler.useWeather(w -> Optional.ofNullable(values.get(w)));
		triggers.save(withConditions("weather:wind < 20\nweather:temp_max > 28"));
		at(18, 0);
		assertEquals("true", light(), "wind below 20, temperature not known");
		values.put(Condition.Weather.WIND, new java.math.BigDecimal("25"));
		at(18, 10);
		assertEquals("false", light(), "ends early in strong wind");
	}

	@Test
	void climateValues() {
		java.util.concurrent.atomic.AtomicReference<String> temperature = new java.util.concurrent.atomic.AtomicReference<>("27");
		scheduler.useClimate(new ConditionValues.Climate() {

			@Override
			public Optional<java.math.BigDecimal> number(String room, Condition.Climate value) {
				return room.equals("Bad") ? Optional.of(new java.math.BigDecimal(temperature.get())) : Optional.empty();
			}

			@Override
			public Optional<Boolean> on(String room) {
				return room.equals("Bad") ? Optional.of(false) : Optional.empty();
			}

		});
		triggers.save(withConditions("climate:Bad temp > 26\nclimate:Bad power off\nclimate:Keller power on"));
		at(18, 0);
		assertEquals("true", light(), "warm, off, and the other room is not known");
		temperature.set("25.5");
		at(18, 10);
		assertEquals("false", light(), "ends early when it is cooler");
	}

	@Test
	void conditionsNeedAVariableOfTheRightType() {
		addVariable("temperature", VariableType.NUMBER, "3");
		assertThrows(IllegalArgumentException.class, () -> triggers.save(withConditions("temperature on")));
		assertThrows(IllegalArgumentException.class, () -> triggers.save(withConditions("light.living < 5")));
		assertThrows(IllegalArgumentException.class, () -> triggers.save(withConditions("missing on")));
	}

	@Test
	void conditionsAreStored() {
		addVariable("temperature", VariableType.NUMBER, "3");
		triggers.save(withConditions("temperature < 5\nhistorian:32 mean 48h > 1"));
		assertEquals(List.of("temperature < 5", "historian:32 mean 48h > 1"),
				TriggerRepository.open(dataDir, registry).get("light").orElseThrow().conditions().stream()
					.map(Condition::toString).toList());
	}


	// --- writing to the CCU at the start and keeping the value alive (issue 27) ----------------

	@Test
	void theStartIsHandedOnEvenIfTheValueIsAlreadySet() {
		List<ChangeSource> changes = new java.util.ArrayList<>();
		registry.addChangeListener((v, source) -> changes.add(source));
		registry.set("light.living", "true", ChangeSource.ADMIN);
		changes.clear();
		triggers.save(window(18, 22, false));
		at(18, 0);
		assertEquals(List.of(ChangeSource.TRIGGER), changes, "the CCU sync writes the value again");
	}

	@Test
	void aRunningWindowKeepsItsValueAliveEveryTenMinutes() {
		List<String> refreshed = new java.util.ArrayList<>();
		registry.addRefreshListener(v -> refreshed.add(v.definition().key() + "=" + v.value().value()));
		triggers.save(window(18, 22, false));
		at(18, 0);
		at(18, 5);
		assertEquals(List.of(), refreshed);
		at(18, 10);
		assertEquals(List.of("light.living=true"), refreshed);
		at(18, 15);
		assertEquals(1, refreshed.size());
		at(18, 20);
		assertEquals(2, refreshed.size());

		int before = events.size();
		at(18, 30);
		assertEquals(before, events.size(), "keeping alive writes nothing to the event log");

		registry.set("light.living", "false", ChangeSource.ADMIN);
		at(18, 40);
		assertEquals(3, refreshed.size(), "a manual change is not overwritten");
		at(22, 0);
		at(22, 30);
		assertEquals(3, refreshed.size());
	}

	@Test
	void twoWindowsOnTheSameVariableKeepItAliveOnce() {
		List<String> refreshed = new java.util.ArrayList<>();
		registry.addRefreshListener(v -> refreshed.add(v.definition().key()));
		triggers.save(window(18, 22, false));
		triggers.save(new Trigger("light2", "Light 2", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"light.living", "true", "false", DayPlannerTest.at(18, 0, 0), DayPlannerTest.at(21, 0, 0), null));
		at(18, 0);
		at(18, 10);
		assertEquals(1, refreshed.size());
	}

	// --- calendar entries (issues 27 and 28) -------------------------------------------------------

	/** Calendar entries the test changes. */
	private static final class TestSlots implements CalendarSlots {

		final List<Slot> slots = new java.util.ArrayList<>();

		final List<Runnable> listeners = new java.util.ArrayList<>();

		final List<String> notes = new java.util.ArrayList<>();

		final List<Outcome> outcomes = new java.util.ArrayList<>();

		List<CalendarMark> marks() {
			return outcomes.stream().map(Outcome::mark).toList();
		}

		@Override
		public void note(Slot slot, String line, Outcome outcome) {
			notes.add(slot.uid() + " " + line);
			outcomes.add(outcome);
		}

		@Override
		public List<Slot> slots(LocalDate date) {
			return slots.stream().filter(s -> LocalDate.ofInstant(s.start(), BERLIN).equals(date)).toList();
		}

		@Override
		public void addListener(Runnable listener) {
			listeners.add(listener);
		}

		void set(Slot... newSlots) {
			slots.clear();
			slots.addAll(List.of(newSlots));
			listeners.forEach(Runnable::run);
		}

	}

	private Trigger calendarTrigger(int offsetMinutes) {
		if (registry.get("away").isEmpty()) {
			addVariable("away", VariableType.BOOLEAN, "true");
		}
		TimePoint start = new TimePoint(TimePoint.Kind.TIME, LocalTime.of(7, 0), offsetMinutes, 0);
		TimePoint end = new TimePoint(TimePoint.Kind.TIME, LocalTime.of(8, 0), offsetMinutes, 0);
		return new Trigger("light", "Light living room", true, false, false, EnumSet.allOf(DayOfWeek.class),
				"light.living", "true", "false", start, end, null, Condition.parseLines("away on"), true);
	}

	private static CalendarSlots.Slot slot(int fromHour, int fromMinute, int toHour, int toMinute) {
		Instant start = local(DAY, fromHour, fromMinute);
		Instant end = local(DAY, toHour, toMinute);
		return new CalendarSlots.Slot("light", "uid-1", "uid-1@" + start + "-" + end, start, end);
	}

	private TestSlots useSlots(CalendarSlots.Slot... initial) {
		if (registry.get("away").isEmpty()) {
			addVariable("away", VariableType.BOOLEAN, "true");
		}
		TestSlots slots = new TestSlots();
		slots.slots.addAll(List.of(initial));
		scheduler.useCalendar(slots);
		return slots;
	}

	@Test
	void theEntryNotesTheStartWithTheConditionValuesAndTheEnd() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		at(19, 0);
		at(20, 0);
		at(20, 30);
		assertEquals(List.of("uid-1 18:00 started – away on: true", "uid-1 20:00 ended"), slots.notes);
	}

	@Test
	void theEntryNotesTheConditionThatBlocksTheStart() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		registry.set("away", "false", ChangeSource.ADMIN);
		at(18, 0);
		at(20, 0);
		assertEquals(List.of("uid-1 18:00 not started: condition not met (away on) – away on: false"), slots.notes);
	}

	@Test
	void theEntryNotesAnEarlyEndWithItsReason() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		registry.set("away", "false", ChangeSource.ADMIN);
		at(18, 40);
		at(20, 0);
		assertEquals(List.of("uid-1 18:00 started – away on: true",
				"uid-1 18:40 ended early (planned until 20:00): condition no longer met (away on) – away on: false"), slots.notes);
	}

	@Test
	void anEntryIsPlayedAtItsTimesWithoutTheTriggersOffset() {
		triggers.save(calendarTrigger(90));
		useSlots(slot(18, 0, 20, 0));
		scheduler.tick();
		List<TriggerScheduler.PlannedAction> plan = scheduler.status().plan();
		assertEquals(List.of(local(DAY, 18, 0), local(DAY, 20, 0)),
				plan.stream().map(TriggerScheduler.PlannedAction::time).toList());
	}

	@Test
	void changingTheEndOfARunningEntryDoesNotSwitchOffAndOn() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		assertEquals("true", light());
		List<String> values = new java.util.ArrayList<>();
		registry.addChangeListener((v, source) -> values.add(v.value().value()));

		clock.now = local(DAY, 19, 0);
		slots.set(slot(18, 0, 21, 0));
		assertEquals(List.of(), values, "no switching when only the end changes");
		at(20, 30);
		assertEquals("true", light());
		at(21, 0);
		assertEquals("false", light());

		List<String> refreshed = new java.util.ArrayList<>();
		registry.addRefreshListener(v -> refreshed.add(v.definition().key()));
		at(21, 30);
		assertEquals(List.of(), refreshed);
	}

	@Test
	void anEntryThatNowEndsEarlierEndsAtItsNewEnd() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 22, 0));
		at(18, 0);
		clock.now = local(DAY, 19, 0);
		slots.set(slot(18, 0, 19, 30));
		assertEquals("true", light());
		at(19, 30);
		assertEquals("false", light());
	}

	@Test
	void anEntryThatNowEndedOrStartsLaterSwitchesOff() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 22, 0));
		at(18, 0);
		clock.now = local(DAY, 19, 0);
		slots.set(slot(18, 0, 18, 30));
		assertEquals("false", light(), "the entry has already ended");

		slots.set(slot(18, 0, 22, 0));
		assertEquals("true", light(), "a running entry is switched on again");
		slots.set(slot(20, 0, 22, 0));
		assertEquals("false", light(), "the entry now starts later");
		at(20, 0);
		assertEquals("true", light());
	}

	@Test
	void aRemovedEntryStillSwitchesOff() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 22, 0));
		at(18, 0);
		clock.now = local(DAY, 19, 0);
		slots.set();
		assertEquals("false", light());
	}

	private static CalendarSlots.Slot ran(CalendarSlots.Slot s) {
		return new CalendarSlots.Slot(s.triggerId(), s.uid(), s.key(), s.start(), s.end(), true);
	}

	/** The calendar trigger, only during simulation or with random scatter. */
	private Trigger calendarTrigger(boolean onlyDuringSimulation, int randomMinutes) {
		Trigger t = calendarTrigger(0);
		return new Trigger(t.id(), t.name(), true, false, onlyDuringSimulation, t.weekdays(), t.variable(), t.value(),
				t.endValue(), new TimePoint(TimePoint.Kind.TIME, LocalTime.of(7, 0), 0, randomMinutes),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(8, 0), 0, randomMinutes), null, t.conditions(), true);
	}

	@Test
	void theOutcomeOfAnEntry() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 19, 0));
		at(18, 0);
		at(19, 0);
		assertEquals(List.of(CalendarMark.NONE, CalendarMark.RAN), slots.marks());
		assertEquals(null, slots.outcomes.getLast().stopped());
	}

	@Test
	void aBlockedEntryIsSkippedAndAStoppedOneGivesItsEnd() {
		triggers.save(calendarTrigger(0));
		CalendarSlots.Slot first = slot(18, 0, 18, 30);
		TestSlots slots = useSlots(first, new CalendarSlots.Slot("light", "uid-2", "k2", local(DAY, 19, 0), local(DAY, 21, 0)));
		registry.set("away", "false", ChangeSource.ADMIN);
		at(18, 0);
		registry.set("away", "true", ChangeSource.ADMIN);
		at(19, 0);
		registry.set("away", "false", ChangeSource.ADMIN);
		at(19, 40);
		assertEquals(List.of(CalendarMark.SKIPPED, CalendarMark.NONE, CalendarMark.RAN), slots.marks());
		assertEquals(new CalendarSlots.Outcome(CalendarMark.RAN, local(DAY, 19, 40), true), slots.outcomes.getLast());
	}

	@Test
	void anEntryThatStartsLateOrAgainWithTheSimulationEndsAsRan() {
		triggers.save(calendarTrigger(true, 0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		at(18, 30);
		registry.set(Variables.PRESENCE_SIMULATION, "false", ChangeSource.ADMIN);
		at(19, 0);
		assertFalse(slots.outcomes.getLast().settled());
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		at(19, 30);
		assertEquals("true", light());
		at(20, 0);
		assertEquals(List.of(CalendarMark.SKIPPED, CalendarMark.NONE, CalendarMark.RAN, CalendarMark.NONE,
				CalendarMark.RAN), slots.marks());
		assertEquals("uid-1 20:00 ended", slots.notes.getLast());
	}

	private void newScheduler(long seed) {
		scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, BERLIN, new Random(seed));
	}

	@RepeatedTest(20)
	void aShortenedEntryDoesNotStartAgainWithRandomScatter(RepetitionInfo info) {
		newScheduler(info.getCurrentRepetition());
		triggers.save(calendarTrigger(false, 30));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 31);
		assertEquals("true", light());
		registry.set("away", "false", ChangeSource.ADMIN);
		at(18, 32);
		registry.set("away", "true", ChangeSource.ADMIN);
		slots.set(ran(slot(18, 0, 18, 32)));
		at(18, 50);
		assertEquals("false", light());
		assertEquals(2, slots.notes.size(), slots.notes.toString());

		// After a restart
		newScheduler(info.getCurrentRepetition() + 100);
		TestSlots again = useSlots(ran(slot(18, 0, 18, 32)));
		at(18, 33);
		at(18, 50);
		assertEquals(List.of(), again.notes);
		assertEquals("false", light());
	}

	@Test
	void anEntryThatRanIsNotSkippedAfterAChangeOfItsTrigger() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		clock.now = local(DAY, 18, 30);
		registry.set("away", "false", ChangeSource.ADMIN);
		triggers.save(calendarTrigger(5));
		assertEquals(List.of(CalendarMark.NONE, CalendarMark.RAN, CalendarMark.RAN), slots.marks());
	}

	@Test
	void shorteningARunningEntryByHandEndsItAsRan() {
		triggers.save(calendarTrigger(0));
		TestSlots slots = useSlots(slot(18, 0, 20, 0));
		at(18, 0);
		clock.now = local(DAY, 19, 0);
		slots.set(slot(18, 0, 18, 50));
		assertEquals("false", light());
		assertEquals(List.of(CalendarMark.NONE, CalendarMark.RAN), slots.marks());
	}

	// --- messages to the phone ----------------------------------------------------------------------

	private final List<String> messages = new java.util.ArrayList<>();

	private Trigger notifying(Trigger t) {
		return new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(), t.conditions(), t.calendar(),
				t.onOverview(), t.symbol(), t.temperatureDuration(), true);
	}

	private void usePhone() {
		scheduler.usePhone((time, text) -> messages.add(LocalTime.ofInstant(time, BERLIN) + " " + text));
	}

	@Test
	void reportsTheStartButNotThePlannedEnd() {
		usePhone();
		triggers.save(notifying(window(18, 22, false)));
		at(18, 0);
		at(19, 0);
		at(22, 0);
		assertEquals(List.of("18:00 Light living room gestartet"), messages);
		assertTrue(TriggerRepository.open(dataDir, registry).get("light").orElseThrow().notifyPhone());
	}

	@Test
	void reportsNothingWithoutTheCheckbox() {
		usePhone();
		triggers.save(window(18, 22, false));
		at(18, 0);
		assertEquals(List.of(), messages);
	}

	@Test
	void reportsWhyATriggerStoppedEarlyOrDidNotStart() {
		usePhone();
		triggers.save(notifying(calendarTrigger(0)));
		TestSlots slots = useSlots(slot(18, 0, 19, 0),
				new CalendarSlots.Slot("light", "uid-2", "k2", local(DAY, 20, 0), local(DAY, 21, 0)));
		at(18, 0);
		registry.set("away", "false", ChangeSource.ADMIN);
		at(18, 40);
		at(19, 0);
		at(20, 0);
		at(21, 0);
		assertEquals(List.of("18:00 Light living room gestartet",
				"18:40 Light living room vorzeitig gestoppt: Bedingung nicht mehr erfüllt (away on)",
				"20:00 Light living room ausgefallen: Bedingung nicht erfüllt (away on)"), messages);
		assertEquals(3, slots.notes.size());
	}

	@Test
	void reportsTheStoppedSimulationAndARemovedEntry() {
		usePhone();
		triggers.save(notifying(calendarTrigger(true, 0)));
		TestSlots slots = useSlots(slot(18, 0, 22, 0));
		at(18, 0);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		at(18, 30);
		registry.set(Variables.PRESENCE_SIMULATION, "false", ChangeSource.ADMIN);
		at(19, 0);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.ADMIN);
		at(19, 30);
		slots.set();
		assertEquals(List.of("18:00 Light living room ausgefallen: Simulation läuft nicht",
				"18:30 Light living room gestartet", "19:00 Light living room vorzeitig gestoppt: Simulation gestoppt",
				"19:30 Light living room gestartet",
				"19:30 Light living room vorzeitig gestoppt: Kalendertermin gelöscht"), messages);
	}

	@Test
	void aRestartWithinAWindowIsNoNewStart() {
		triggers.save(notifying(window(18, 22, false)));
		at(18, 0);
		newScheduler(2);
		usePhone();
		clock.now = local(DAY, 19, 0);
		scheduler.start();
		scheduler.close();
		assertEquals("true", light());
		assertEquals(List.of(), messages);

		// The housekeeper was off at the planned start: this is the start.
		registry.set("light.living", "false", ChangeSource.ADMIN);
		newScheduler(3);
		usePhone();
		scheduler.start();
		scheduler.close();
		assertEquals(List.of("19:00 Light living room gestartet"), messages);
	}

	@Test
	void aCalendarTriggerWithoutAnEntryBecauseOfTheSeasonIsAProblemUntilAnEntryAppears() {
		LocalDate june = LocalDate.of(2027, 6, 21);
		scheduler = new TriggerScheduler(registry, triggers, SunTimesSource.calculated(
				Optional.of(new de.clausfriedrich.virtualhousekeeper.astro.Location(52.52, 13.405)), BERLIN), clock,
				BERLIN, new Random(1));
		Trigger t = calendarTrigger(0);
		triggers.save(t.withTimes(new TimePoint(TimePoint.Kind.SUNSET, null, 60, 0), DayPlannerTest.at(22, 30, 0),
				EnumSet.of(june.getDayOfWeek())));
		TestSlots slots = useSlots();
		clock.now = local(june, 12, 0);
		scheduler.tick();
		assertEquals(List.of("No calendar entry. Skipped on this day: the end (22:30) is not after the start (22:33)."),
				scheduler.status().problems().stream().map(TriggerScheduler.Problem::message).toList());

		slots.set(new CalendarSlots.Slot("light", "uid-1", "k1", local(june, 22, 0), local(june, 23, 0)));
		assertTrue(scheduler.status().problems().isEmpty());
		clock.now = local(june, 22, 0);
		scheduler.tick();
		assertEquals("true", light());
	}

}
