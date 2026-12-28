package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** Against a real HTTP server on the local machine. */
class FeedClientTest {

	private static final byte[] BODY = "<rss/>".getBytes();

	private final AtomicReference<String> userAgent = new AtomicReference<>();

	private final CountDownLatch end = new CountDownLatch(1);

	private HttpServer server;

	private String base;

	@BeforeEach
	void start() throws Exception {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		server.createContext("/feed", x -> {
			userAgent.set(x.getRequestHeaders().getFirst("User-Agent"));
			x.getResponseHeaders().set("ETag", "\"7\"");
			boolean same = "\"7\"".equals(x.getRequestHeaders().getFirst("If-None-Match"))
					&& "Mon, 28 Dec 2026 05:00:00 GMT".equals(x.getRequestHeaders().getFirst("If-Modified-Since"));
			x.sendResponseHeaders(same ? 304 : 200, same ? -1 : BODY.length);
			if (!same) {
				x.getResponseBody().write(BODY);
			}
			x.close();
		});
		server.createContext("/gzip", x -> {
			x.getResponseHeaders().set("Content-Encoding", "gzip");
			x.sendResponseHeaders(200, 0);
			try (OutputStream out = new GZIPOutputStream(x.getResponseBody())) {
				out.write(BODY);
			}
		});
		server.createContext("/gone", x -> {
			x.sendResponseHeaders(404, -1);
			x.close();
		});
		server.createContext("/moved", x -> {
			x.getResponseHeaders().set("Location", "/feed");
			x.sendResponseHeaders(301, -1);
			x.close();
		});
		// Sends the headers and then nothing more
		server.createContext("/slow", x -> {
			x.sendResponseHeaders(200, 100);
			x.getResponseBody().write('<');
			x.getResponseBody().flush();
			try {
				end.await();
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		});
		server.start();
		base = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@AfterEach
	void stop() {
		end.countDown();
		server.stop(0);
	}

	@Test
	void fetchesConditionally() {
		try (FeedClient client = new FeedClient("1.2.3", Duration.ofSeconds(10), h -> true)) {
			FeedClient.Response r = client.fetch(base + "/feed", null, null);
			assertArrayEquals(BODY, r.body());
			assertEquals("\"7\"", r.etag());
			assertEquals("virtual-housekeeper/1.2.3 (feed reader)", userAgent.get());
			r = client.fetch(base + "/feed", "\"7\"", "Mon, 28 Dec 2026 05:00:00 GMT");
			assertNull(r.body(), "not changed");
			assertEquals("Mon, 28 Dec 2026 05:00:00 GMT", r.lastModified(), "kept for the next request");
			assertArrayEquals(BODY, client.fetch(base + "/gzip", null, null).body());
			assertArrayEquals(BODY, client.fetch(base + "/moved", null, null).body());
		}
	}

	@Test
	void namesTheReasonOfAFailure() {
		try (FeedClient client = new FeedClient("1.2.3", Duration.ofMillis(500), h -> true)) {
			assertEquals("HTTP 404", assertThrows(IllegalStateException.class,
					() -> client.fetch(base + "/gone", null, null)).getMessage());
			assertTrue(assertThrows(IllegalStateException.class, () -> client.fetch(base + "/slow", null, null))
				.getMessage().startsWith("no complete answer"));
			server.stop(0);
			assertTrue(assertThrows(IllegalStateException.class, () -> client.fetch(base + "/feed", null, null))
				.getMessage().startsWith("not reachable"));
		}
	}

	@Test
	void fetchesAPageWithoutFollowingARedirect() {
		try (FeedClient client = new FeedClient("1.2.3", Duration.ofSeconds(10), h -> true)) {
			assertArrayEquals(BODY, client.fetchPage(URI.create(base + "/feed")).body());
			FeedClient.Page moved = client.fetchPage(URI.create(base + "/moved"));
			assertEquals(301, moved.status());
			assertEquals("/feed", moved.location());
			assertEquals(404, client.fetchPage(URI.create(base + "/gone")).status());
		}
	}

	@Test
	void opensNoPageInTheHomeNetwork() {
		try (FeedClient client = new FeedClient("1.2.3")) {
			assertThrows(IllegalStateException.class, () -> client.fetchPage(URI.create(base + "/feed")));
			assertThrows(IllegalStateException.class, () -> client.fetchPage(URI.create("file:///etc/hostname")));
		}
		assertNull(userAgent.get(), "no request was sent");
		for (String host : List.of("192.168.1.1", "10.0.0.1", "169.254.1.1", "::1", "fd00::1", "fe80::1")) {
			assertFalse(FeedClient.isPublic(host), host);
		}
		assertTrue(FeedClient.isPublic("8.8.8.8"));
	}

}
