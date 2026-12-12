package de.clausfriedrich.virtualhousekeeper.ccu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import tools.jackson.databind.json.JsonMapper;

/**
 * Manual test of the access to a real CCU over the JSON-RPC interface of the WebUI
 * ({@code /api/homematic.cgi}). It only runs when {@code CCU_URL} is set, so it is skipped in CI.
 *
 * <p>Environment variables:
 * <ul>
 * <li>{@code CCU_URL}: address of the CCU, e.g. {@code http://ccu.local} or {@code https://ccu.local}</li>
 * <li>{@code CCU_USER}, {@code CCU_PASSWORD}: a CCU user (required when authentication is on)</li>
 * <li>{@code CCU_TEST_SYSVAR}: optional, name of a system variable to read</li>
 * <li>{@code CCU_TEST_WRITE}: optional, {@code true} to flip that variable (type logic only) and set it back</li>
 * </ul>
 *
 * <p>Run: {@code mvn test -Dtest=CcuJsonRpcAccessTest}. The password is never printed.
 */
@EnabledIfEnvironmentVariable(named = "CCU_URL", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class CcuJsonRpcAccessTest {

	/** Methods the housekeeper needs, as defined in the WebUI's methods.conf. */
	private static final List<String> REQUIRED_METHODS = List.of("Session.login", "Session.logout",
			"Session.renew", "SysVar.getAll", "SysVar.getValueByName", "SysVar.setBool", "SysVar.setFloat");

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final AtomicInteger IDS = new AtomicInteger();

	private static HttpClient http;
	private static URI endpoint;
	private static String sessionId;

	@BeforeAll
	static void login() throws Exception {
		String base = System.getenv("CCU_URL").replaceAll("/+$", "");
		endpoint = URI.create(base + "/api/homematic.cgi");
		http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
		System.out.println("CCU endpoint: " + endpoint);

		String user = System.getenv("CCU_USER");
		String password = System.getenv("CCU_PASSWORD");
		assumeTrue(user != null && !user.isBlank() && password != null,
				"CCU_USER and CCU_PASSWORD are not set");
		Object result = call("Session.login", Map.of("username", user, "password", password));
		assertInstanceOf(String.class, result, "Session.login returned no session id");
		sessionId = (String) result;
		System.out.println("Logged in as " + user);
	}

	@AfterAll
	static void logout() throws Exception {
		if (sessionId != null) {
			// The CCU allows only a few sessions at a time, so always end ours.
			call("Session.logout", Map.of("_session_id_", sessionId));
			System.out.println("Logged out");
		}
	}

	@Test
	@Order(1)
	void offersTheRequiredMethods() throws Exception {
		Object result = call("system.listMethods", Map.of());
		assertInstanceOf(List.class, result);
		List<String> names = ((List<?>) result).stream()
				.map(m -> m instanceof Map<?, ?> map ? String.valueOf(map.get("name")) : String.valueOf(m))
				.toList();
		System.out.println("The CCU offers " + names.size() + " methods");
		for (String method : REQUIRED_METHODS) {
			assertTrue(names.contains(method), "Method missing on this CCU: " + method);
		}
	}

	@Test
	@Order(2)
	void listsSystemVariables() throws Exception {
		List<Map<String, Object>> sysvars = allSystemVariables();
		System.out.println(sysvars.size() + " system variables:");
		for (Map<String, Object> sv : sysvars) {
			System.out.printf("  %-40s %-7s %s%n", sv.get("name"), sv.get("type"), sv.get("value"));
		}
	}

	@Test
	@Order(3)
	void readsTheTestVariable() throws Exception {
		String name = testVariable();
		Object value = call("SysVar.getValueByName", Map.of("_session_id_", sessionId, "name", name));
		System.out.println(name + " = " + value);
		assertNotNull(value);
		assertFalse(String.valueOf(value).isEmpty(), "System variable not found: " + name);
	}

	@Test
	@Order(4)
	void flipsTheTestVariableAndSetsItBack() throws Exception {
		assumeTrue("true".equalsIgnoreCase(System.getenv("CCU_TEST_WRITE")), "CCU_TEST_WRITE is not true");
		String name = testVariable();
		Map<String, Object> sv = allSystemVariables().stream()
				.filter(v -> name.equals(v.get("name")))
				.findFirst()
				.orElseThrow(() -> new AssertionError("System variable not found: " + name));
		assertEquals("LOGIC", sv.get("type"), "Only variables of type logic are written by this test");

		boolean before = isTrue(readValue(name));
		try {
			call("SysVar.setBool", Map.of("_session_id_", sessionId, "name", name, "value", before ? 0 : 1));
			Object after = readValue(name);
			System.out.println(name + ": " + before + " -> " + after);
			assertEquals(!before, isTrue(after), "The CCU did not take the new value");
		}
		finally {
			call("SysVar.setBool", Map.of("_session_id_", sessionId, "name", name, "value", before ? 1 : 0));
			System.out.println(name + " set back to " + readValue(name));
		}
	}

	private static String testVariable() {
		String name = System.getenv("CCU_TEST_SYSVAR");
		assumeTrue(name != null && !name.isBlank(), "CCU_TEST_SYSVAR is not set");
		return name;
	}

	private static Object readValue(String name) throws Exception {
		return call("SysVar.getValueByName", Map.of("_session_id_", sessionId, "name", name));
	}

	private static boolean isTrue(Object value) {
		String text = String.valueOf(value).trim();
		return "true".equalsIgnoreCase(text) || "1".equals(text);
	}

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> allSystemVariables() throws Exception {
		Object result = call("SysVar.getAll", Map.of("_session_id_", sessionId));
		assertInstanceOf(List.class, result);
		return (List<Map<String, Object>>) result;
	}

	/** Calls a JSON-RPC method and returns its result; an error from the CCU fails the test. */
	private static Object call(String method, Map<String, Object> params) throws IOException, InterruptedException {
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("version", "1.1");
		request.put("method", method);
		request.put("params", params);
		request.put("id", IDS.incrementAndGet());
		HttpResponse<String> response = http.send(
				HttpRequest.newBuilder(endpoint)
						.timeout(Duration.ofSeconds(30))
						.header("Content-Type", "application/json")
						.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(request), StandardCharsets.UTF_8))
						.build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (response.statusCode() / 100 == 3) {
			// Redirects are not followed: a POST must not silently turn into a GET or leave for another host.
			throw new AssertionError(method + ": HTTP " + response.statusCode() + ", redirect to "
					+ response.headers().firstValue("Location").orElse("(no Location header)")
					+ ". Set CCU_URL to that address.");
		}
		assertEquals(200, response.statusCode(), method + ": HTTP " + response.statusCode());
		Map<?, ?> body = JSON.readValue(response.body(), Map.class);
		Object error = body.get("error");
		if (error != null) {
			throw new AssertionError(method + " failed: " + error);
		}
		return body.get("result");
	}

}
