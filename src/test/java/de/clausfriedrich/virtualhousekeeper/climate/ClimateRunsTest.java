package de.clausfriedrich.virtualhousekeeper.climate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.triggers.ClimateSwitch.Run;
import de.clausfriedrich.virtualhousekeeper.triggers.ClimateTarget;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** Tests the runs against a simulated air conditioner. */
class ClimateRunsTest {

	private Instant now = Instant.parse("2026-07-01T12:00:00Z");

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

	@TempDir
	Path dataDir;

	private boolean online = true;

	private boolean on;

	private String mode = "heat";

	private SensiboException failure;

	/** Fails only this mode, like a device without it. */
	private String refusedMode;

	private final List<String> commands = new ArrayList<>();

	private final List<String> events = new ArrayList<>();

	private final DeviceControl control = new DeviceControl() {

		@Override
		public AirConditioner read(String id) {
			if (failure != null) {
				throw failure;
			}
			return device();
		}

		@Override
		public void send(AirConditioner current, boolean newOn, String newMode, BigDecimal temperature, String fan) {
			if (newMode != null && newMode.equals(refusedMode)) {
				throw new SensiboException("HTTP 400");
			}
			commands.add(newOn ? newMode + " " + temperature + " " + fan : "off");
			on = newOn;
			mode = newMode == null ? mode : newMode;
		}

	};

	private VariableRegistry registry;

	private ClimateService service;

	private ClimateRuns runs;

	private AirConditioner device() {
		return new AirConditioner("a", "Schlafzimmer", online, on, mode, new BigDecimal("22"), "C", "strong", null, null,
				new SensiboDevice(Map.of(), Map.of("fan",
						new SensiboDevice.Mode(List.of(), List.of("low", "auto"), Map.of()))));
	}

	@BeforeEach
	void setUp() {
		service = new ClimateService(() -> {
			if (failure != null) {
				throw failure;
			}
			return List.of(device());
		}, clock);
		open();
	}

	/** Like a start of the housekeeper. */
	private void open() {
		registry = VariableRegistry.open(dataDir, List.of(new VariableDefinition("klima", "Klima", VariableType.BOOLEAN,
				null, true, Visibility.PUBLIC, "false", null)), clock);
		runs = new ClimateRuns(control, service, registry, dataDir, clock);
		runs.addListener(e -> events.add(e.kind() + " " + e.detail()));
	}

	private static Run run(int runOn) {
		return run("trigger t", runOn, "24");
	}

	private static Run run(String holder, int runOn, String temperature) {
		return new Run(holder, "t", "Kühlen", false,
				new ClimateTarget("a", "Schlafzimmer", "cool", new BigDecimal(temperature), "auto", runOn), "klima", "true",
				"false");
	}

	private String klima() {
		return registry.get("klima").orElseThrow().value().value();
	}

	private void after(Duration d) {
		Instant end = now.plus(d);
		while (now.isBefore(end)) {
			now = now.plusSeconds(10);
			service.tick();
			runs.tick();
		}
	}

	private void after(int minutes) {
		after(Duration.ofMinutes(minutes));
	}

	@Test
	void runsOnInFanOnlyModeAndThenSwitchesOff() {
		assertFalse(runs.start(run(15)));
		assertEquals("false", klima(), "not before Sensibo has switched the device on");
		runs.tick();
		assertEquals(List.of("cool 24 auto"), commands);
		assertEquals("true", klima());
		after(60);
		assertEquals("true", klima());

		runs.end("trigger t");
		runs.tick();
		assertEquals("fan null auto", commands.getLast(), "a fan level the mode offers");
		assertEquals("false", klima(), "the run-on is no running time");
		after(14);
		assertEquals(2, commands.size());
		assertEquals("false", klima());
		after(1);
		assertEquals(List.of("cool 24 auto", "fan null auto", "off"), commands);
		assertFalse(on);
		assertEquals(List.of("STARTED ok", "RUN_ON ok", "ENDED off"), events);
		after(60);
		assertEquals(3, commands.size());
	}

	@Test
	void switchesOffAtOnceWithoutRunOn() {
		runs.start(run(0));
		runs.tick();
		runs.end("trigger t");
		runs.tick();
		assertEquals(List.of("cool 24 auto", "off"), commands);
		assertEquals("false", klima());
	}

	@Test
	void aDeviceSwitchedOffByHandStaysOff() {
		runs.start(run(15));
		runs.tick();
		after(10);
		on = false;
		after(6);
		assertEquals("false", klima(), "the variable follows the device");
		assertEquals(1, commands.size(), "not switched on again");
		on = true;
		after(6);
		assertEquals("true", klima());
		on = false;
		runs.end("trigger t");
		runs.tick();
		assertEquals(1, commands.size(), "no run-on for a device that is off");
		assertEquals("ENDED was already off", events.getLast());
	}

	@Test
	void aModeSetByHandDuringTheRunOnIsLeftAlone() {
		runs.start(run(15));
		runs.tick();
		runs.end("trigger t");
		runs.tick();
		mode = "cool";
		after(16);
		assertTrue(on);
		assertEquals(2, commands.size());
	}

	@Test
	void aFailedStartIsRepeatedAndTheVariableStaysOff() {
		failure = new SensiboException("not reachable");
		runs.start(run(0));
		runs.tick();
		assertTrue(events.isEmpty(), "reported only after several attempts");
		after(5);
		assertEquals(List.of("START_FAILED not reachable"), events);
		assertEquals("false", klima());
		failure = null;
		after(2);
		assertEquals("true", klima());
		assertEquals("STARTED ok", events.getLast());
	}

	@Test
	void whileSensiboIsNotReachableTheVariableStaysAndSwitchingOffIsRepeated() {
		runs.start(run(0));
		runs.tick();
		failure = new SensiboException("not reachable");
		after(30);
		assertEquals("true", klima());
		runs.end("trigger t");
		after(5);
		assertEquals("true", klima());
		assertEquals("END_FAILED not reachable", events.getLast());
		failure = null;
		after(2);
		assertFalse(on);
		assertEquals("false", klima());
	}

	@Test
	void withoutFanOnlyModeItIsSwitchedOff() {
		refusedMode = "fan";
		runs.start(run(15));
		runs.tick();
		runs.end("trigger t");
		after(5);
		assertFalse(on);
		assertEquals("off", commands.getLast());
	}

	@Test
	void theRunOnSurvivesARestart() {
		runs.start(run(15));
		runs.tick();
		runs.end("trigger t");
		runs.tick();
		now = now.plus(Duration.ofMinutes(20));
		open();
		runs.tick();
		assertFalse(on);
	}

	@Test
	void afterARestartInTheWindowNothingIsSentAgain() {
		runs.start(run(15));
		runs.tick();
		open();
		assertTrue(runs.start(run(15)), "already on");
		after(10);
		assertEquals(1, commands.size());
		assertEquals("true", klima());
	}

	@Test
	void aWindowThatEndedWhileTheHousekeeperWasOffIsEnded() {
		runs.start(run(0));
		runs.tick();
		open();
		after(1);
		assertTrue(on, "waits for the window");
		after(2);
		assertFalse(on);
		assertEquals("false", klima());
	}

	@Test
	void aLaterTriggerTakesOverAndTheEarlierOneNoLongerEndsIt() {
		runs.start(run("trigger t", 0, "24"));
		runs.tick();
		runs.start(run("trigger u", 0, "20"));
		runs.tick();
		runs.end("trigger t");
		runs.tick();
		assertTrue(on);
		assertEquals("true", klima());
		assertEquals("cool 20 auto", commands.getLast());
	}

	@Test
	void aRunReplacedAndEndedAtOnceStillSwitchesTheDeviceOff() {
		runs.start(run("trigger t", 0, "24"));
		runs.tick();
		runs.end("trigger t");
		runs.start(run("trigger t", 0, "20"));
		runs.end("trigger t");
		runs.tick();
		assertFalse(on);
	}

	@Test
	void anOfflineDeviceIsAFailure() {
		online = false;
		runs.start(run(0));
		after(2);
		assertEquals(List.of("START_FAILED the device is offline"), events);
	}

}
