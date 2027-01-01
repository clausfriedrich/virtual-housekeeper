package de.clausfriedrich.virtualhousekeeper.phone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

class PushoverTest {

	private static final Instant TIME = Instant.ofEpochSecond(1_800_000_000);

	private record Answer(int status, String body) {
	}

	private final BlockingQueue<String> requests = new LinkedBlockingQueue<>();

	/** Answers in this order, then success. */
	private final BlockingQueue<Answer> answers = new LinkedBlockingQueue<>();

	private HttpServer server;

	private Pushover pushover;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			Answer next = answers.poll();
			Answer answer = next == null ? new Answer(200, "{\"status\":1}") : next;
			byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(answer.status(), body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		pushover = new Pushover(new PushoverConfig("tok", "usr"),
				URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"), Duration.ofMillis(20));
	}

	@AfterEach
	void stop() {
		pushover.close();
		server.stop(0);
	}

	@Test
	void sendsTheTextWithItsTime() throws Exception {
		pushover.send(TIME, "Kreis 1 läuft & läuft");
		assertEquals("token=tok&user=usr&message=Kreis+1+l%C3%A4uft+%26+l%C3%A4uft&timestamp=1800000000",
				requests.poll(5, TimeUnit.SECONDS));
	}

	@Test
	void triesAgainAfterAFaultOfPushoverButNotForever() throws Exception {
		for (int i = 0; i < Pushover.ATTEMPTS; i++) {
			answers.add(new Answer(500, ""));
		}
		pushover.send(TIME, "a");
		for (int i = 0; i < Pushover.ATTEMPTS; i++) {
			assertTrue(requests.poll(5, TimeUnit.SECONDS).contains("message=a"));
		}
		assertNull(requests.poll(300, TimeUnit.MILLISECONDS));
	}

	@Test
	void doesNotRepeatARejectedMessage() throws Exception {
		answers.add(new Answer(400, "{\"status\":0,\"errors\":[\"application token is invalid\"]}"));
		pushover.send(TIME, "a");
		assertTrue(requests.poll(5, TimeUnit.SECONDS).contains("message=a"));
		assertNull(requests.poll(300, TimeUnit.MILLISECONDS));
	}

	@Test
	void theTestMessageNamesTheReasonWithoutTheSecrets() {
		answers.add(new Answer(400, "{\"status\":0,\"errors\":[\"application token is invalid\"]}"));
		String message = assertThrows(IOException.class, () -> pushover.sendNow(TIME, "a")).getMessage();
		assertEquals("Pushover rejected it (HTTP 400): application token is invalid", message);
		server.stop(0);
		assertTrue(assertThrows(IOException.class, () -> pushover.sendNow(TIME, "a")).getMessage()
			.startsWith("Pushover cannot be reached"));
	}

	@Test
	void cutsATextThatIsTooLong() throws Exception {
		pushover.sendNow(TIME, "x".repeat(Pushover.MAX_LENGTH + 10));
		assertTrue(requests.take().contains("message=" + "x".repeat(Pushover.MAX_LENGTH) + "&"));
	}

	@Test
	void sendsAPictureAndWithoutItIfItIsNotAccepted() throws Exception {
		byte[] jpeg = { -1, -40, 1, 2 };
		answers.add(new Answer(400, "{\"status\":0,\"errors\":[\"attachment is invalid\"]}"));
		pushover.send(TIME, "Kamera läuft", jpeg);
		String first = requests.poll(5, TimeUnit.SECONDS);
		assertTrue(first.startsWith("--housekeeper-"), first);
		assertTrue(first.contains("name=\"token\"\r\n\r\ntok\r\n") && first.contains("name=\"user\"\r\n\r\nusr\r\n")
				&& first.contains("name=\"message\"\r\n\r\nKamera läuft\r\n")
				&& first.contains("name=\"timestamp\"\r\n\r\n1800000000\r\n"), first);
		assertTrue(first.contains("name=\"attachment\"; filename=\"camera.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n"), first);
		assertEquals("token=tok&user=usr&message=Kamera+l%C3%A4uft&timestamp=1800000000", requests.poll(5, TimeUnit.SECONDS));
		pushover.send(TIME, "a", new byte[Pushover.MAX_PICTURE + 1]);
		assertTrue(requests.poll(5, TimeUnit.SECONDS).startsWith("token=tok"), "too large: only the text");
	}

	@Test
	void sendingAfterTheEndDoesNotThrow() {
		pushover.close();
		pushover.send(TIME, "a");
	}

	@Test
	void needsBothValuesAndHidesThem() {
		assertFalse(PushoverConfig.fromEnvironment(Map.of("PUSHOVER_TOKEN", "", "PUSHOVER_USER", " ")).enabled());
		assertThrows(IllegalArgumentException.class,
				() -> PushoverConfig.fromEnvironment(Map.of("PUSHOVER_TOKEN", "tok")));
		PushoverConfig config = PushoverConfig.fromEnvironment(Map.of("PUSHOVER_TOKEN", "tok", "PUSHOVER_USER", "usr"));
		assertTrue(config.enabled());
		assertFalse(config.toString().contains("tok") || config.toString().contains("usr"));
	}

}
