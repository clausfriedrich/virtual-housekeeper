package de.clausfriedrich.virtualhousekeeper.omada;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Tests the client against a small fake of the controller's Open API. */
class OmadaClientTest {

	private static final String CLIENTS = "/openapi/v1/omada1/sites/s1/clients";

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

	private HttpServer server;

	private final List<String> calls = new ArrayList<>();

	private int logins;

	private String loginBody;

	private String validToken;

	private String sites = "{\"totalRows\":1,\"data\":[{\"siteId\":\"s1\",\"name\":\"HH68\"}]}";

	private final Map<Integer, String> clientPages = new HashMap<>();

	private String rawAnswer;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", this::handle);
		server.start();
		clientPages.put(1, """
				{"totalRows":3,"data":[
				{"mac":"AA-BB-CC-DD-EE-01","active":true},
				{"mac":"aa:bb:cc:dd:ee:02"},
				{"mac":"AA-BB-CC-DD-EE-03","active":false}]}""");
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private OmadaClient client(String site) {
		Map<String, String> env = new HashMap<>(Map.of("OMADA_URL",
				"http://127.0.0.1:" + server.getAddress().getPort() + "/", "OMADA_ID", "omada1", "OMADA_CLIENT_ID",
				"id1", "OMADA_CLIENT_SECRET", "geheim"));
		if (site != null) {
			env.put("OMADA_SITE", site);
		}
		return new OmadaClient(OmadaConfig.fromEnvironment(env), clock);
	}

	private void handle(HttpExchange x) throws IOException {
		String path = x.getRequestURI().getPath();
		calls.add(x.getRequestMethod() + " " + x.getRequestURI());
		String answer;
		if (path.equals("/openapi/authorize/token")) {
			loginBody = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			validToken = "t" + ++logins;
			answer = ok("{\"accessToken\":\"" + validToken + "\",\"expiresIn\":7200}");
		}
		else if (!("AccessToken=" + validToken).equals(x.getRequestHeaders().getFirst("Authorization"))) {
			answer = "{\"errorCode\":-44112,\"msg\":\"The access token has expired.\"}";
		}
		else if (path.equals("/openapi/v1/omada1/sites")) {
			answer = ok(sites);
		}
		else if (rawAnswer != null) {
			answer = rawAnswer;
		}
		else {
			int page = Integer.parseInt(x.getRequestURI().getQuery().replaceAll(".*page=(\\d+)&.*", "$1"));
			answer = ok(clientPages.get(page));
		}
		byte[] body = answer.getBytes(StandardCharsets.UTF_8);
		x.sendResponseHeaders(200, body.length);
		try (OutputStream out = x.getResponseBody()) {
			out.write(body);
		}
	}

	private static String ok(String result) {
		return "{\"errorCode\":0,\"msg\":\"Success.\",\"result\":" + result + "}";
	}

	@Test
	void readsTheActiveClientsOfTheOnlySite() {
		assertEquals(Set.of("AA-BB-CC-DD-EE-01", "AA-BB-CC-DD-EE-02"), client(null).macs());
		assertEquals(List.of("POST /openapi/authorize/token?grant_type=client_credentials",
				"GET /openapi/v1/omada1/sites?page=1&pageSize=1000", "GET " + CLIENTS + "?page=1&pageSize=1000"), calls);
		assertEquals("{\"omadacId\":\"omada1\",\"client_id\":\"id1\",\"client_secret\":\"geheim\"}", loginBody);
	}

	@Test
	void readsAllPages() {
		clientPages.put(1, "{\"totalRows\":2,\"data\":[{\"mac\":\"AA-BB-CC-DD-EE-01\"}]}");
		clientPages.put(2, "{\"totalRows\":2,\"data\":[{\"mac\":\"AA-BB-CC-DD-EE-02\"}]}");
		assertEquals(2, client(null).macs().size());
	}

	@Test
	void severalSitesNeedAName() {
		sites = "{\"totalRows\":2,\"data\":[{\"siteId\":\"s0\",\"name\":\"Other\"},{\"siteId\":\"s1\",\"name\":\"HH68\"}]}";
		assertEquals(2, client("hh68").macs().size());
		assertTrue(assertThrows(OmadaException.class, () -> client(null).macs()).getMessage().contains("OMADA_SITE"));
		assertThrows(OmadaException.class, () -> client("nope").macs());
	}

	@Test
	void tokenIsRenewedBeforeItEnds() {
		OmadaClient client = client(null);
		client.macs();
		now = now.plus(Duration.ofMinutes(109));
		client.macs();
		assertEquals(1, logins);
		now = now.plus(Duration.ofMinutes(1));
		client.macs();
		assertEquals(2, logins);
	}

	@Test
	void aRejectedTokenIsFetchedAgainOnceAndTheCallRepeated() {
		OmadaClient client = client(null);
		client.macs();
		validToken = "revoked";
		assertEquals(2, client.macs().size());
		assertEquals(2, logins);
	}

	@Test
	void aPermanentErrorIsNotRepeatedForever() {
		OmadaClient client = client(null);
		client.macs();
		rawAnswer = "{\"errorCode\":-1005,\"msg\":\"Operation forbidden.\"}";
		assertTrue(assertThrows(OmadaException.class, client::macs).getMessage().contains("-1005"));
		assertEquals(2, logins);
	}

	@Test
	void anAnswerWithoutAListIsAnErrorNotAnEmptyHouse() {
		OmadaClient client = client(null);
		for (String broken : List.of("{}", "<html>", "{\"errorCode\":0}", "{\"errorCode\":0,\"result\":{}}")) {
			rawAnswer = broken;
			assertThrows(OmadaException.class, client::macs, broken);
		}
	}

	@Test
	void anOutageIsAnErrorWithoutTheAddress() {
		OmadaClient client = client(null);
		server.stop(0);
		String message = assertThrows(OmadaException.class, client::macs).getMessage();
		assertTrue(message.startsWith("not reachable"), message);
		assertFalse(message.contains("127.0.0.1"), message);
	}

	@Test
	void configurationNeedsAllValuesAndHidesTheSecret() {
		assertFalse(OmadaConfig.fromEnvironment(Map.of("OMADA_URL", " ")).enabled());
		assertThrows(IllegalArgumentException.class,
				() -> OmadaConfig.fromEnvironment(Map.of("OMADA_URL", "https://omada.example")));
		assertThrows(IllegalArgumentException.class, () -> OmadaConfig.fromEnvironment(Map.of("OMADA_URL", "omada")));
		String text = OmadaConfig.fromEnvironment(Map.of("OMADA_URL", "https://omada.example", "OMADA_ID", "xid",
				"OMADA_CLIENT_ID", "xclient", "OMADA_CLIENT_SECRET", "xsecret")).toString();
		assertFalse(text.contains("xsecret") || text.contains("xid") || text.contains("xclient"), text);
	}

}
