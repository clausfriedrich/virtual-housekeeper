package de.clausfriedrich.virtualhousekeeper.ccu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

/** Tests the JSON-RPC client against a small fake of {@code /api/homematic.cgi}. */
class JsonRpcCcuClientTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private HttpServer server;
	private final List<String> calls = new ArrayList<>();
	private String validSession = "s1";
	private int logins;
	private boolean redirect;

	@BeforeEach
	void start() throws IOException {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext(JsonRpcCcuClient.API_PATH, this::handle);
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
	}

	private JsonRpcCcuClient client() {
		return new JsonRpcCcuClient(CcuConfig.fromEnvironment(Map.of(
				"CCU_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
				"CCU_USER", "housekeeper", "CCU_PASSWORD", "secret")));
	}

	@SuppressWarnings("unchecked")
	private void handle(HttpExchange exchange) throws IOException {
		if (redirect) {
			exchange.getResponseHeaders().set("Location", "https://ccu.example/api/homematic.cgi");
			exchange.sendResponseHeaders(301, -1);
			exchange.close();
			return;
		}
		Map<String, Object> request = JSON.readValue(exchange.getRequestBody(), Map.class);
		String method = (String) request.get("method");
		Map<String, Object> params = (Map<String, Object>) request.get("params");
		calls.add(method + (params.containsKey("name") ? "(" + params.get("name") + "," + params.get("value") + ")" : ""));
		Object result = null;
		Object error = null;
		if (method.equals("Session.login")) {
			if ("secret".equals(params.get("password"))) {
				logins++;
				validSession = "s" + logins;
				result = validSession;
			}
			else {
				error = Map.of("code", 501, "message", "invalid credentials or too many sessions");
			}
		}
		else if (!validSession.equals(params.get("_session_id_"))) {
			error = Map.of("code", 401, "message", "access denied");
		}
		else {
			result = switch (method) {
				case "SysVar.getAll" -> List.of(Map.of("id", "1", "name", "EG Wohnen", "type", "LOGIC", "value", "true"),
						Map.of("id", "2", "name", "DutyCycle", "type", "NUMBER", "value", "16.000000"));
				case "SysVar.getValueByName" -> "true";
				case "SysVar.setBool", "SysVar.setFloat" -> params.get("value");
				case "Session.logout" -> true;
				default -> null;
			};
		}
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("version", "1.1");
		response.put("result", result);
		response.put("error", error);
		response.put("id", request.get("id"));
		byte[] body = JSON.writeValueAsString(response).getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, body.length);
		try (OutputStream out = exchange.getResponseBody()) {
			out.write(body);
		}
	}

	@Test
	void readsAndWritesSystemVariables() {
		try (JsonRpcCcuClient client = client()) {
			Map<String, CcuSystemVariable> all = client.readAll();
			assertEquals(new CcuSystemVariable("EG Wohnen", "LOGIC", "true"), all.get("EG Wohnen"));
			assertEquals("16.000000", all.get("DutyCycle").value());
			assertEquals("true", client.read("EG Wohnen"));
			client.writeBoolean("EG Wohnen", false);
			client.writeNumber("DutyCycle", new BigDecimal("2.5"));
		}
		assertEquals(List.of("Session.login", "SysVar.getAll", "SysVar.getValueByName(EG Wohnen,null)",
				"SysVar.setBool(EG Wohnen,0)", "SysVar.setFloat(DutyCycle,2.5)", "Session.logout"), calls);
	}

	@Test
	void logsInAgainWhenTheSessionExpired() {
		try (JsonRpcCcuClient client = client()) {
			client.read("EG Wohnen");
			validSession = "expired";
			assertEquals("true", client.read("EG Wohnen"));
		}
		assertEquals(2, logins);
	}

	@Test
	void reportsRedirects() {
		redirect = true;
		try (JsonRpcCcuClient client = client()) {
			CcuException e = assertThrows(CcuException.class, client::readAll);
			assertTrue(e.getMessage().contains("https://ccu.example/api/homematic.cgi"), e.getMessage());
		}
	}

	@Test
	void reportsWrongCredentials() {
		try (JsonRpcCcuClient client = new JsonRpcCcuClient(CcuConfig.fromEnvironment(Map.of(
				"CCU_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
				"CCU_USER", "housekeeper", "CCU_PASSWORD", "wrong")))) {
			CcuException e = assertThrows(CcuException.class, client::readAll);
			assertTrue(e.getMessage().contains("invalid credentials"), e.getMessage());
		}
	}

	@Test
	void reportsAnUnreachableCcu() {
		int port = server.getAddress().getPort();
		server.stop(0);
		try (JsonRpcCcuClient client = new JsonRpcCcuClient(CcuConfig.fromEnvironment(Map.of(
				"CCU_URL", "http://127.0.0.1:" + port)))) {
			assertThrows(CcuException.class, client::readAll);
		}
	}

}
