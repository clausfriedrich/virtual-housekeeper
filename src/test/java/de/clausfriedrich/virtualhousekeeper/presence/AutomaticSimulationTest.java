package de.clausfriedrich.virtualhousekeeper.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.presence.AutomaticSimulation.Settings;
import de.clausfriedrich.virtualhousekeeper.presence.AutomaticSimulation.State;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Phone;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Sensor;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** Detection, automatic and scheduler together, with a clock the test moves. */
class AutomaticSimulationTest {

	private static final String MAC = "AA-BB-CC-DD-EE-01";

	private static final Sensor KITCHEN = new Sensor(136, "BW Kueche");

	private static final Sensor FRONT = new Sensor(94, "TK Haustuer:1");

	private static final String LIGHT = "light.living";

	private Instant now = Instant.parse("2026-12-26T17:00:00Z");

	private final Clock clock = new Clock() {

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

	};

	/** {@code null}: the controller cannot be reached. */
	private Set<String> wlan = new HashSet<>(Set.of(MAC));

	private final Map<Long, TreeMap<Instant, HistorianClient.Sample>> archive = new TreeMap<>();

	private final HistorianClient historian = new HistorianClient() {

		@Override
		public Map<Long, Statistics> statistics(List<Long> ids, int hours) {
			return Map.of();
		}

		@Override
		public List<Sample> timeseries(long id, Instant begin, int limit) {
			return archive.getOrDefault(id, new TreeMap<>()).tailMap(begin).values().stream().limit(limit).toList();
		}

		@Override
		public void close() {
		}

	};

	@TempDir
	Path dataDir;

	private final List<String> messages = new ArrayList<>();

	private VariableRegistry registry;

	private TriggerRepository triggers;

	private TriggerScheduler scheduler;

	private PresenceService presence;

	private AutomaticSimulation automatic;

	@BeforeEach
	void setUp() {
		open();
		registry.addCustom(VariableDefinition.custom(PresenceService.TARGET, "Presence", VariableType.BOOLEAN,
				Visibility.PUBLIC, null));
		registry.addCustom(VariableDefinition.custom(LIGHT, "Light", VariableType.BOOLEAN, Visibility.PUBLIC, null));
		presence.saveSettings(presence.settings()
			.withPhones(List.of(new Phone("Anna", null, List.of(MAC))))
			.withSensors(List.of(KITCHEN), List.of(FRONT)));
		automatic.saveSettings(new Settings(true, 120, true));
		sample(KITCHEN, 1);
		minutes(1);
	}

	/** Starts the housekeeper (again) with the files of the data directory. */
	private void open() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), clock, EventLog.discarding());
		triggers = TriggerRepository.open(dataDir, registry);
		scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, ZoneOffset.UTC,
				new Random(1));
		presence = new PresenceService(() -> {
			if (wlan == null) {
				throw new IllegalStateException("not reachable");
			}
			return wlan;
		}, historian, registry, dataDir, clock);
		automatic = new AutomaticSimulation(presence, scheduler, registry, (time, text) -> messages.add(text), dataDir,
				clock, ZoneOffset.UTC);
	}

	private void sample(Sensor sensor, int value) {
		archive.computeIfAbsent(sensor.id(), k -> new TreeMap<>())
			.put(now, new HistorianClient.Sample(now, BigDecimal.valueOf(value), 2));
	}

	private void minutes(int count) {
		for (int i = 0; i < count; i++) {
			now = now.plusSeconds(60);
			presence.query();
			automatic.tick();
			scheduler.tick();
		}
	}

	/** Everybody leaves; after 16 minutes the detection says so. */
	private void leave() {
		wlan.clear();
		sample(FRONT, 1);
		now = now.plusSeconds(5);
		sample(FRONT, 0);
		minutes(16);
		assertEquals("false", value(PresenceService.TARGET));
	}

	private State state() {
		return automatic.status().state();
	}

	private String value(String key) {
		return registry.get(key).orElseThrow().value().value();
	}

	private String simulation() {
		return value(Variables.PRESENCE_SIMULATION);
	}

	private Trigger light(boolean onlyDuringSimulation, List<Condition> conditions) {
		return new Trigger("light", "Light", true, false, onlyDuringSimulation, EnumSet.allOf(DayOfWeek.class), LIGHT,
				"true", "", new TimePoint(TimePoint.Kind.TIME, LocalTime.of(16, 0), 0, 0),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(22, 0), 0, 0), null, conditions, false, false, null);
	}

	@Test
	void startsAfterTheWaitingTimeAndEndsOnReturnWithTheLightOn() {
		triggers.save(light(true, List.of()));
		leave();
		Instant start = automatic.status().startAt();
		assertEquals(automatic.status().awaySince().plusSeconds(7200), start);
		minutes(118);
		assertEquals("false", simulation());
		minutes(2);
		assertEquals("true", simulation());
		assertEquals("true", value(LIGHT));
		assertEquals(State.RUNNING, state());

		wlan.add(MAC);
		minutes(1);
		assertEquals("false", simulation());
		assertEquals("true", value(LIGHT), "nobody stands in the dark");
		assertEquals(State.AT_HOME, state());
		minutes(200);
		assertEquals("true", value(LIGHT), "not switched off at the planned end either");
		assertEquals(List.of("Anwesenheitssimulation automatisch gestartet",
				"Anwesenheitssimulation beendet: jemand ist zu Hause"), messages);
	}

	@Test
	void aLightWithTheSimulationAsConditionStaysOnToo() {
		triggers.save(light(false, List.of(Condition.parse("presence.simulation on"))));
		leave();
		registry.set(LIGHT, "false", ChangeSource.CCU);
		minutes(121);
		// The condition failed at the start of the window; planned anew it runs.
		triggers.save(light(false, List.of(Condition.parse("presence.simulation on"))));
		assertEquals("true", value(LIGHT));
		wlan.add(MAC);
		minutes(3);
		assertEquals("false", simulation());
		assertEquals("true", value(LIGHT));
	}

	@Test
	void aLightSwitchedOnByHandIsNotSwitchedOffOnReturn() {
		triggers.save(light(true, List.of(Condition.parse("presence.home on"))));
		leave();
		minutes(121);
		assertEquals("true", simulation());
		registry.set(LIGHT, "true", ChangeSource.CCU);
		wlan.add(MAC);
		minutes(1);
		assertEquals("false", simulation());
		assertEquals("true", value(LIGHT), "the trigger did not run, so it leaves the light alone");
	}

	@Test
	void onePhoneOrMotionAloneIsNotEnoughToStart() {
		wlan.clear();
		minutes(300);
		assertEquals(State.AT_HOME, state(), "no door was opened, somebody may sleep");
		presence.saveSettings(presence.settings().withSensors(List.of(), List.of()));
		minutes(300);
		assertEquals(State.INCOMPLETE, state());
		assertEquals("false", simulation());
	}

	@Test
	void offMeansOff() {
		automatic.saveSettings(Settings.DEFAULT);
		wlan.clear();
		sample(FRONT, 1);
		now = now.plusSeconds(5);
		sample(FRONT, 0);
		minutes(300);
		assertEquals("false", simulation());
		// Switched on from afterwards: the absence counts from its beginning.
		automatic.saveSettings(new Settings(true, 120, false));
		assertEquals("true", simulation());
		automatic.saveSettings(Settings.DEFAULT);
		assertEquals("false", simulation());
		assertTrue(messages.isEmpty());
	}

	@Test
	void aSimulationOfSomebodyElseIsLeftAlone() {
		for (ChangeSource source : List.of(ChangeSource.CCU, ChangeSource.CALENDAR)) {
			registry.set(Variables.PRESENCE_SIMULATION, "true", source);
			leave();
			minutes(130);
			assertEquals(State.RUNNING_OTHERWISE, state());
			wlan.add(MAC);
			minutes(1);
			assertEquals("true", simulation());
			registry.set(Variables.PRESENCE_SIMULATION, "false", source);
			sample(KITCHEN, 1);
			minutes(5);
		}
	}

	@Test
	void theCalendarTakesOverARunningSimulation() {
		leave();
		minutes(121);
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.CCU);
		assertEquals(State.RUNNING, state(), "the CCU only repeats what it got");
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.CALENDAR);
		assertEquals(State.RUNNING_OTHERWISE, state());
		open();
		wlan.add(MAC);
		minutes(1);
		assertEquals("true", simulation());
	}

	@Test
	void switchedOffByHandItStaysOffUntilSomebodyWasBack() {
		leave();
		minutes(121);
		registry.set(Variables.PRESENCE_SIMULATION, "false", ChangeSource.CCU);
		minutes(1);
		open();
		minutes(300);
		assertEquals("false", simulation());
		assertEquals(State.SUPPRESSED, state());
		wlan.add(MAC);
		sample(KITCHEN, 1);
		minutes(5);
		leave();
		minutes(121);
		assertEquals("true", simulation());
	}

	@Test
	void theEndOfAHolidayLetsItStart() {
		registry.set(Variables.PRESENCE_SIMULATION, "true", ChangeSource.CALENDAR);
		wlan.clear();
		sample(FRONT, 1);
		now = now.plusSeconds(5);
		sample(FRONT, 0);
		minutes(200);
		registry.set(Variables.PRESENCE_SIMULATION, "false", ChangeSource.CALENDAR);
		minutes(1);
		assertEquals(State.RUNNING, state());
	}

	@Test
	void aRestartKeepsTheWaitingTimeAndTheOwner() {
		leave();
		Instant since = automatic.status().awaySince();
		minutes(60);
		open();
		minutes(1);
		assertEquals(since, automatic.status().awaySince());
		assertEquals(since.plusSeconds(7200), automatic.status().startAt());
		minutes(60);
		assertEquals("true", simulation());
		open();
		minutes(1);
		assertEquals(State.RUNNING, state());
		wlan.add(MAC);
		open();
		minutes(1);
		assertEquals("false", simulation());
	}

	@Test
	void anOutageNeverStartsIt() {
		leave();
		wlan = null;
		minutes(300);
		assertEquals("false", simulation());
		assertEquals(State.UNREADABLE, state());
		assertNull(automatic.status().startAt());
		wlan = new HashSet<>();
		minutes(10);
		assertEquals("false", simulation(), "a phone that is back must have the chance to be seen");
		minutes(2);
		assertEquals("true", simulation());
		wlan = null;
		minutes(30);
		assertEquals("true", simulation(), "an outage does not end it");
	}

	@Test
	void aCameraCountsAsSomebodyAndTheWaitingTimeStartsAnew() {
		leave();
		minutes(121);
		registry.holds().hold(PresenceService.TARGET, "camera keller/PERSON");
		automatic.tick();
		assertEquals("false", simulation());
		open();
		minutes(1);
		assertEquals(now, automatic.status().awaySince(), "the hold time was lost by the restart, the return was not");
		assertEquals(State.WAITING, state());
	}

	@Test
	void checksTheWaitingTime() {
		assertThrows(IllegalArgumentException.class, () -> automatic.saveSettings(new Settings(true, 5, true)));
		assertEquals(120, automatic.settings().waitMinutes());
	}

}
