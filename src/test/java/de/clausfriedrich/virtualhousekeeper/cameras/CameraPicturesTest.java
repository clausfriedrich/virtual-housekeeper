package de.clausfriedrich.virtualhousekeeper.cameras;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.phone.Pushover;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** The check with a clock the test moves and pictures it chooses. */
class CameraPicturesTest {

	private static final byte[] CLEAR = FakeReolink.scene(640, 360, 1);

	private static final byte[] COVERED = FakeReolink.covered(640, 360, 10, 6);

	private static final String COVER = "camera.covered";

	@TempDir
	Path dir;

	private Instant now = Instant.parse("2027-01-01T10:00:00Z");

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

	/** {@code null}: the camera gives none. */
	private byte[] picture = CLEAR;

	private byte[] large = CLEAR;

	private final PictureSource source = new PictureSource() {

		@Override
		public byte[] picture(Access access, boolean wantLarge) {
			if (picture == null) {
				throw new PictureException("no answer in time");
			}
			return wantLarge ? large : picture;
		}

		@Override
		public String fingerprint(String ip) {
			return "AA:BB";
		}

	};

	private final List<String> messages = new ArrayList<>();

	private final List<byte[]> attached = new ArrayList<>();

	private final PhoneMessages phone = new PhoneMessages() {

		@Override
		public void send(Instant time, String text) {
			send(time, text, null);
		}

		@Override
		public void send(Instant time, String text, byte[] jpeg) {
			messages.add(text);
			attached.add(jpeg);
		}

	};

	private final List<String> events = new ArrayList<>();

	private final List<String> values = new ArrayList<>();

	private final Map<String, String> addresses = new HashMap<>(Map.of("einfahrt", "10.0.0.1", "keller", "10.0.0.2"));

	private VariableRegistry registry;

	private CameraRepository cameras;

	private CameraPictures pictures;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dir, List.of(), clock, new EventLog(clock, ZoneOffset.UTC, events::add));
		registry.addCustom(VariableDefinition.custom(COVER, "Cameras", VariableType.BOOLEAN, Visibility.ADMIN, "covered"));
		cameras = CameraRepository.open(dir, registry);
		cameras.save(new CameraSettings(List.of("einfahrt", "keller"), Map.of(), List.of(), true));
		pictures = open();
	}

	private CameraPictures open() {
		return new CameraPictures(cameras, addresses::get, source, phone, registry,
				date -> Optional.empty(), dir, clock, ZoneOffset.UTC, values::add);
	}

	private void minutes(int count) {
		for (int i = 0; i < count; i++) {
			pictures.check();
			now = now.plus(Duration.ofMinutes(1));
		}
	}

	private CameraPictures.CameraStatus status() {
		return pictures.status().getFirst();
	}

	@Test
	void aCoveredLensIsNearlyEmptyAndASceneIsNot() {
		assertTrue(PictureMeasure.of(CLEAR).empty() < 10, PictureMeasure.of(CLEAR).toString());
		for (byte[] jpeg : List.of(COVERED, FakeReolink.covered(640, 360, 200, 10), FakeReolink.covered(4608, 2592, 90, 25))) {
			assertTrue(PictureMeasure.of(jpeg).empty() > 90, PictureMeasure.of(jpeg).toString());
		}
		assertTrue(PictureMeasure.of(FakeReolink.scene(4608, 2592, 2)).empty() < 10);
		assertTrue(PictureMeasure.of(FakeReolink.scene(4608, 1728, 2)).empty() < 10, "two lenses side by side");
		assertThrows(PictureSource.PictureException.class, () -> PictureMeasure.of(new byte[] { -1, -40, 0, 0 }));
	}

	@Test
	void withoutALimitItOnlyMeasures() {
		pictures.save("einfahrt", false, null, null, null, null);
		picture = COVERED;
		minutes(10);
		assertEquals(List.of(), messages);
		assertEquals(10, values.size());
		assertTrue(values.getFirst().matches("2027-01-01T10:00:00Z camera=einfahrt phase=day empty=9\\d brightness=\\d+ "
				+ "contrast=\\d+\\.\\d"), values.getFirst());
		assertTrue(status().empty() > 90);
	}

	@Test
	void sendsThePictureOnceAfterThreeMinutesAndReportsTheEnd() {
		pictures.save("einfahrt", true, 90, null, null, null);
		assertEquals("AA:BB", status().checked().fingerprint());
		minutes(1);
		picture = COVERED;
		large = COVERED;
		minutes(3);
		assertEquals(List.of(), messages, "10:01 to 10:03: not three minutes yet");
		minutes(5);
		assertEquals(List.of("Kamera einfahrt vermutlich abgedeckt seit 10:01"), messages);
		assertSame(COVERED, attached.getFirst());
		assertTrue(events.stream().anyMatch(e -> e.contains("\"covered\"") && e.contains("einfahrt")), events.toString());

		pictures = open();
		minutes(5);
		assertEquals(1, messages.size(), "a restart does not repeat it");

		picture = CLEAR;
		minutes(1);
		assertEquals(1, messages.size(), "one clear picture is not enough");
		minutes(1);
		assertEquals("Kamera einfahrt wieder freie Sicht nach 14 min", messages.getLast());
		assertNull(attached.getLast());
		assertNull(status().coveredSince());
	}

	@Test
	void sendsTheSmallPictureIfTheLargeOneIsTooLarge() {
		pictures.save("einfahrt", false, 90, null, null, null);
		picture = COVERED;
		large = new byte[Pushover.MAX_PICTURE + 1];
		minutes(4);
		assertSame(COVERED, attached.getFirst());
		assertSame(COVERED, pictures.currentPicture("einfahrt"));
	}

	@Test
	void noPictureNeverMeansCovered() {
		pictures.save("einfahrt", false, 90, null, null, null);
		picture = COVERED;
		minutes(2);
		picture = null;
		minutes(10);
		assertEquals("no answer in time", status().error());
		picture = COVERED;
		minutes(3);
		assertEquals(List.of(), messages, "the time without pictures does not count");
		minutes(1);
		assertEquals(1, messages.size());
		addresses.clear();
		minutes(1);
		assertEquals("no IP address: enter it under Monitoring", status().error());
	}

	@Test
	void removingTheLimitEndsTheReportSilently() {
		pictures.save("einfahrt", false, 90, null, null, null);
		picture = COVERED;
		minutes(5);
		assertNotNull(status().coveredSince());
		pictures.save("einfahrt", false, null, null, null, null);
		assertNull(status().coveredSince());
		assertEquals(1, messages.size());
	}

	@Test
	void keepsTheCertificateUntilTheAdminAcceptsAnother() {
		pictures.save("einfahrt", true, null, null, null, null);
		pictures.save("einfahrt", true, 80, 95, null, null);
		assertEquals(new CameraPictures.Checked(true, "AA:BB", 80, 95, null, null), open().status().getFirst().checked());
		assertThrows(IllegalArgumentException.class, () -> pictures.save("einfahrt", true, 101, null, null, null));
		assertThrows(IllegalArgumentException.class, () -> pictures.save("garten", true, null, null, null, null));
		cameras.save(new CameraSettings(List.of("keller"), Map.of(), List.of(), true));
		assertEquals(List.of(), pictures.status(), "a deleted camera is no longer checked");
		assertFalse(pictures.status().stream().anyMatch(s -> s.camera().equals("einfahrt")));
	}

	private String variable() {
		return registry.get(COVER).orElseThrow().value().value();
	}

	@Test
	void theVariableIsTrueWhileTheLensIsCovered() {
		pictures.save("einfahrt", false, 90, null, COVER, null);
		minutes(1);
		assertEquals("false", variable());
		picture = COVERED;
		minutes(3);
		assertEquals("false", variable(), "not three minutes yet");
		minutes(1);
		assertEquals("true", variable());
		picture = null;
		minutes(5);
		assertEquals("true", variable(), "no picture changes nothing");
		pictures = open();
		minutes(1);
		picture = CLEAR;
		minutes(1);
		assertEquals("true", variable(), "one clear picture is not enough");
		minutes(1);
		assertEquals("false", variable());
		picture = null;
		minutes(5);
		assertEquals("false", variable());
	}

	@Test
	void withoutALimitTheVariableIsNeverSet() {
		registry.set(COVER, "true", ChangeSource.ADMIN);
		pictures.save("einfahrt", false, null, null, COVER, null);
		minutes(5);
		picture = COVERED;
		minutes(5);
		assertEquals("true", variable());
	}

	@Test
	void camerasCanShareAVariable() {
		picture = COVERED;
		pictures.save("einfahrt", false, 90, null, COVER, null);
		pictures.save("keller", false, 90, null, COVER, null);
		minutes(4);
		pictures.remove("einfahrt");
		assertEquals("true", variable(), "the other one is still covered");
		pictures.save("keller", false, null, null, COVER, null);
		assertEquals("false", variable(), "without a limit nothing would end it");
	}

	@Test
	void anotherVariableTakesOverAtOnce() {
		registry.addCustom(VariableDefinition.custom("camera.other", "Cameras", VariableType.BOOLEAN, Visibility.ADMIN, null));
		picture = COVERED;
		pictures.save("einfahrt", false, 90, null, COVER, null);
		minutes(4);
		pictures.save("einfahrt", false, 90, null, "camera.other", null);
		assertEquals("false", variable());
		assertEquals("true", registry.get("camera.other").orElseThrow().value().value());
		assertEquals("camera.other", open().status().getFirst().checked().variable());
		assertThrows(IllegalArgumentException.class, () -> pictures.save("einfahrt", false, 90, null, "gibt.es.nicht", null));
	}

	@Test
	void writesTheMeasuredShareIntoANumberVariableWithoutFillingTheEventLog() {
		String percent = "camera.empty";
		registry.addCustom(VariableDefinition.custom(percent, "Cameras", VariableType.NUMBER, Visibility.ADMIN, null));
		pictures.save("einfahrt", false, null, null, null, percent);
		List<String> written = new ArrayList<>();
		registry.addChangeListener((v, source) -> written.add(v.value().value()));
		int before = events.size();
		minutes(1);
		picture = COVERED;
		minutes(1);
		String covered = Integer.toString(PictureMeasure.of(COVERED).empty());
		assertEquals(List.of(Integer.toString(PictureMeasure.of(CLEAR).empty()), covered), written, "also without a limit");
		picture = null;
		minutes(3);
		assertEquals(covered, registry.get(percent).orElseThrow().value().value(), "no picture changes nothing");
		assertEquals(before, events.size(), "not one event per minute");
		assertEquals(percent, open().status().getFirst().checked().emptyVariable());
		assertTrue(pictures.uses(percent));
		assertThrows(IllegalArgumentException.class, () -> pictures.save("keller", false, null, null, null, percent),
				"two cameras would overwrite each other");
		assertThrows(IllegalArgumentException.class, () -> pictures.save("keller", false, null, null, null, COVER), "not a number");
	}

}
