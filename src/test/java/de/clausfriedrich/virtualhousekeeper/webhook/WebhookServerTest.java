package de.clausfriedrich.virtualhousekeeper.webhook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraDetection;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the real webhook server on a free local port, sends requests the way a camera would and
 * checks the raw log after closing the server (closing writes everything still queued).
 */
class WebhookServerTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-12T05:30:00Z"), ZoneOffset.UTC);

	private static final String SAMPLE = """
			{"alarm":{"alarmTime":"2026-12-12 06:30:00","channel":0,"channelName":"Einfahrt",\
			"device":"Reolink","deviceModel":"RLC-810A","message":"","name":"Einfahrt",\
			"time":"2026-12-12 06:30:00","type":"PEOPLE"},"secret":"","type":"alarm"}""";

	@TempDir
	Path dataDir;

	private final HttpClient http = HttpClient.newHttpClient();

	private final List<CameraDetection> detections = new CopyOnWriteArrayList<>();

	private volatile boolean rawLog = true;

	private final WebhookActivity activity = new WebhookActivity();

	private static final String KEY = "TestKey123456789";

	private WebhookServer start() throws Exception {
		WebhookConfig config = new WebhookConfig(true, "127.0.0.1", 0, dataDir.resolve("logs/reolink-raw.log"));
		return WebhookServer.start(config, CLOCK, ZoneId.of("Europe/Berlin"), detections::add, () -> rawLog, activity,
				(camera, key) -> KEY.equals(key));
	}

	/** With the right key. */
	private HttpResponse<String> post(WebhookServer server, String path, byte[] body) throws Exception {
		return postRaw(server, path + (path.contains("?") ? "&" : "?") + "key=" + KEY, body);
	}

	private HttpResponse<String> postRaw(WebhookServer server, String path, byte[] body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + path))
			.header("Content-Type", "application/json")
			.header("X-Test", "one")
			.POST(HttpRequest.BodyPublishers.ofByteArray(body))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private List<JsonNode> logLines() throws Exception {
		Path current = dataDir.resolve("logs/reolink-raw.0.log");
		List<JsonNode> lines = new ArrayList<>();
		JsonMapper json = JsonMapper.builder().build();
		for (String line : Files.readAllLines(current, StandardCharsets.UTF_8)) {
			lines.add(json.readTree(line));
		}
		return lines;
	}

	@Test
	void validJsonIsAnsweredWith200AndLoggedCompletely() throws Exception {
		try (WebhookServer server = start()) {
			HttpResponse<String> response = post(server, "/hooks/reolink/einfahrt?x=1",
					SAMPLE.getBytes(StandardCharsets.UTF_8));
			assertEquals(200, response.statusCode());
		}
		List<JsonNode> lines = logLines();
		assertEquals(1, lines.size());
		JsonNode line = lines.get(0);
		assertEquals("2026-12-12T06:30:00+01:00", line.get("receivedAt").asString());
		assertEquals("einfahrt", line.get("camera").asString());
		assertEquals("127.0.0.1", line.get("remoteAddress").asString());
		assertEquals("POST", line.get("method").asString());
		assertEquals("/hooks/reolink/einfahrt", line.get("path").asString());
		assertEquals("x=1&key=***", line.get("query").asString());
		assertEquals(SAMPLE, line.get("body").asString());
		assertTrue(line.get("bodyIsJson").asBoolean());
		assertFalse(line.get("truncated").asBoolean());
		assertEquals(SAMPLE.getBytes(StandardCharsets.UTF_8).length, line.get("bodyBytes").asLong());
		boolean testHeader = false;
		boolean contentType = false;
		for (JsonNode header : line.get("headers")) {
			testHeader |= header.get(0).asString().equalsIgnoreCase("X-Test") && header.get(1).asString().equals("one");
			contentType |= header.get(0).asString().equalsIgnoreCase("Content-Type")
					&& header.get(1).asString().equals("application/json");
		}
		assertTrue(testHeader, "custom header logged");
		assertTrue(contentType, "content type logged");
	}

	@Test
	void activityShowsRunningServerAndLastRequest() throws Exception {
		try (WebhookServer server = start()) {
			assertTrue(activity.running());
			assertNull(activity.lastRequest());
			assertEquals(404, post(server, "/hooks/reolink/", new byte[0]).statusCode());
			assertNull(activity.lastRequest(), "a request without camera does not count");
			post(server, "/hooks/reolink/einfahrt", SAMPLE.getBytes(StandardCharsets.UTF_8));
			assertEquals(CLOCK.instant(), activity.lastRequest());
		}
		assertFalse(activity.running());
	}

	@Test
	void invalidJsonIsAlsoAnsweredWith200AndLogged() throws Exception {
		try (WebhookServer server = start()) {
			assertEquals(200, post(server, "/hooks/reolink/garten", "{kaputt".getBytes(StandardCharsets.UTF_8))
				.statusCode());
			assertEquals(200, post(server, "/hooks/reolink/garten", new byte[0]).statusCode());
		}
		List<JsonNode> lines = logLines();
		assertEquals(2, lines.size());
		assertEquals("{kaputt", lines.get(0).get("body").asString());
		assertFalse(lines.get(0).get("bodyIsJson").asBoolean());
		assertEquals("", lines.get(1).get("body").asString());
		assertEquals(0, lines.get(1).get("bodyBytes").asLong());
	}

	@Test
	void bodyThatIsNotUtf8IsLoggedAsBase64() throws Exception {
		byte[] body = { (byte) 0xff, (byte) 0xfe, 0x41 };
		try (WebhookServer server = start()) {
			assertEquals(200, post(server, "/hooks/reolink/garten", body).statusCode());
		}
		JsonNode line = logLines().get(0);
		assertNull(line.get("body"));
		assertEquals(Base64.getEncoder().encodeToString(body), line.get("bodyBase64").asString());
	}

	@Test
	void largeBodyIsCutOff() throws Exception {
		byte[] body = new byte[ReolinkWebhookServlet.MAX_BODY_BYTES + 100];
		java.util.Arrays.fill(body, (byte) 'a');
		try (WebhookServer server = start()) {
			assertEquals(200, post(server, "/hooks/reolink/garten", body).statusCode());
		}
		JsonNode line = logLines().get(0);
		assertTrue(line.get("truncated").asBoolean());
		assertEquals(body.length, line.get("bodyBytes").asLong());
		assertEquals(ReolinkWebhookServlet.MAX_BODY_BYTES, line.get("body").asString().length());
		assertFalse(line.get("bodyIsJson").asBoolean());
	}

	@Test
	void invalidCameraNamesGet404AndAreNotLogged() throws Exception {
		try (WebhookServer server = start()) {
			assertEquals(404, post(server, "/hooks/reolink/", new byte[0]).statusCode());
			assertEquals(404, post(server, "/hooks/reolink/Einfahrt", new byte[0]).statusCode());
			assertEquals(404, post(server, "/hooks/reolink/a/b", new byte[0]).statusCode());
			assertEquals(404, post(server, "/hooks/reolink/a%20b", new byte[0]).statusCode());
			// Other paths belong to no servlet; Jetty's default servlet refuses the POST.
			assertEquals(405, post(server, "/mcp", new byte[0]).statusCode());
		}
		Path current = dataDir.resolve("logs/reolink-raw.0.log");
		assertTrue(!Files.exists(current) || Files.readAllLines(current).isEmpty());
	}

	@Test
	void getIsNotAllowed() throws Exception {
		try (WebhookServer server = start()) {
			HttpRequest request = HttpRequest
				.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/hooks/reolink/garten"))
				.GET()
				.build();
			assertEquals(405, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
		}
	}

	@Test
	void appendsAfterRestart() throws Exception {
		try (WebhookServer server = start()) {
			post(server, "/hooks/reolink/garten", "1".getBytes(StandardCharsets.UTF_8));
		}
		try (WebhookServer server = start()) {
			post(server, "/hooks/reolink/garten", "2".getBytes(StandardCharsets.UTF_8));
		}
		List<JsonNode> lines = logLines();
		assertEquals(2, lines.size());
		assertEquals("1", lines.get(0).get("body").asString());
		assertEquals("2", lines.get(1).get("body").asString());
	}

	/** As sent by a TrackMix: JSON body although the header says form data. */
	private static final String TRACKMIX = "{\"alarm\":{\"title\":\"Camera Alert\","
			+ "\"message\":\"Person is detected from Keller.\",\"name\":\"Person Detected from Keller.\","
			+ "\"type\":\"PEOPLE\",\"device\":\"Keller\",\"channel\":1,\"channelName\":\"\","
			+ "\"deviceModel\":\"Reolink TrackMix PoE\",\"alarmTime\":\"2026-12-12T06:39:23.000+0000\"}}";

	@Test
	void detectionIsHandedOnWhateverTheContentType() throws Exception {
		try (WebhookServer server = start()) {
			HttpRequest request = HttpRequest
				.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/hooks/reolink/keller?key=" + KEY))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(TRACKMIX))
				.build();
			assertEquals(200, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
		}
		assertEquals(List.of(new CameraDetection("keller", "PEOPLE", CLOCK.instant(), "2026-12-12T06:39:23.000+0000")),
				detections);
	}

	@Test
	void invalidBodyIsNotHandedOn() throws Exception {
		try (WebhookServer server = start()) {
			assertEquals(200, post(server, "/hooks/reolink/keller", "{kaputt".getBytes(StandardCharsets.UTF_8))
				.statusCode());
			assertEquals(200, post(server, "/hooks/reolink/keller", "{\"x\":1}".getBytes(StandardCharsets.UTF_8))
				.statusCode());
		}
		assertTrue(detections.isEmpty());
	}

	@Test
	void rawLogCanBeSwitchedOff() throws Exception {
		rawLog = false;
		try (WebhookServer server = start()) {
			assertEquals(200, post(server, "/hooks/reolink/keller", TRACKMIX.getBytes(StandardCharsets.UTF_8))
				.statusCode());
		}
		Path current = dataDir.resolve("logs/reolink-raw.0.log");
		assertTrue(!Files.exists(current) || Files.readAllLines(current).isEmpty());
		assertEquals(1, detections.size());
	}

	@Test
	void missingOrWrongKeyIsRejectedAndNotLogged() throws Exception {
		try (WebhookServer server = start()) {
			byte[] body = TRACKMIX.getBytes(StandardCharsets.UTF_8);
			assertEquals(403, postRaw(server, "/hooks/reolink/keller", body).statusCode());
			assertEquals(403, postRaw(server, "/hooks/reolink/keller?key=falsch", body).statusCode());
			assertEquals(403, postRaw(server, "/hooks/reolink/keller?key=", body).statusCode());
			assertEquals(403, postRaw(server, "/hooks/reolink/keller?KEY=" + KEY, body).statusCode());
			assertNull(activity.lastRequest());
			assertEquals(200, post(server, "/hooks/reolink/keller", body).statusCode());
		}
		assertEquals(1, detections.size());
		assertEquals(1, logLines().size());
		assertEquals("key=***", logLines().get(0).get("query").asString());
	}

	@Test
	void keyFromQueryEvenWithFormContentType() throws Exception {
		try (WebhookServer server = start()) {
			HttpRequest request = HttpRequest
				.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/hooks/reolink/keller"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString("key=" + KEY))
				.build();
			assertEquals(403, http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
		}
	}

	@Test
	void maskKeyReplacesOnlyTheKey() {
		assertEquals("a=1&key=***&b=2", ReolinkWebhookServlet.maskKey("a=1&key=geheim&b=2"));
		assertEquals("key=***", ReolinkWebhookServlet.maskKey("key"));
		assertEquals("keys=1", ReolinkWebhookServlet.maskKey("keys=1"));
		assertNull(ReolinkWebhookServlet.maskKey(null));
	}

	@Test
	void patternEscapesPercent() {
		assertEquals(Path.of("/a%%b").toAbsolutePath() + "/raw.%g.log",
				RawWebhookLog.pattern(Path.of("/a%b/raw.log")));
	}

}
