package de.clausfriedrich.virtualhousekeeper.weather;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Daily weather of the location from Open-Meteo ({@code api.open-meteo.com}, free, no key):
 * precipitation sum, highest and lowest temperature and weather code of yesterday, today and
 * tomorrow, in the housekeeper's time zone.
 */
public final class OpenMeteoClient {

	static final String URL = "https://api.open-meteo.com/v1/forecast";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final Location location;

	private final ZoneId zone;

	private final Function<URI, String> http;

	public OpenMeteoClient(Location location, ZoneId zone) {
		this(location, zone, javaHttp());
	}

	OpenMeteoClient(Location location, ZoneId zone, Function<URI, String> http) {
		this.location = location;
		this.zone = zone;
		this.http = http;
	}

	URI uri() {
		return URI.create(URL + String.format(Locale.ROOT,
				"?latitude=%.4f&longitude=%.4f&daily=precipitation_sum,temperature_2m_max,temperature_2m_min,"
						+ "weather_code&past_days=1&forecast_days=2&timezone=%s",
				location.latitude(), location.longitude(), zone.getId().replace("/", "%2F")));
	}

	/** @throws IllegalStateException if Open-Meteo cannot be reached or answers with an error */
	public Forecast fetch(Instant now) {
		return parse(http.apply(uri()), now);
	}

	static Forecast parse(String json, Instant now) {
		JsonNode root = JSON.readTree(json);
		if (root.path("error").asBoolean(false)) {
			throw new IllegalStateException("Open-Meteo: " + root.path("reason").asString(""));
		}
		JsonNode daily = root.path("daily");
		JsonNode time = daily.path("time");
		if (!time.isArray() || time.isEmpty()) {
			throw new IllegalStateException("Open-Meteo answered without daily values.");
		}
		Map<LocalDate, Forecast.Day> days = new LinkedHashMap<>();
		for (int i = 0; i < time.size(); i++) {
			JsonNode code = daily.path("weather_code").path(i);
			days.put(LocalDate.parse(time.get(i).asString()),
					new Forecast.Day(number(daily.path("precipitation_sum").path(i)),
							number(daily.path("temperature_2m_max").path(i)),
							number(daily.path("temperature_2m_min").path(i)),
							code.isNumber() ? code.asInt() : null));
		}
		return new Forecast(now, days);
	}

	private static BigDecimal number(JsonNode n) {
		return n.isNumber() ? n.decimalValue() : null;
	}

	private static Function<URI, String> javaHttp() {
		HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
		return uri -> {
			try {
				HttpResponse<String> r = client.send(
						HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build(),
						HttpResponse.BodyHandlers.ofString());
				if (r.statusCode() != 200 && !r.body().contains("\"error\"")) {
					throw new IllegalStateException("Open-Meteo answered HTTP " + r.statusCode() + ".");
				}
				return r.body();
			}
			catch (IOException e) {
				throw new IllegalStateException("Open-Meteo not reachable: " + e.getMessage(), e);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException("Interrupted.", e);
			}
		};
	}

}
