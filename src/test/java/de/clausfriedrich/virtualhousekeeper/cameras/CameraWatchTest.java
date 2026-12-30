package de.clausfriedrich.virtualhousekeeper.cameras;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatchSettings.Address;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatchSettings.Watched;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

/** The monitoring with a clock the test moves, cameras that answer or not, and a fake Omada controller. */
class CameraWatchTest {

	private static final String MAC = "AA-BB-CC-DD-EE-01";

	private static final String GONE = "camera.gone";

	@TempDir
	Path dir;

	private Instant now = Instant.parse("2026-12-30T10:00:00Z");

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

	/** IP addresses that do not answer. */
	private final Set<String> dead = new HashSet<>();

	/** {@code null}: the controller cannot be reached. */
	private Set<String> connected = Set.of(MAC);

	private final List<String> messages = new ArrayList<>();

	private final List<String> events = new ArrayList<>();

	private VariableRegistry registry;

	private CameraRepository cameras;

	private CameraWatch watch;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dir, List.of(), clock, new EventLog(clock, ZoneOffset.UTC, events::add));
		registry.addCustom(VariableDefinition.custom(GONE, "Cameras", VariableType.BOOLEAN, Visibility.ADMIN, "gone"));
		cameras = CameraRepository.open(dir, registry);
		cameras.save(new CameraSettings(List.of("einfahrt", "keller", "terrasse"), Map.of(), List.of(), true));
		watch = open();
	}

	private CameraWatch open() {
		return new CameraWatch(cameras, registry, a -> !dead.contains(a.ip()), () -> {
			if (connected == null) {
				throw new IllegalStateException("not reachable");
			}
			return connected;
		}, (time, text) -> messages.add(text), dir, clock, ZoneOffset.UTC);
	}

	private void add(String camera, String ip, String mac, String variable) {
		watch.watch(new Watched(camera, Address.parse(ip), mac, variable));
	}

	/** One check a minute, the first one right now. */
	private void minutes(int count) {
		for (int i = 0; i < count; i++) {
			watch.check();
			now = now.plus(Duration.ofMinutes(1));
		}
	}

	private String gone() {
		return registry.get(GONE).orElseThrow().value().value();
	}

	@Test
	void reportsAnOutageOnceAfterTheWaitingTimeAndTheReturn() {
		add("einfahrt", "10.0.0.1", MAC, GONE);
		minutes(1);
		dead.add("10.0.0.1");
		connected = Set.of();
		minutes(3);
		assertEquals(List.of(), messages, "10:01 to 10:03: not three minutes yet");
		minutes(5);
		assertEquals(List.of("Kamera einfahrt nicht erreichbar seit 10:01, in Omada getrennt"), messages);
		assertEquals("true", gone());
		assertTrue(events.stream().anyMatch(e -> e.contains("\"offline\"") && e.contains("einfahrt")), events.toString());
		messages.clear();
		dead.clear();
		minutes(2);
		assertEquals(List.of("Kamera einfahrt wieder erreichbar nach 8 min"), messages);
		assertEquals("false", gone());
	}

	@Test
	void aRestartOfTheCameraIsNotReported() {
		add("einfahrt", "10.0.0.1", null, GONE);
		minutes(1);
		for (int i = 0; i < 3; i++) {
			dead.add("10.0.0.1");
			minutes(3);
			dead.clear();
			minutes(1);
		}
		assertEquals(List.of(), messages);
		assertEquals("false", gone());
	}

	@Test
	void theAnswerOfTheCameraCountsNotOmada() {
		add("einfahrt", "10.0.0.1", MAC, null);
		connected = Set.of();
		minutes(10);
		assertEquals(List.of(), messages);
		assertEquals(CameraWatch.Omada.DISCONNECTED, watch.status().cameras().get(0).omada());
		connected = Set.of(MAC);
		dead.add("10.0.0.1");
		minutes(4);
		assertEquals(List.of("Kamera einfahrt nicht erreichbar seit 10:10, in Omada noch verbunden"), messages);
	}

	@Test
	void camerasThatGoTogetherAreOneMessage() {
		add("einfahrt", "10.0.0.1", null, null);
		add("keller", "10.0.0.2", null, null);
		minutes(1);
		dead.add("10.0.0.1");
		minutes(1);
		dead.add("10.0.0.2");
		minutes(6);
		assertEquals(List.of("Kamera einfahrt nicht erreichbar seit 10:01; Kamera keller nicht erreichbar seit 10:02; "
				+ "Alle überwachten Kameras sind weg, vielleicht liegt es am Switch oder am Strom"), messages);
	}

	@Test
	void anOutageOfOmadaIsAMessageOfItsOwn() {
		add("einfahrt", "10.0.0.1", MAC, null);
		connected = null;
		minutes(10);
		assertEquals(List.of(), messages);
		minutes(5);
		assertEquals(List.of("Omada-Controller nicht erreichbar seit 10:00, die Kameras werden weiter direkt geprüft"),
				messages);
		assertEquals(0, watch.status().offline());
		messages.clear();
		connected = Set.of(MAC);
		minutes(2);
		assertEquals(List.of("Omada-Controller wieder erreichbar nach 15 min"), messages);
	}

	@Test
	void anOutageIsNotReportedAgainAfterARestartOfTheHousekeeper() {
		add("einfahrt", "10.0.0.1", null, GONE);
		minutes(1);
		dead.add("10.0.0.1");
		minutes(5);
		assertEquals(1, messages.size());
		watch = open();
		minutes(5);
		assertEquals(1, messages.size());
		assertEquals(1, watch.status().offline());
		dead.clear();
		minutes(1);
		assertEquals("Kamera einfahrt wieder erreichbar nach 10 min", messages.get(1));
	}

	@Test
	void aWrongAddressIsNamedAsSuch() {
		dead.add("10.0.0.9");
		add("einfahrt", "10.0.0.9", null, null);
		minutes(5);
		assertEquals(List.of("Kamera einfahrt noch nie erreicht, bitte Adresse prüfen"), messages);
	}

	@Test
	void deletingTheCameraEndsTheMonitoringAndReleasesTheVariable() {
		add("einfahrt", "10.0.0.1", null, GONE);
		dead.add("10.0.0.1");
		minutes(5);
		assertEquals("true", gone());
		cameras.save(new CameraSettings(List.of("keller"), Map.of(), List.of(), true));
		assertEquals(List.of(), watch.settings().cameras());
		assertEquals("false", gone());
	}

	@Test
	void rejectsWhatCannotWork() {
		for (String address : List.of("", "camera.example", "10.0.0.256", "10.0.0.1:0", "10.0.0.1:70000", "10.0.0.1/x")) {
			assertThrows(IllegalArgumentException.class, () -> Address.parse(address), address);
		}
		assertEquals(new Address("10.0.0.1", 9000), Address.parse(" 10.0.0.1 "));
		assertEquals("10.0.0.1:443", Address.parse("10.0.0.1:443").toString());
		assertThrows(IllegalArgumentException.class, () -> add("garage", "10.0.0.1", null, null));
		assertThrows(IllegalArgumentException.class, () -> add("keller", "10.0.0.1", null, "presence.simulation"));
		add("einfahrt", "10.0.0.1", MAC, null);
		assertThrows(IllegalArgumentException.class, () -> add("keller", "10.0.0.1", null, null));
		assertThrows(IllegalArgumentException.class, () -> add("keller", "10.0.0.2", MAC, null));
		assertThrows(IllegalArgumentException.class, () -> watch.setWaitMinutes(0));
		assertEquals(1, watch.settings().cameras().size());
	}

	@Test
	void anOpenAndAClosedPortAreAnAnswer() throws Exception {
		TcpProbe probe = new TcpProbe(Duration.ofMillis(500));
		int port;
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			port = server.getLocalPort();
			assertTrue(probe.answers(new Address("127.0.0.1", port)));
		}
		assertTrue(probe.answers(new Address("127.0.0.1", port)), "refused");
	}

	@Test
	void noAnswerInTimeIsNoAnswer() throws Exception {
		List<Socket> waiting = new ArrayList<>();
		// Nobody accepts: once the queue is full, further connections get no answer, like a device that is gone.
		try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			for (int i = 0; i < 2; i++) {
				waiting.add(new Socket(server.getInetAddress(), server.getLocalPort()));
			}
			assertFalse(new TcpProbe(Duration.ofMillis(300)).answers(new Address("127.0.0.1", server.getLocalPort())));
		}
		finally {
			for (Socket socket : waiting) {
				socket.close();
			}
		}
	}

}
