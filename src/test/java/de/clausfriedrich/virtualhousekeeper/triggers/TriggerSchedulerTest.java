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

}
