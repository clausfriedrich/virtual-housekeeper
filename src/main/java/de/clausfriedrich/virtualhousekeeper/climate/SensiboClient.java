package de.clausfriedrich.virtualhousekeeper.climate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads all devices of the account with one call: {@code GET /api/v2/users/me/pods}, see
 * <a href="https://support.sensibo.com/api/">the documentation</a>, and switches a device with
 * {@code POST /api/v2/pods/{id}/acStates}.
 * The key goes in the header {@code X-Api-Key}, never in the address; redirects are not followed, so
 * that it never goes to another host. gzip is requested because Sensibo then allows more calls.
 */
public final class SensiboClient implements DeviceControl {

	static final URI SENSIBO = URI.create("https://home.sensibo.com");

	/** Only what is shown; the location of the home is not asked for. */
	private static final String FIELDS = "?fields="
			+ "id,room,acState,measurements,connectionStatus,temperatureUnit,mainMeasurementsSensor,remoteCapabilities";

	private static final String PATH = "/api/v2/users/me/pods" + FIELDS;

	/** Parts of the state that are set on purpose or belong to every mode. */
	private static final Set<String> BASIC = Set.of("on", "mode", "targetTemperature", "temperatureUnit", "fanLevel");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Duration TIMEOUT = Duration.ofSeconds(20);

	private final SensiboConfig config;

	private final URI base;

	private final HttpClient http = HttpClient.newBuilder()
		.connectTimeout(TIMEOUT)
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();

	public SensiboClient(SensiboConfig config) {
		this(config, SENSIBO);
	}

	SensiboClient(SensiboConfig config, URI base) {
		if (!config.enabled()) {
			throw new IllegalArgumentException("Sensibo is not configured.");
		}
		this.config = config;
		this.base = base;
	}

	/** @throws SensiboException if there is no usable answer */
	public List<AirConditioner> read() {
		JsonNode result = json(send(HttpRequest.newBuilder(base.resolve(PATH)).GET())).path("result");
		if (!result.isArray()) {
			throw new SensiboException("answer without a list of devices");
		}
		List<AirConditioner> list = new ArrayList<>();
		for (JsonNode pod : result) {
			list.add(device(pod));
		}
		return List.copyOf(list);
	}

	@Override
	public AirConditioner read(String id) {
		JsonNode result = json(send(HttpRequest.newBuilder(base.resolve(path(id) + FIELDS)).GET())).path("result");
		if (!result.isObject()) {
			throw new SensiboException("answer without the device");
		}
		return device(result);
	}

	/**
	 * Sends the whole state, because Sensibo documents mode, fan level and temperature as required.
	 * What is not given stays as it is; settings such as the swing are left out if the new mode does
	 * not offer their current value.
	 */
	@Override
	public void send(AirConditioner current, boolean on, String mode, BigDecimal temperature, String fanLevel) {
		Map<String, Object> state = new LinkedHashMap<>();
		String newMode = mode == null ? current.mode() : mode;
		SensiboDevice.Mode offered = newMode == null ? null : current.device().modes().get(newMode);
		current.device().state().forEach((key, value) -> {
			boolean fits = BASIC.contains(key) || newMode != null && newMode.equals(current.mode())
					|| offered != null && offered.others().getOrDefault(key, List.of()).contains(value);
			if (fits) {
				state.put(key, value);
			}
		});
		state.put("on", on);
		if (newMode != null) {
			state.put("mode", newMode);
		}
		if (temperature != null) {
			state.put("targetTemperature", temperature);
			if (current.targetUnit() != null) {
				state.put("temperatureUnit", current.targetUnit());
			}
		}
		if (fanLevel != null) {
			state.put("fanLevel", fanLevel);
		}
		JsonNode result = json(send(HttpRequest.newBuilder(base.resolve(path(current.id()) + "/acStates"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("acState", state))))))
			.path("result");
		// Not documented, but if the answer names a failure or another state, the command did not work.
		JsonNode reported = result.path("acState").path("on");
		if ("failed".equalsIgnoreCase(result.path("status").asString(""))
				|| reported.isBoolean() && reported.asBoolean() != on) {
			throw new SensiboException("the device did not carry out the command");
		}
	}

	private static String path(String id) {
		return "/api/v2/pods/" + URLEncoder.encode(id, StandardCharsets.UTF_8);
	}

	/** @throws SensiboException if the answer is not HTTP 200 */
	private HttpResponse<byte[]> send(HttpRequest.Builder request) {
		HttpResponse<byte[]> response;
		try {
			response = http.send(request.timeout(TIMEOUT)
				.header("X-Api-Key", config.apiKey())
				.header("Accept-Encoding", "gzip")
				.build(), HttpResponse.BodyHandlers.ofByteArray());
		}
		catch (IOException e) {
			throw new SensiboException("not reachable (" + e.getClass().getSimpleName() + ")", null, e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new SensiboException("interrupted", null, e);
		}
		int status = response.statusCode();
		if (status == 401 || status == 403) {
			throw new SensiboException("access denied (HTTP " + status + "), check " + SensiboConfig.ENV_API_KEY);
		}
		if (status == 429) {
			throw new SensiboException("too many requests (HTTP 429)", retryAfter(response), null);
		}
		if (status != 200) {
			throw new SensiboException("HTTP " + status, retryAfter(response), null);
		}
		return response;
	}

	private static AirConditioner device(JsonNode pod) {
		String id = pod.path("id").asString("");
		String name = text(pod.path("room").path("name"));
		JsonNode state = pod.path("acState");
		// A room sensor chosen as main sensor in the app replaces the sensor of the device.
		JsonNode main = pod.path("mainMeasurementsSensor");
		JsonNode measured = main.isObject() ? main.path("measurements") : pod.path("measurements");
		String unit = text(pod.path("temperatureUnit"));
		return new AirConditioner(id, name == null ? id : name.strip(),
				pod.path("connectionStatus").path("isAlive").asBoolean(true),
				state.path("on").isBoolean() ? state.path("on").asBoolean() : null, text(state.path("mode")),
				number(state.path("targetTemperature")), unit != null ? unit : text(state.path("temperatureUnit")),
				text(state.path("fanLevel")), number(measured.path("temperature")), number(measured.path("humidity")),
				new SensiboDevice(state(state), modes(pod.path("remoteCapabilities").path("modes"),
						unit != null ? unit : text(state.path("temperatureUnit")))));
	}

	/** The simple values of the state; the time stamp is an object and not part of it. */
	private static Map<String, Object> state(JsonNode state) {
		Map<String, Object> map = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> e : state.properties()) {
			JsonNode v = e.getValue();
			if (v.isString()) {
				map.put(e.getKey(), v.asString());
			}
			else if (v.isBoolean()) {
				map.put(e.getKey(), v.asBoolean());
			}
			else if (v.isNumber()) {
				map.put(e.getKey(), v.decimalValue());
			}
		}
		return map;
	}

	private static Map<String, SensiboDevice.Mode> modes(JsonNode modes, String unit) {
		Map<String, SensiboDevice.Mode> map = new LinkedHashMap<>();
		for (Map.Entry<String, JsonNode> e : modes.properties()) {
			List<Integer> temperatures = new ArrayList<>();
			for (JsonNode t : e.getValue().path("temperatures").path(unit == null ? "C" : unit).path("values")) {
				if (t.isNumber()) {
					temperatures.add(t.asInt());
				}
			}
			Map<String, List<String>> others = new LinkedHashMap<>();
			for (Map.Entry<String, JsonNode> setting : e.getValue().properties()) {
				if (setting.getValue().isArray()) {
					others.put(setting.getKey(), texts(setting.getValue()));
				}
			}
			List<String> fanLevels = others.remove("fanLevels");
			map.put(e.getKey(), new SensiboDevice.Mode(List.copyOf(temperatures),
					fanLevels == null ? List.of() : fanLevels, others));
		}
		return map;
	}

	private static List<String> texts(JsonNode array) {
		List<String> list = new ArrayList<>();
		for (JsonNode n : array) {
			if (n.isString()) {
				list.add(n.asString());
			}
		}
		return List.copyOf(list);
	}

	private static String text(JsonNode node) {
		return node.isString() && !node.asString().isBlank() ? node.asString() : null;
	}

	private static BigDecimal number(JsonNode node) {
		return node.isNumber() ? node.decimalValue() : null;
	}

	private static JsonNode json(HttpResponse<byte[]> response) {
		try {
			byte[] body = response.body();
			if (response.headers().firstValue("Content-Encoding").filter("gzip"::equalsIgnoreCase).isPresent()) {
				try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body))) {
					body = in.readAllBytes();
				}
			}
			return JSON.readTree(body);
		}
		catch (IOException | JacksonException e) {
			throw new SensiboException("answer is not JSON");
		}
	}

	/** The header in seconds; a date or nonsense counts as not given. */
	private static Duration retryAfter(HttpResponse<?> response) {
		return response.headers()
			.firstValue("Retry-After")
			.filter(v -> v.matches("\\d{1,6}"))
			.map(v -> Duration.ofSeconds(Long.parseLong(v)))
			.orElse(null);
	}

}
