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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Weather of the location from Open-Meteo ({@code api.open-meteo.com}, free, no key): per day the
 * precipitation sum, highest and lowest temperature, weather code and highest wind speed and gusts
 * of yesterday, today and the next two days, in the housekeeper's time zone; per hour the
 * {@link HourlyValue}s, also for the last {@link Forecast#PAST_DAYS} days. Wind is in km/h.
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
						+ "weather_code,wind_speed_10m_max,wind_gusts_10m_max&hourly=%s"
						+ "&wind_speed_unit=kmh&past_days=%d&forecast_days=3&timezone=%s",
				location.latitude(), location.longitude(),
				Arrays.stream(HourlyValue.values()).map(HourlyValue::id).collect(Collectors.joining(",")),
				Forecast.PAST_DAYS, zone.getId().replace("/", "%2F")));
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
		// Only the hourly values are needed for the days before yesterday.
		LocalDate yesterday = LocalDate.ofInstant(now, offset(root)).minusDays(1);
		Map<LocalDate, Forecast.Day> days = new LinkedHashMap<>();
		for (int i = 0; i < time.size(); i++) {
			LocalDate date = LocalDate.parse(time.get(i).asString());
			if (date.isBefore(yesterday)) {
				continue;
			}
			JsonNode code = daily.path("weather_code").path(i);
			days.put(date,
					new Forecast.Day(number(daily.path("precipitation_sum").path(i)),
							number(daily.path("temperature_2m_max").path(i)),
							number(daily.path("temperature_2m_min").path(i)),
							code.isNumber() ? code.asInt() : null, number(daily.path("wind_speed_10m_max").path(i)),
							number(daily.path("wind_gusts_10m_max").path(i))));
		}
		Map<HourlyValue, Map<Instant, BigDecimal>> hourly = new EnumMap<>(HourlyValue.class);
		for (HourlyValue v : HourlyValue.values()) {
			hourly.put(v, hourly(root, v.id(), v.precedingHour() ? 3600 : 0));
		}
		return new Forecast(now, days, hourly);
	}

	/**
	 * One hourly series, moved back by {@code shiftSeconds}; times are local without offset,
	 * {@code utc_offset_seconds} gives it.
	 */
	private static Map<Instant, BigDecimal> hourly(JsonNode root, String name, long shiftSeconds) {
		Map<Instant, BigDecimal> result = new TreeMap<>();
		JsonNode time = root.path("hourly").path("time");
		JsonNode values = root.path("hourly").path(name);
		ZoneOffset offset = offset(root);
		for (int i = 0; i < time.size(); i++) {
			BigDecimal value = number(values.path(i));
			if (value != null) {
				result.put(LocalDateTime.parse(time.get(i).asString()).toInstant(offset).minusSeconds(shiftSeconds),
						value);
			}
		}
		return result;
	}

	private static ZoneOffset offset(JsonNode root) {
		return ZoneOffset.ofTotalSeconds(root.path("utc_offset_seconds").asInt(0));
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
