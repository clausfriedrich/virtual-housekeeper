package de.clausfriedrich.virtualhousekeeper.ccu;

import java.io.IOException;
import java.math.BigDecimal;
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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * System variables over the JSON-RPC interface of the CCU WebUI ({@code /api/homematic.cgi}).
 * Logs in on first use and again once if a call with the session fails, since the CCU ends idle
 * sessions. Redirects are not followed, so that a POST never turns into a GET or leaves for
 * another host. Not thread-safe: use it from one thread.
 */
public final class JsonRpcCcuClient implements CcuSystemVariables {

	private static final Logger log = LoggerFactory.getLogger(JsonRpcCcuClient.class);

	static final String API_PATH = "/api/homematic.cgi";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Duration TIMEOUT = Duration.ofSeconds(15);

	private final URI endpoint;

	private final String user;

	private final String password;

	private final HttpClient http;

	private final AtomicInteger ids = new AtomicInteger();

	private String sessionId;

	public JsonRpcCcuClient(CcuConfig config) {
		if (!config.enabled()) {
			throw new IllegalArgumentException("The CCU is not configured.");
		}
		this.endpoint = URI.create(config.url() + API_PATH);
		this.user = config.user();
		this.password = config.password();
		this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
	}

	@Override
	@SuppressWarnings("unchecked")
	public Map<String, CcuSystemVariable> readAll() {
		Object result = callWithSession("SysVar.getAll", Map.of());
		if (!(result instanceof List<?> list)) {
			throw new CcuException("SysVar.getAll returned no list.");
		}
		Map<String, CcuSystemVariable> variables = new LinkedHashMap<>();
		for (Object item : list) {
			if (item instanceof Map<?, ?> map) {
				Map<String, Object> sv = (Map<String, Object>) map;
				String name = String.valueOf(sv.get("name"));
				variables.put(name, new CcuSystemVariable(name, String.valueOf(sv.get("type")),
						sv.get("value") == null ? "" : String.valueOf(sv.get("value"))));
			}
		}
		return variables;
	}

	@Override
	public String read(String name) {
		Object result = callWithSession("SysVar.getValueByName", Map.of("name", name));
		return result == null ? "" : String.valueOf(result);
	}

	@Override
	public void writeBoolean(String name, boolean value) {
		callWithSession("SysVar.setBool", Map.of("name", name, "value", value ? 1 : 0));
	}

	@Override
	public void writeNumber(String name, BigDecimal value) {
		callWithSession("SysVar.setFloat", Map.of("name", name, "value", value));
	}

	@Override
	public void close() {
		if (sessionId == null) {
			return;
		}
		try {
			call("Session.logout", Map.of("_session_id_", sessionId));
		}
		catch (CcuException e) {
			log.debug("Logout from the CCU failed: {}", e.getMessage());
		}
		sessionId = null;
	}

	private Object callWithSession(String method, Map<String, Object> params) {
		if (user == null) {
			return call(method, params);
		}
		boolean fresh = sessionId == null;
		if (fresh) {
			login();
		}
		try {
			return call(method, withSession(params));
		}
		catch (JsonRpcError e) {
			if (fresh) {
				throw e;
			}
			// The session may have expired: log in again once.
			log.debug("{} failed with the old session, logging in again: {}", method, e.getMessage());
			sessionId = null;
			login();
			return call(method, withSession(params));
		}
	}

	private Map<String, Object> withSession(Map<String, Object> params) {
		Map<String, Object> all = new LinkedHashMap<>(params);
		all.put("_session_id_", sessionId);
		return all;
	}

	private void login() {
		Object result = call("Session.login", Map.of("username", user, "password", password));
		if (!(result instanceof String id) || id.isEmpty()) {
			throw new CcuException("Session.login returned no session id.");
		}
		sessionId = id;
		log.info("Logged in to the CCU as '{}'", user);
	}

	private Object call(String method, Map<String, Object> params) {
		Map<String, Object> request = new LinkedHashMap<>();
		request.put("version", "1.1");
		request.put("method", method);
		request.put("params", params);
		request.put("id", ids.incrementAndGet());
		HttpResponse<String> response;
		try {
			response = http.send(HttpRequest.newBuilder(endpoint)
					.timeout(TIMEOUT)
					.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(request), StandardCharsets.UTF_8))
					.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		catch (IOException e) {
			throw new CcuException(method + ": CCU not reachable: " + e, e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new CcuException(method + ": interrupted", e);
		}
		int status = response.statusCode();
		if (status / 100 == 3) {
			throw new CcuException(method + ": HTTP " + status + ", redirect to "
					+ response.headers().firstValue("Location").orElse("(no Location header)") + "; set "
					+ CcuConfig.ENV_URL + " to that address.");
		}
		if (status != 200) {
			throw new CcuException(method + ": HTTP " + status);
		}
		Map<?, ?> body;
		try {
			body = JSON.readValue(response.body(), Map.class);
		}
		catch (JacksonException e) {
			throw new CcuException(method + ": answer is not JSON: " + e.getOriginalMessage(), e);
		}
		Object error = body.get("error");
		if (error != null) {
			throw new JsonRpcError(method + " failed: " + error);
		}
		return body.get("result");
	}

	/** The CCU answered, but with an error. */
	static final class JsonRpcError extends CcuException {

		private static final long serialVersionUID = 1L;

		JsonRpcError(String message) {
			super(message);
		}

	}

}
