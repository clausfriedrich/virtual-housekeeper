package de.clausfriedrich.virtualhousekeeper.climate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads all devices of the account with one call: {@code GET /api/v2/users/me/pods}, see
 * <a href="https://support.sensibo.com/api/">the documentation</a>. It has no method that switches.
 * The key goes in the header {@code X-Api-Key}, never in the address; redirects are not followed, so
 * that it never goes to another host. gzip is requested because Sensibo then allows more calls.
 */
public final class SensiboClient {

	static final URI SENSIBO = URI.create("https://home.sensibo.com");

	/** Only what is shown; the location of the home is not asked for. */
	private static final String PATH = "/api/v2/users/me/pods?fields="
			+ "id,room,acState,measurements,connectionStatus,temperatureUnit,mainMeasurementsSensor";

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
		HttpResponse<byte[]> response;
		try {
			response = http.send(HttpRequest.newBuilder(base.resolve(PATH))
				.timeout(TIMEOUT)
				.header("X-Api-Key", config.apiKey())
				.header("Accept-Encoding", "gzip")
				.GET()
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
		JsonNode result = json(response).path("result");
		if (!result.isArray()) {
			throw new SensiboException("answer without a list of devices");
		}
		List<AirConditioner> list = new ArrayList<>();
		for (JsonNode pod : result) {
			list.add(device(pod));
		}
		return List.copyOf(list);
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
				text(state.path("fanLevel")), number(measured.path("temperature")), number(measured.path("humidity")));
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
