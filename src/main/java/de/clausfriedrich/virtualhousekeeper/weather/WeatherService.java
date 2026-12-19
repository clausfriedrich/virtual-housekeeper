package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.ConditionValues;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * The rain logic for the irrigation. It keeps one boolean variable "enough rain" up to date, which
 * irrigation triggers take as condition (e.g. {@code regen.ausreichend off}): checked before they
 * switch on and while they run.
 * <ul>
 * <li><b>Forecast</b> (Open-Meteo, fetched every {@link #FETCH}): rain of yesterday plus the rain
 * forecast for today; enough if at least the threshold.</li>
 * <li><b>Weather station</b> (optional): a number variable with the rain measured today; enough if
 * at least the threshold. It can only make the variable true, i.e. stop the irrigation.</li>
 * </ul>
 * The variable is true if either says enough. If Open-Meteo cannot be reached (or its values are
 * older than {@link #MAX_AGE}), only the station counts; without both the variable is false and
 * the irrigation runs as planned. Checked every {@link #TICK}.
 * <p>
 * It also gives the values of the triggers' weather conditions (e.g. {@code weather:temp_max > 28}):
 * the highest and lowest temperature forecast for today, and the wind speed and gusts forecast for
 * the current hour. Without a forecast, or one older than {@link #MAX_AGE}, a value is not known and
 * the condition counts as fulfilled.
 */
public final class WeatherService implements ConditionValues.Weather, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(WeatherService.class);

	static final Duration FETCH = Duration.ofHours(1);

	static final Duration MAX_AGE = Duration.ofHours(6);

	static final Duration TICK = Duration.ofMinutes(1);

	static final String FILE = "weather.json";

	/** The state for the admin pages, the start page and /status. */
	public record Status(boolean configured, WeatherSettings settings, Forecast forecast, Instant lastError,
			String error, BigDecimal forecastRainMm, BigDecimal stationRainMm, Boolean enough) {
	}

	private final OpenMeteoClient client;

	private final VariableRegistry registry;

	private final Path file;

	private final Clock clock;

	private final ZoneId zone;

	private volatile WeatherSettings settings;

	private volatile Forecast forecast;

	private volatile Instant lastFetch;

	private volatile Instant lastError;

	private volatile String error;

	private ScheduledExecutorService executor;

	/** @param client {@code null} without a location; then only the station counts */
	public WeatherService(OpenMeteoClient client, VariableRegistry registry, Path dataDir, Clock clock, ZoneId zone) {
		this.client = client;
		this.registry = registry;
		this.file = dataDir.resolve(FILE);
		this.clock = clock;
		this.zone = zone;
		this.settings = load();
	}

	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "weather");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(() -> {
			try {
				tick();
			}
			catch (RuntimeException e) {
				log.error("Error in the rain logic", e);
			}
		}, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	void tick() {
		Instant now = clock.instant();
		if (client != null && (lastFetch == null || !now.isBefore(lastFetch.plus(FETCH)))) {
			fetch();
		}
		evaluate();
	}

	/** Fetches the forecast at once. */
	public void fetch() {
		if (client == null) {
			return;
		}
		Instant now = clock.instant();
		lastFetch = now;
		try {
			forecast = client.fetch(now);
			if (error != null) {
				log.info("Open-Meteo reachable again.");
			}
			error = null;
		}
		catch (RuntimeException e) {
			String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			if (!message.equals(error)) {
				log.warn("Open-Meteo not readable, only the weather station counts: {}", message);
			}
			error = message;
			lastError = now;
		}
	}

	/** Sets the rain variable; the registry writes only a change. */
	synchronized void evaluate() {
		WeatherSettings s = settings;
		if (!s.active()) {
			return;
		}
		Boolean enough = enough(s);
		try {
			registry.set(s.rainVariable(), Boolean.toString(Boolean.TRUE.equals(enough)), ChangeSource.WEATHER);
		}
		catch (RuntimeException e) {
			log.warn("Rain variable '{}' cannot be set: {}", s.rainVariable(), e.getMessage());
		}
	}

	private Boolean enough(WeatherSettings s) {
		BigDecimal forecastRain = forecastRain();
		BigDecimal stationRain = stationRain(s);
		boolean byForecast = forecastRain != null && forecastRain.compareTo(s.thresholdMm()) >= 0;
		boolean byStation = stationRain != null && stationRain.compareTo(s.thresholdMm()) >= 0;
		return byForecast || byStation;
	}

	/** The current forecast, {@code null} if none or too old. */
	private Forecast fresh() {
		Forecast f = forecast;
		return f == null || f.fetchedAt().plus(MAX_AGE).isBefore(clock.instant()) ? null : f;
	}

	@Override
	public Optional<BigDecimal> value(Condition.Weather value) {
		Forecast f = fresh();
		if (f == null) {
			return Optional.empty();
		}
		Instant now = clock.instant();
		return Optional.ofNullable(switch (value) {
			case TEMP_MAX -> today(f, now) == null ? null : today(f, now).maxC();
			case TEMP_MIN -> today(f, now) == null ? null : today(f, now).minC();
			case WIND -> f.hourlyWindKmh().get(now.truncatedTo(ChronoUnit.HOURS));
			case GUSTS -> f.hourlyGustsKmh().get(now.truncatedTo(ChronoUnit.HOURS));
		});
	}

	private Forecast.Day today(Forecast f, Instant now) {
		return f.day(LocalDate.ofInstant(now, zone));
	}

	/** The values of all weather conditions right now; a value not known is missing. */
	public Map<Condition.Weather, BigDecimal> conditionValues() {
		Map<Condition.Weather, BigDecimal> values = new EnumMap<>(Condition.Weather.class);
		for (Condition.Weather w : Condition.Weather.values()) {
			value(w).ifPresent(v -> values.put(w, v));
		}
		return values;
	}

	/** Rain of yesterday plus the forecast of today, {@code null} if not known or too old. */
	BigDecimal forecastRain() {
		Forecast f = fresh();
		Instant now = clock.instant();
		if (f == null) {
			return null;
		}
		LocalDate today = LocalDate.ofInstant(now, zone);
		Forecast.Day yesterday = f.day(today.minusDays(1));
		Forecast.Day current = f.day(today);
		if (yesterday == null || current == null || yesterday.rainMm() == null || current.rainMm() == null) {
			return null;
		}
		return yesterday.rainMm().add(current.rainMm());
	}

	private BigDecimal stationRain(WeatherSettings s) {
		if (s.stationVariable() == null) {
			return null;
		}
		String value = registry.get(s.stationVariable()).map(v -> v.value().value()).orElse(null);
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return new BigDecimal(value);
		}
		catch (NumberFormatException e) {
			return null;
		}
	}

	public WeatherSettings settings() {
		return settings;
	}

	public Status status() {
		WeatherSettings s = settings;
		return new Status(client != null, s, forecast, lastError, error, forecastRain(), stationRain(s),
				s.active() ? enough(s) : null);
	}

	/**
	 * Checks and saves new settings and applies them at once.
	 *
	 * @throws IllegalArgumentException if a variable does not exist or has the wrong type
	 */
	public void saveSettings(WeatherSettings s) {
		if (s.rainVariable() != null) {
			check(s.rainVariable(), VariableType.BOOLEAN, true);
		}
		if (s.stationVariable() != null) {
			check(s.stationVariable(), VariableType.NUMBER, false);
		}
		if (s.thresholdMm() != null && s.thresholdMm().signum() <= 0) {
			throw new IllegalArgumentException("The threshold must be more than 0 mm.");
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("rainVariable", s.rainVariable());
		root.put("thresholdMm", s.thresholdMm() == null ? null : s.thresholdMm().toPlainString());
		root.put("stationVariable", s.stationVariable());
		JsonFiles.write(file, root);
		settings = s;
		log.info("Weather settings saved.");
		evaluate();
	}

	private void check(String key, VariableType type, boolean writable) {
		VariableDefinition d = registry.get(key)
			.orElseThrow(() -> new IllegalArgumentException("Unknown variable '" + key + "'."))
			.definition();
		if (d.type() != type || writable && !d.writable()) {
			throw new IllegalArgumentException("'" + key + "' must be a " + (writable ? "writable " : "")
					+ type.name().toLowerCase(java.util.Locale.ROOT) + " variable.");
		}
	}

	private WeatherSettings load() {
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return WeatherSettings.defaults();
		}
		String threshold = JsonFiles.string(root, "thresholdMm", file);
		return new WeatherSettings(JsonFiles.string(root, "rainVariable", file),
				threshold == null ? null : new BigDecimal(threshold), JsonFiles.string(root, "stationVariable", file));
	}

}
