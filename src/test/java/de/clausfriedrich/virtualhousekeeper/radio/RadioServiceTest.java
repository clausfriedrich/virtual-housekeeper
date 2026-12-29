package de.clausfriedrich.virtualhousekeeper.radio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;

/** Plays on imitated speakers; the clock stands still unless a test moves it. */
class RadioServiceTest {

	private static final String STREAM = "x-rincon-mp3radio://radio.example/talk?a=1&b=2";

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

	private FakeSonos sonos;

	private FakeSonos.Box box;

	private RadioService radio;

	@BeforeEach
	void start() throws IOException {
		speakers("Küche");
	}

	@AfterEach
	void stop() {
		radio.close();
		sonos.close();
	}

	private void speakers(String... rooms) throws IOException {
		if (sonos != null) {
			stop();
		}
		sonos = new FakeSonos(rooms);
		box = sonos.boxes.getFirst();
		radio = open();
		radio.save(new RadioConfig(List.of(new Speaker("kueche", "Küche", box.address, 15)),
				List.of(new Station("talk", "Talk & <Mehr>", "http://radio.example/talk?a=1&b=2", true)),
				LocalTime.of(22, 30), LocalTime.of(6, 30), 25, 120));
	}

	private RadioService open() {
		return sonos.service(dataDir, new EventLog(clock, ZoneOffset.UTC, events::add), clock, ZoneOffset.UTC);
	}

	private void after(Duration time) {
		now = now.plus(time);
		radio.tick();
	}

	private String lastEvent() {
		return events.getLast();
	}

	@Test
	void playsAStationAndPutsTheSpeakerBack() {
		radio.test("kueche", "talk");
		assertEquals("PLAYING", box.state);
		assertEquals(STREAM, box.uri);
		assertTrue(box.metadata.contains("<dc:title>Talk &amp; &lt;Mehr&gt;</dc:title>"), box.metadata);
		assertEquals(15, box.volume);
		assertEquals("00:01:30", box.sleepTimer);
		assertTrue(lastEvent().contains("\"group\":\"radio\",\"type\":\"started\",\"by\":\"admin\""), lastEvent());
		assertEquals("Talk & <Mehr>", radio.speakers().getFirst().playback().title());
		assertEquals(1, radio.playing().size());

		after(Duration.ofSeconds(29));
		assertEquals("PLAYING", box.state);
		assertNull(radio.lastProblem());
		after(Duration.ofSeconds(1));
		assertEquals("STOPPED", box.state);
		assertEquals("x-rincon-queue:RINCON_1#0", box.uri);
		assertEquals("3", box.track);
		assertEquals(40, box.volume);
		assertEquals("", box.sleepTimer);
		assertTrue(lastEvent().contains("\"type\":\"stopped\""), lastEvent());
		assertTrue(radio.playing().isEmpty());
	}

	@Test
	void leavesASpeakerAloneThatPlaysSomethingElse() {
		box.state = "PLAYING";
		String message = assertThrows(IllegalArgumentException.class, () -> radio.test("kueche", "talk")).getMessage();
		assertTrue(message.contains("something else is playing"), message);
		assertEquals("x-rincon-queue:RINCON_1#0", box.uri);
		assertEquals(40, box.volume);
		assertTrue(lastEvent().contains("\"type\":\"skipped\""), lastEvent());
	}

	@Test
	void doesNotStopWhatSomebodyChoseMeanwhile() {
		radio.test("kueche", "talk");
		box.uri = "x-sonosapi-stream:other";
		after(RadioService.TEST);
		assertEquals("PLAYING", box.state);
		assertEquals("x-sonosapi-stream:other", box.uri);
		assertEquals(15, box.volume, "nothing is changed any more");
		assertTrue(radio.playing().isEmpty());
		assertTrue(lastEvent().contains("left alone"), lastEvent());
	}

	@Test
	void keepsAVolumeChangedByHand() {
		radio.test("kueche", "talk");
		box.volume = 20;
		after(RadioService.TEST);
		assertEquals("STOPPED", box.state);
		assertEquals(20, box.volume);
	}

	@Test
	void nothingPlaysInTheQuietHours() {
		now = Instant.parse("2026-12-29T22:30:00Z");
		assertThrows(IllegalArgumentException.class, () -> radio.test("kueche", "talk"));
		assertEquals("STOPPED", box.state);
		now = Instant.parse("2026-12-29T22:29:50Z");
		radio.test("kueche", "talk");
		after(Duration.ofSeconds(10));
		assertEquals("STOPPED", box.state);
		assertTrue(lastEvent().contains("quiet hours"), lastEvent());
	}

	@Test
	void theHighestVolumeLimitsTheSpeaker() {
		RadioConfig c = radio.config();
		radio.save(new RadioConfig(c.speakers(), c.stations(), null, null, 10, 120));
		radio.test("kueche", "talk");
		assertEquals(10, box.volume);
	}

	@Test
	void stopsAfterARestart() throws IOException {
		radio.test("kueche", "talk");
		radio.close();
		radio = open();
		assertEquals(1, radio.playing().size());
		radio.tick();
		assertEquals("STOPPED", box.state);
		assertEquals(40, box.volume);
		assertTrue(Files.readString(dataDir.resolve(RadioRun.FILE)).contains("\"runs\" : [ ]"));
	}

	@Test
	void triesAgainWhenTheSpeakerIsNotReachableAtTheEnd() throws IOException {
		radio.test("kueche", "talk");
		sonos.unplug(box);
		after(RadioService.TEST);
		assertTrue(lastEvent().contains("\"type\":\"stop_failed\""), lastEvent());
		int written = events.size();
		after(RadioService.RETRY);
		assertEquals(written, events.size(), "reported only once");
		sonos.plugIn(box);
		after(RadioService.RETRY);
		assertEquals("STOPPED", box.state);
		assertEquals(40, box.volume);
	}

	@Test
	void aSpeakerWithoutPowerIsReported() {
		sonos.unplug(box);
		String message = assertThrows(IllegalArgumentException.class, () -> radio.test("kueche", "talk")).getMessage();
		assertTrue(message.contains("not reachable"), message);
		assertTrue(lastEvent().contains("\"type\":\"failed\""), lastEvent());
		assertNotNull(radio.speakers().getFirst().error());
	}

	@Test
	void aRefusedStartPutsTheVolumeBack() {
		box.refuse = "Play";
		String message = assertThrows(IllegalArgumentException.class, () -> radio.test("kueche", "talk")).getMessage();
		assertTrue(message.contains("UPnP error 701"), message);
		assertEquals(40, box.volume);
		assertEquals("x-rincon-queue:RINCON_1#0", box.uri);
		assertTrue(radio.playing().isEmpty());
	}

	@Test
	void aStreamThatDoesNotPlayIsReported() {
		box.streamFails = true;
		radio.test("kueche", "talk");
		after(RadioService.CHECK_AFTER);
		assertTrue(radio.lastProblem().contains("did not play"), radio.lastProblem());
		assertEquals(40, box.volume);
		assertTrue(radio.playing().isEmpty());
	}

	@Test
	void theAdminStopsIt() {
		radio.test("kueche", "talk");
		radio.stop(radio.playing().getFirst().id());
		assertEquals("STOPPED", box.state);
		assertEquals(40, box.volume);
	}

	@Test
	void inAGroupTheCoordinatorPlaysAndEveryRoomGetsItsVolumeBack() throws IOException {
		speakers("Wohnen", "Küche");
		FakeSonos.Box second = sonos.boxes.get(1);
		second.volume = 55;
		radio.save(radio.config().withSpeakers(List.of(new Speaker("kueche", "Küche", second.address, 12))));
		assertEquals(2, radio.speakers().getFirst().group().members().size());
		assertFalse(radio.speakers().getFirst().playback().playing(), "the state of the coordinator counts");
		radio.test("kueche", "talk");
		assertEquals(STREAM, box.uri);
		assertFalse(second.calls.contains("SetAVTransportURI"));
		assertEquals(12, box.volume);
		assertEquals(12, second.volume);
		after(RadioService.TEST);
		assertEquals(40, box.volume);
		assertEquals(55, second.volume);
	}

	@Test
	void aStereoPairIsOneSpeaker() throws IOException {
		speakers("Küche", "Küche");
		FakeSonos.Box right = sonos.boxes.get(1);
		String map = "ChannelMapSet=\"" + box.id() + ":LF,LF;" + right.id() + ":RF,RF\"";
		box.extra = map;
		right.extra = map + " Invisible=\"1\"";
		SpeakerControl.Group group = sonos.client().group(right.address);
		assertTrue(group.stereoPair());
		assertEquals(box.id(), group.self().id());
		assertEquals(1, group.members().size());
	}

	@Test
	void settingsSurviveARestart() {
		assertEquals(radio.config(), open().config());
	}

	@Test
	void httpsStaysInTheAddress() {
		assertEquals("x-rincon-mp3radio://https://a.example/x", SonosClient.radioUri("https://a.example/x"));
	}

	@Test
	void refusesWrongSettings() {
		for (String address : List.of("8.8.8.8", "kueche", "192.168.1.300", "")) {
			assertThrows(IllegalArgumentException.class, () -> new Speaker("a", "A", address, 15), address);
		}
		assertThrows(IllegalArgumentException.class, () -> new Station("a", "A", "file:///etc/passwd", true));
		Speaker a = new Speaker("a", "A", "192.168.1.2", 15);
		RadioConfig c = RadioConfig.DEFAULT;
		assertThrows(IllegalArgumentException.class,
				() -> c.withSpeakers(List.of(a, new Speaker("b", "B", "192.168.1.2", 15))));
		assertThrows(IllegalArgumentException.class,
				() -> new RadioConfig(List.of(), List.of(), LocalTime.NOON, null, 25, 120));
		assertEquals("kueche-2", RadioConfig.newId("Küche", List.of("kueche")));
	}

}
