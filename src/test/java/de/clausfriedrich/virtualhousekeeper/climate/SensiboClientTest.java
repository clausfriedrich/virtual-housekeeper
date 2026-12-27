package de.clausfriedrich.virtualhousekeeper.climate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** Tests the client against a small fake of the Sensibo API. */
class SensiboClientTest {

	private static final String DEVICES = """
			{"status":"success","result":[
			{"id":"a1","room":{"name":"Wohnzimmer"},"temperatureUnit":"C","connectionStatus":{"isAlive":true},
			 "acState":{"on":true,"mode":"cool","targetTemperature":22,"fanLevel":"auto"},
			 "measurements":{"temperature":24.5,"humidity":48.2},"mainMeasurementsSensor":null},
			{"id":"b2","room":{"name":"Büro"},"connectionStatus":{"isAlive":false},
			 "acState":{"on":false,"temperatureUnit":"F"},"measurements":{"temperature":19},
			 "mainMeasurementsSensor":{"measurements":{"temperature":20.1,"humidity":55}}},
			{"id":"c3"}]}""";

	private HttpServer server;

	private int status = 200;

	private String answer = DEVICES;

	private boolean gzip;

	private String retryAfter;

	private String method;

	private URI uri;

	private String key;

	private String sent;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			method = exchange.getRequestMethod();
			uri = exchange.getRequestURI();
			sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			key = exchange.getRequestHeaders().getFirst("X-Api-Key");
			byte[] body = answer.getBytes(StandardCharsets.UTF_8);
			if (gzip) {
				ByteArrayOutputStream packed = new ByteArrayOutputStream();
				try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
					out.write(body);
				}
				body = packed.toByteArray();
				exchange.getResponseHeaders().set("Content-Encoding", "gzip");
			}
			if (retryAfter != null) {
				exchange.getResponseHeaders().set("Retry-After", retryAfter);
			}
			exchange.sendResponseHeaders(status, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private SensiboClient client() {
		return new SensiboClient(new SensiboConfig("secret-key"),
				URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
	}

	private List<AirConditioner> read() {
		return client().read();
	}

	private static final String DEVICE = """
			{"status":"success","result":{"id":"a1","room":{"name":"Wohnzimmer"},"temperatureUnit":"C",
			 "connectionStatus":{"isAlive":true},
			 "acState":{"timestamp":{"secondsAgo":3},"on":true,"mode":"cool","targetTemperature":22,
			  "temperatureUnit":"C","fanLevel":"auto","swing":"rangeFull","light":"on"},
			 "remoteCapabilities":{"modes":{
			  "cool":{"temperatures":{"C":{"isNative":true,"values":[18,19,20]},"F":{"values":[64]}},
			   "fanLevels":["low","auto"],"swing":["stopped","rangeFull"],"light":["on","off"]},
			  "fan":{"temperatures":{},"fanLevels":["low"],"swing":["stopped"],"light":["on","off"]}}}}}""";

	@Test
	void readsWhatADeviceOffers() {
		answer = DEVICE;
		AirConditioner d = client().read("a1");
		assertEquals("/api/v2/pods/a1", uri.getPath());
		SensiboDevice.Mode cool = d.device().modes().get("cool");
		assertEquals(List.of(18, 19, 20), cool.temperatures());
		assertEquals(List.of("low", "auto"), cool.fanLevels());
		assertTrue(d.device().modes().get("fan").temperatures().isEmpty());
	}

	@Test
	void sendsTheWholeState() {
		answer = DEVICE;
		AirConditioner d = client().read("a1");
		answer = "{\"status\":\"success\",\"result\":{\"status\":\"Success\",\"acState\":{\"on\":true}}}";
		client().send(d, true, "fan", null, "low");
		assertEquals("POST", method);
		assertEquals("/api/v2/pods/a1/acStates", uri.getPath());
		assertEquals("secret-key", key);
		assertEquals("{\"acState\":{\"on\":true,\"mode\":\"fan\",\"targetTemperature\":22,\"temperatureUnit\":\"C\","
				+ "\"fanLevel\":\"low\",\"light\":\"on\"}}", sent, "a swing the mode does not offer is left out");
		client().send(d, true, "cool", new BigDecimal("19"), "auto");
		assertTrue(sent.contains("\"targetTemperature\":19,") && sent.contains("\"swing\":\"rangeFull\""), sent);
		assertThrows(SensiboException.class, () -> client().send(d, false, null, null, null),
				"the answer says it is still on");
	}

	@Test
	void readsTheDevices() {
		List<AirConditioner> list = read();
		assertEquals("GET", method);
		assertEquals("/api/v2/users/me/pods", uri.getPath());
		assertFalse(uri.toString().contains("secret-key"), "the key is not in the address");
		assertEquals("secret-key", key);
		assertEquals(new AirConditioner("a1", "Wohnzimmer", true, true, "cool", new BigDecimal("22"), "C", "auto",
				new BigDecimal("24.5"), new BigDecimal("48.2"), list.get(0).device()), list.get(0));
		assertEquals(new AirConditioner("b2", "Büro", false, false, null, null, "F", null, new BigDecimal("20.1"),
				new BigDecimal("55"), list.get(1).device()), list.get(1), "the main sensor counts");
		assertEquals("c3", list.get(2).name(), "without a room the id");
		assertNull(list.get(2).on());
	}

	@Test
	void readsGzip() {
		gzip = true;
		assertEquals(3, read().size());
	}

	@Test
	void errors() {
		answer = "{\"status\":\"success\"}";
		assertThrows(SensiboException.class, this::read, "no list is not 'no devices'");
		answer = "<html>";
		assertThrows(SensiboException.class, this::read);
		status = 403;
		assertTrue(assertThrows(SensiboException.class, this::read).getMessage().contains("SENSIBO_API_KEY"));
		status = 429;
		retryAfter = "900";
		assertEquals(Duration.ofMinutes(15), assertThrows(SensiboException.class, this::read).retryAfter());
		retryAfter = "Sun, 27 Dec 2026 12:00:00 GMT";
		assertNull(assertThrows(SensiboException.class, this::read).retryAfter());
		status = 302;
		assertThrows(SensiboException.class, this::read, "redirects are not followed");
	}

	@Test
	void configuration() {
		assertFalse(SensiboConfig.fromEnvironment(Map.of()).enabled());
		assertFalse(SensiboConfig.fromEnvironment(Map.of("SENSIBO_API_KEY", " ")).enabled());
		SensiboConfig config = SensiboConfig.fromEnvironment(Map.of("SENSIBO_API_KEY", " abc123 "));
		assertEquals("abc123", config.apiKey());
		assertFalse(config.toString().contains("abc123"));
		assertThrows(IllegalArgumentException.class,
				() -> SensiboConfig.fromEnvironment(Map.of("SENSIBO_API_KEY", "a b")));
	}

}
