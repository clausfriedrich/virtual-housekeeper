package de.clausfriedrich.virtualhousekeeper.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Phone;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceSettings.Sensor;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** The whole detection with a clock the test moves, a fake WLAN and a fake CCU-Historian. */
class PresenceServiceTest {

	private static final String MAC = "AA-BB-CC-DD-EE-01";

	private static final String MAC2 = "AA-BB-CC-DD-EE-02";

	private static final Sensor KITCHEN = new Sensor(136, "BW Kueche");

	private static final Sensor HALL = new Sensor(56, "Flur OG");

	private static final Sensor FRONT = new Sensor(94, "TK Haustuer:1");

	private static final Sensor GARDEN = new Sensor(994, "TK Gartentuer:1");

	private Instant now = Instant.parse("2026-12-26T10:00:00Z");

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

	/** Devices in the WLAN; {@code null}: the controller cannot be reached. */
	private Set<String> wlan = new HashSet<>();

	private boolean historianDown;

	private final Map<Long, TreeMap<Instant, HistorianClient.Sample>> archive = new TreeMap<>();

	private final HistorianClient historian = new HistorianClient() {

		@Override
		public Map<Long, Statistics> statistics(List<Long> ids, int hours) {
			return Map.of();
		}

		@Override
		public List<Sample> timeseries(long id, Instant begin, int limit) {
			if (historianDown) {
				throw new IllegalStateException("down");
			}
			return archive.getOrDefault(id, new TreeMap<>()).tailMap(begin).values().stream().limit(limit).toList();
		}

		@Override
		public void close() {
		}

	};

	@TempDir
	Path dataDir;

	private final List<String> events = new ArrayList<>();

	private VariableRegistry registry;

	private PresenceService service;

	@BeforeEach
	void setUp() {
		open();
		registry.addCustom(VariableDefinition.custom(PresenceService.TARGET, "Presence", VariableType.BOOLEAN,
				Visibility.PUBLIC, null));
	}

	/** Starts the housekeeper (again) with the files of the data directory. */
	private void open() {
		registry = VariableRegistry.open(dataDir, List.of(), clock, new EventLog(clock, ZoneOffset.UTC, events::add));
		service = new PresenceService(() -> {
			if (wlan == null) {
				throw new IllegalStateException("not reachable");
			}
			return wlan;
		}, historian, registry, dataDir, clock);
	}

	private void phone() {
		service.saveSettings(service.settings().withPhones(List.of(new Phone("Claus iPhone", null, List.of(MAC, MAC2)))));
	}

	private void sensors() {
		service.saveSettings(service.settings().withSensors(List.of(KITCHEN, HALL), List.of(FRONT, GARDEN)));
	}

	private void sample(Sensor sensor, int value) {
		archive.computeIfAbsent(sensor.id(), k -> new TreeMap<>())
			.put(now, new HistorianClient.Sample(now, BigDecimal.valueOf(value), 2));
	}

	/** Moves the clock forward with a query every minute. */
	private void minutes(int count) {
		for (int i = 0; i < count; i++) {
			now = now.plusSeconds(60);
			service.query();
		}
	}

	private void seconds(int count) {
		now = now.plusSeconds(count);
	}

	/** Somebody opens and closes the door within seconds, between two queries. */
	private void door(Sensor door) {
		sample(door, 1);
		seconds(5);
		sample(door, 0);
	}

	private String home() {
		return registry.get(PresenceService.TARGET).orElseThrow().value().value();
	}

	private String phoneVariable() {
		return registry.get("presence.phone_claus_iphone").orElseThrow().value().value();
	}

	// --- phones --------------------------------------------------------------------------------------

	@Test
	void aPhoneIsAtHomeAtOnceAndSurvivesAShortGap() {
		phone();
		wlan.add(MAC2);
		service.query();
		assertEquals("true", phoneVariable());
		assertEquals("true", home());
		wlan.clear();
		minutes(10);
		assertEquals("true", home());
		wlan.add(MAC);
		minutes(1);
		wlan.clear();
		minutes(10);
		assertEquals("true", home());
		minutes(1);
		assertEquals("false", phoneVariable());
		assertEquals("false", home());
	}

	@Test
	void anUnreachableControllerNeverMeansAway() {
		phone();
		wlan.add(MAC);
		service.query();
		wlan = null;
		minutes(120);
		assertEquals("true", home());
		assertEquals("not reachable", service.status().phones().error());
		// The waiting time starts after the outage: the controller may not know all devices yet.
		wlan = new HashSet<>();
		minutes(10);
		assertEquals("true", home());
		minutes(1);
		assertEquals("false", home());
		assertNull(service.status().phones().error());
	}

	@Test
	void nothingIsSetBeforeThePhonesAreKnown() {
		wlan = null;
		phone();
		minutes(30);
		assertNull(home());
	}

	@Test
	void phoneVariablesAreAdminOnlyAndGoWithThePhone() {
		phone();
		assertEquals(Visibility.ADMIN, registry.get("presence.phone_claus_iphone").orElseThrow().definition().visibility());
		service.saveSettings(service.settings().withPhones(List.of()));
		assertTrue(registry.get("presence.phone_claus_iphone").isEmpty());
	}

	@Test
	void theEventLogNamesTheReasonButNoMacAddress() {
		phone();
		wlan.add(MAC);
		service.query();
		String log = String.join("\n", events);
		assertTrue(log.contains("phone 'Claus iPhone' in the WLAN"), log);
		assertTrue(log.contains("\"presence\""), log);
		assertFalse(log.contains(MAC), log);
	}

	// --- motion and doors ----------------------------------------------------------------------------

	@Test
	void motionWithoutADoorKeepsSomebodyAtHome() {
		sensors();
		sample(KITCHEN, 1);
		minutes(1);
		assertEquals("true", home());
		sample(KITCHEN, 0);
		minutes(600);
		assertEquals("true", home());
	}

	@Test
	void doorOpenedAndClosedWithoutMotionMeansNobody() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		door(FRONT);
		minutes(14);
		assertEquals("true", home());
		minutes(1);
		assertEquals("false", home());
		assertTrue(events.get(events.size() - 1).contains("no motion for 15 min after door 'TK Haustuer:1' closed"));
		sample(HALL, 1);
		minutes(1);
		assertEquals("true", home());
	}

	@Test
	void motionAfterTheDoorMeansSomebodyStayed() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		door(FRONT);
		minutes(5);
		sample(HALL, 1);
		minutes(300);
		assertEquals("true", home());
	}

	@Test
	void anOpenDoorDoesNotStartTheCheck() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		sample(GARDEN, 1);
		minutes(60);
		assertEquals("true", home());
		sample(GARDEN, 0);
		minutes(15);
		assertEquals("false", home());
	}

	@Test
	void aDelayedRepeatOfTheMotionBeforeLeavingDoesNotCount() {
		sensors();
		sample(KITCHEN, 1);
		seconds(120);
		door(FRONT);
		// 240 s after the last message: may report the motion on the way to the door.
		seconds(115);
		sample(KITCHEN, 1);
		minutes(15);
		assertEquals("false", home());
	}

	@Test
	void whoeverStaysCausesAFurtherMessage() {
		sensors();
		sample(KITCHEN, 1);
		seconds(120);
		door(FRONT);
		seconds(115);
		sample(KITCHEN, 1);
		seconds(240);
		sample(KITCHEN, 1);
		minutes(60);
		assertEquals("true", home());
	}

	@Test
	void theEndOfAMotionIsNoMotion() {
		sensors();
		sample(KITCHEN, 1);
		seconds(60);
		door(FRONT);
		seconds(200);
		sample(KITCHEN, 0);
		minutes(15);
		assertEquals("false", home());
	}

	@Test
	void anUnreachableHistorianKeepsTheStateAndMissedMessagesAreReadLater() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		door(FRONT);
		historianDown = true;
		minutes(3);
		sample(HALL, 1);
		minutes(60);
		assertEquals("true", home());
		assertEquals("down", service.status().sensors().error());
		historianDown = false;
		minutes(30);
		assertEquals("true", home());
	}

	@Test
	void moreMessagesThanOneCallReturnsAreAllRead() {
		sensors();
		for (int i = 0; i < PresenceService.LIMIT + 10; i++) {
			sample(KITCHEN, i % 2);
			seconds(1);
		}
		door(FRONT);
		minutes(16);
		assertEquals("false", home());
	}

	// --- both sources --------------------------------------------------------------------------------

	@Test
	void nobodyOnlyIfPhonesAndSensorsAgree() {
		phone();
		sensors();
		wlan.add(MAC);
		sample(KITCHEN, 1);
		minutes(1);
		door(FRONT);
		minutes(30);
		assertEquals("true", home(), "the phone is still there");
		wlan.clear();
		minutes(11);
		assertEquals("false", home());
	}

	@Test
	void aSourceThatKnowsNothingYetLeavesTheVariableAlone() {
		registry.set(PresenceService.TARGET, "true", ChangeSource.ADMIN);
		phone();
		sensors();
		minutes(60);
		assertEquals("false", phoneVariable());
		assertEquals("true", home());
	}

	@Test
	void aManualChangeIsOverwrittenByTheNextQuery() {
		phone();
		wlan.add(MAC);
		service.query();
		registry.set(PresenceService.TARGET, "false", ChangeSource.CCU);
		minutes(1);
		assertEquals("true", home());
	}

	// --- restart -------------------------------------------------------------------------------------

	@Test
	void afterARestartTheStoredStateCountsAndTheWaitingTimeOfPhonesStartsAnew() {
		phone();
		wlan.add(MAC);
		service.query();
		wlan.clear();
		minutes(9);
		now = now.plusSeconds(3600);
		open();
		assertTrue(registry.holds().isHeld(PresenceService.TARGET), "held before the cameras reset their variables");
		service.query();
		assertEquals("true", home());
		minutes(9);
		assertEquals("true", home());
		minutes(1);
		assertEquals("false", home());
	}

	@Test
	void afterARestartDoorsAndMotionOfTheTimeInBetweenAreRead() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		assertEquals("true", home());
		seconds(600);
		door(FRONT);
		seconds(3600);
		open();
		service.query();
		assertEquals("false", home());
	}

	@Test
	void aRunningCheckSurvivesARestart() {
		sensors();
		sample(KITCHEN, 1);
		minutes(20);
		door(FRONT);
		minutes(5);
		open();
		service.query();
		assertEquals("true", home());
		minutes(10);
		assertEquals("false", home());
	}

	// --- other holders -------------------------------------------------------------------------------

	@Test
	void aCameraHoldKeepsTheVariableTrueAndNeverEndsPresence() {
		phone();
		wlan.add(MAC);
		service.query();
		registry.holds().hold(PresenceService.TARGET, "camera keller/PERSON");
		assertFalse(registry.holds().release(PresenceService.TARGET, "camera keller/PERSON"),
				"the camera must not set false while a phone is there");
		registry.holds().hold(PresenceService.TARGET, "camera keller/PERSON");
		wlan.clear();
		minutes(11);
		assertEquals("true", home(), "the hold time of the camera still runs");
		assertTrue(registry.holds().release(PresenceService.TARGET, "camera keller/PERSON"));
		minutes(1);
		assertEquals("false", home());
	}

	// --- settings ------------------------------------------------------------------------------------

	@Test
	void settingsAreCheckedAndSurviveARestart() throws Exception {
		phone();
		sensors();
		PresenceSettings saved = service.settings();
		open();
		assertEquals(saved, service.settings());
		assertThrows(IllegalArgumentException.class, () -> service.saveSettings(saved.withSensors(List.of(HALL), List.of())));
		assertThrows(IllegalArgumentException.class, () -> service.saveSettings(saved.withTimes(5, 10, 15)));
		assertThrows(IllegalArgumentException.class, () -> service.saveSettings(saved.withPhones(
				List.of(saved.phones().get(0), new Phone("Other", null, List.of(MAC))))));
		assertEquals(saved, service.settings());
		assertFalse(Files.readString(dataDir.resolve(PresenceStore.STATE)).contains(MAC));
	}

	@Test
	void withoutSourcesNothingHappens() {
		registry.set(PresenceService.TARGET, "true", ChangeSource.ADMIN);
		minutes(5);
		assertEquals("true", home());
		assertFalse(service.status().active());
	}

	@Test
	void aMissingTargetVariableIsReported() {
		registry.removeCustom(PresenceService.TARGET);
		phone();
		wlan.add(MAC);
		service.query();
		assertTrue(service.status().problem().contains("presence.home"));
	}

	@Test
	void macAddressesInAnyNotation() {
		assertEquals(MAC, MacAddress.parse("aa:bb:cc:dd:ee:01").orElseThrow());
		assertEquals(MAC, MacAddress.parse("AABBCCDDEE01").orElseThrow());
		assertTrue(MacAddress.parse("AA-BB-CC").isEmpty());
	}

}
