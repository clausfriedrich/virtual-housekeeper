package de.clausfriedrich.virtualhousekeeper.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.triggers.Pauses;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioTarget;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler.PlannedAction;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** Triggers that play on imitated speakers: the real scheduler with the real radio service. */
class RadioTriggerTest {

	@TempDir
	Path dataDir;

	private Instant now = Instant.parse("2026-12-29T12:00:00Z");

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

	private final List<String> events = new CopyOnWriteArrayList<>();

	private final List<String> phone = new CopyOnWriteArrayList<>();

	private FakeSonos sonos;

	private FakeSonos.Box kitchen;

	private FakeSonos.Box office;

	private VariableRegistry registry;

	private TriggerRepository triggers;

	private TriggerScheduler scheduler;

	private RadioService radio;

	@BeforeEach
	void start() throws IOException {
		sonos = new FakeSonos("Küche", "Büro");
		sonos.grouped = false;
		kitchen = sonos.boxes.get(0);
		office = sonos.boxes.get(1);
		boot();
		radio.save(new RadioConfig(
				List.of(new Speaker("kueche", "Küche", kitchen.address, 15, true),
						new Speaker("buero", "Büro", office.address, 15)),
				List.of(new Station("talk", "Talk", "http://radio.example/talk", true),
						new Station("off", "Off", "http://radio.example/off", false)),
				LocalTime.of(22, 30), LocalTime.of(6, 30), 25, 120));
		simulation(true);
	}

	@AfterEach
	void stop() {
		radio.close();
		sonos.close();
	}

	/** Like the start of the housekeeper: first the triggers, then the radio. */
	private void boot() {
		EventLog log = new EventLog(clock, ZoneOffset.UTC, events::add);
		List<VariableDefinition> definitions = new java.util.ArrayList<>(Variables.builtIn());
		definitions.add(new VariableDefinition("radio.on", "Radio", VariableType.BOOLEAN, null, true, Visibility.PUBLIC,
				"false", null));
		registry = VariableRegistry.open(dataDir, definitions, clock, log);
		triggers = TriggerRepository.open(dataDir, registry);
		radio = sonos.service(dataDir, log, clock, ZoneOffset.UTC);
		scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock, ZoneOffset.UTC,
				new Random());
		scheduler.usePhone((time, text) -> phone.add(text));
		scheduler.useRadio(radio);
		scheduler.tick();
	}

	private void reboot() {
		flush();
		radio.close();
		boot();
		radio.start();
		flush();
	}

	private void simulation(boolean running) {
		scheduler.setSimulation(running, ChangeSource.ADMIN);
		flush();
	}

	/** Waits until the radio has carried out what was asked before. */
	private void flush() {
		radio.stop("nothing");
	}

	private void at(String time) {
		now = Instant.parse("2026-12-29T" + time + ":00Z");
		scheduler.tick();
		flush();
		radio.tick();
	}

	private static TimePoint time(String time, int random) {
		return new TimePoint(TimePoint.Kind.TIME, LocalTime.parse(time), 0, random);
	}

	private static Trigger trigger(RadioTarget target, String variable, TimePoint start, TimePoint end) {
		return new Trigger("morning", "Radio", true, false, true, EnumSet.allOf(DayOfWeek.class), variable, "true",
				"false", start, end, null, List.of(), false, false, null, null, true, null, target);
	}

	private void save(Map<String, Integer> speakers, String variable) {
		triggers.save(trigger(new RadioTarget(speakers, List.of("off", "talk"), 100), variable, time("14:00", 0),
				time("15:00", 0)));
	}

	private String variable() {
		return registry.get("radio.on").orElseThrow().value().value();
	}

	private String result() {
		return scheduler.status().history().getFirst().result();
	}

	@Test
	void playsInItsWindowAndPutsTheSpeakerBack() {
		save(Map.of("kueche", 12), "radio.on");
		assertEquals(List.of("Küche: Talk", "Küche: off"),
				scheduler.status().plan().stream().map(PlannedAction::device).toList());
		at("13:59");
		assertEquals("STOPPED", kitchen.state);
		at("14:00");
		assertEquals("PLAYING", kitchen.state);
		assertEquals("x-rincon-mp3radio://radio.example/talk", kitchen.uri, "the other station is not active");
		assertEquals(12, kitchen.volume);
		assertEquals("01:01:00", kitchen.sleepTimer);
		assertEquals("true", variable());
		assertEquals(List.of("Radio gestartet"), phone);
		assertTrue(events.stream().anyMatch(e -> e.contains("\"type\":\"started\",\"by\":\"trigger\",\"trigger\":\"Radio\"")),
				events.toString());
		at("15:00");
		assertEquals("STOPPED", kitchen.state);
		assertEquals(40, kitchen.volume);
		assertEquals("false", variable());
		assertEquals(1, phone.size(), "the normal end is not reported");
	}

	@Test
	void playsOnlyDuringTheSimulationAndStopsWithIt() {
		simulation(false);
		save(Map.of("kueche", 12), null);
		at("14:00");
		assertEquals("STOPPED", kitchen.state);
		simulation(true);
		assertEquals("PLAYING", kitchen.state);
		simulation(false);
		assertEquals("STOPPED", kitchen.state);
		assertEquals(40, kitchen.volume);
		simulation(true);
		assertEquals("PLAYING", kitchen.state, "the window still runs");
	}

	@Test
	void stopsWhenSomebodyComesHome() {
		save(Map.of("kueche", 12), null);
		at("14:00");
		assertEquals("PLAYING", kitchen.state);
		scheduler.endSimulationOnReturn("somebody is at home");
		flush();
		assertEquals("STOPPED", kitchen.state);
	}

	private static Trigger always() {
		return new Trigger("morning", "Radio", true, false, false, EnumSet.allOf(DayOfWeek.class), null, null, null,
				time("14:00", 0), time("15:00", 0), null, List.of(), false, false, null, null, true, null,
				new RadioTarget(Map.of("kueche", 12), List.of("talk"), 100));
	}

	@Test
	void withoutTheTickItPlaysWithoutTheSimulation() {
		simulation(false);
		triggers.save(always());
		at("14:00");
		assertEquals("PLAYING", kitchen.state);
		simulation(true);
		simulation(false);
		assertEquals("PLAYING", kitchen.state, "the end of the simulation does not touch it");
		at("15:00");
		assertEquals("STOPPED", kitchen.state);
		assertEquals(40, kitchen.volume);
	}

	@Test
	void theEndOfTheSimulationLeavesOtherMusicAlone() {
		save(Map.of("kueche", 12), null);
		office.state = "PLAYING";
		at("14:00");
		simulation(false);
		assertEquals("STOPPED", kitchen.state);
		assertEquals("PLAYING", office.state);
	}

	@Test
	void skipsTheWindowWhenSomethingElsePlays() {
		kitchen.state = "PLAYING";
		save(Map.of("kueche", 12), "radio.on");
		at("14:00");
		assertEquals("x-rincon-queue:RINCON_1#0", kitchen.uri);
		assertTrue(result().contains("something else is playing"), result());
		assertEquals("false", variable());
		assertTrue(phone.getFirst().startsWith("Radio ausgefallen"), phone.toString());
		kitchen.state = "STOPPED";
		at("14:30");
		assertEquals("STOPPED", kitchen.state, "no second attempt");
	}

	@Test
	void takesAnotherSpeakerWhenOneIsNotReachable() {
		sonos.unplug(kitchen);
		save(Map.of("kueche", 12, "buero", 11), null);
		at("14:00");
		assertEquals("PLAYING", office.state);
		assertEquals(11, office.volume);
		assertEquals("Büro: Talk", scheduler.status().history().getFirst().device());
	}

	@Test
	void goesOnAfterARestartWithinTheWindow() {
		save(Map.of("kueche", 12), "radio.on");
		at("14:00");
		int plays = (int) kitchen.calls.stream().filter("Play"::equals).count();
		now = now.plus(Duration.ofMinutes(10));
		reboot();
		radio.tick();
		assertEquals("PLAYING", kitchen.state);
		assertEquals(plays, kitchen.calls.stream().filter("Play"::equals).count(), "not started again");
		at("15:00");
		assertEquals("STOPPED", kitchen.state);
		assertEquals(40, kitchen.volume);
		assertEquals("false", variable());
	}

	@Test
	void stopsAfterARestartWhenTheWindowIsOver() {
		save(Map.of("kueche", 12), "radio.on");
		at("14:00");
		now = Instant.parse("2026-12-29T16:00:00Z");
		reboot();
		assertEquals("STOPPED", kitchen.state);
		assertEquals(40, kitchen.volume);
		assertEquals("false", variable());
	}

	@Test
	void theQuietHoursAndTheLongestTimeEndItForGood() {
		triggers.save(trigger(new RadioTarget(Map.of("kueche", 12), List.of("talk"), 100), "radio.on", time("14:00", 0),
				time("18:00", 0)));
		at("14:00");
		at("15:59");
		assertEquals("PLAYING", kitchen.state);
		at("16:00");
		assertEquals("STOPPED", kitchen.state);
		assertEquals("false", variable());
		at("17:00");
		assertEquals("STOPPED", kitchen.state);

		triggers.save(trigger(new RadioTarget(Map.of("kueche", 99), List.of("talk"), 100), null, time("22:00", 0),
				time("23:00", 0)));
		at("22:00");
		assertEquals(25, kitchen.volume, "the highest volume counts");
		at("22:30");
		assertEquals("STOPPED", kitchen.state);
		assertEquals("quiet hours", result());
	}

	@Test
	void somebodyPressesStop() {
		save(Map.of("kueche", 12), "radio.on");
		at("14:00");
		at("14:05");
		kitchen.state = "STOPPED";
		at("14:10");
		assertEquals("false", variable());
		assertEquals(40, kitchen.volume);
		at("14:20");
		assertEquals("STOPPED", kitchen.state);
		assertTrue(radio.playing().isEmpty());
	}

	@Test
	void aChangeOfTheTriggerStartsItAnew() {
		save(Map.of("kueche", 12), "radio.on");
		at("14:00");
		save(Map.of("buero", 12), "radio.on");
		flush();
		assertEquals("STOPPED", kitchen.state);
		assertEquals("PLAYING", office.state);
		assertEquals("true", variable());
		save(Map.of("buero", 12), "radio.on");
		flush();
		assertEquals("PLAYING", office.state);
		triggers.delete("morning");
		flush();
		assertEquals("STOPPED", office.state);
		assertEquals("false", variable());
	}

	@Test
	void drawsEveryDayAnewButNotAfterARestart() {
		RadioTarget target = new RadioTarget(Map.of("kueche", 12, "buero", 12), List.of("talk"), 60);
		triggers.save(trigger(target, null, time("14:00", 60), new TimePoint(TimePoint.Kind.DURATION, null, 45, 15)));
		Set<Object> days = new HashSet<>();
		int resting = 0;
		for (int day = 0; day < 60; day++) {
			now = Instant.parse("2027-02-01T00:30:00Z").plus(Duration.ofDays(day));
			scheduler.tick();
			List<PlannedAction> plan = scheduler.status().plan();
			TriggerScheduler again = new TriggerScheduler(registry, triggers, date -> Optional.empty(), clock,
					ZoneOffset.UTC, new Random());
			again.useRadio(radio);
			again.tick();
			assertEquals(plan, again.status().plan());
			assertEquals(plan.isEmpty() ? List.of("Radio") : List.of(), scheduler.status().resting());
			resting += plan.isEmpty() ? 1 : 0;
			if (!plan.isEmpty()) {
				long minutes = Duration.between(plan.getFirst().time(), plan.getLast().time()).toMinutes();
				assertTrue(minutes >= 30 && minutes <= 60, "duration " + minutes);
				days.add(plan.getFirst().time().atZone(ZoneOffset.UTC).toLocalTime());
			}
		}
		assertTrue(resting > 8 && resting < 42, "resting " + resting);
		// The times are drawn to the second from two hours with a random seed: in about one of ten runs two days
		// share one by chance. More than three repetitions would be a pattern.
		assertTrue(days.size() >= 60 - resting - 3, "no fixed pattern: " + days.size() + " of " + (60 - resting));
	}

	@Test
	void theAiPlaysOnlyOnReleasedSpeakersAndWithinTheLimits() {
		assertThrows(IllegalArgumentException.class,
				() -> radio.playForAi("buero", "talk", Duration.ofMinutes(5), null));
		assertThrows(IllegalArgumentException.class,
				() -> radio.playForAi("kueche", "off", Duration.ofMinutes(5), null));
		RadioService.Playing p = radio.playForAi("kueche", "talk", Duration.ofMinutes(500), 90);
		assertEquals(25, p.volume());
		assertEquals(now.plus(Duration.ofMinutes(120)), p.endsAt());
		assertEquals("ai", p.by());
		radio.stopForAi("kueche");
		assertEquals("STOPPED", kitchen.state);
		assertThrows(IllegalArgumentException.class, () -> radio.stopForAi("kueche"), "nothing plays");

		radio.playForAi("kueche", "talk", Duration.ofMinutes(5), null);
		simulation(false);
		assertEquals("STOPPED", kitchen.state, "the end of the simulation stops everything");

		sonos.grouped = true;
		String message = assertThrows(IllegalArgumentException.class,
				() -> radio.playForAi("kueche", "talk", Duration.ofMinutes(5), null)).getMessage();
		assertTrue(message.contains("Büro"), message);
		assertEquals("STOPPED", kitchen.state);
	}

	@Test
	void theTriggerIsStoredWithItsRadio() {
		save(Map.of("kueche", 12), null);
		assertEquals(triggers.list(), TriggerRepository.open(dataDir, registry).list());
		Trigger always = always();
		triggers.save(always);
		assertEquals(always, TriggerRepository.open(dataDir, registry).get("morning").orElseThrow());
		RadioTarget target = new RadioTarget(Map.of("kueche", 12), List.of("talk"), 100);
		assertThrows(IllegalArgumentException.class,
				() -> new Trigger("x", "X", true, false, true, EnumSet.allOf(DayOfWeek.class), null, null, null,
						time("14:00", 0), time("15:00", 0), new Pauses(1, 2, 1, 2), List.of(), false, false, null, null,
						false, null, target));
	}

}
