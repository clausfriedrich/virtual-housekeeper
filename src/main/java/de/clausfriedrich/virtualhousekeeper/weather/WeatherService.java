package de.clausfriedrich.virtualhousekeeper.weather;

import java.math.BigDecimal;
import java.math.RoundingMode;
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

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.ConditionValues;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * The rain logic for the irrigation. It keeps one boolean variable "enough rain" up to date, which
 * irrigation triggers take as condition (e.g. {@code regen.ausreichend off}): checked before they
 * switch on and while they run.
 * <p>
 * The rain of yesterday and today is added up; enough if at least the threshold. Measured rain
 * counts before forecast rain (see {@link RainBalance}):
 * <ul>
 * <li><b>Without a weather station</b>: rain of yesterday plus the rain forecast for the whole of
 * today, both from Open-Meteo (fetched every {@link #FETCH}).</li>
 * <li><b>With a weather station</b> (two optional number variables, rain measured today and
 * yesterday): the measured rain of yesterday, plus the rain measured today until now, plus the
 * forecast only for the rest of today. Forecast rain that does not fall thus drops out of the sum
 * in the course of the day.</li>
 * </ul>
 * A station value that is missing, or whose variable has not been in step with the CCU for
 * {@link #STATION_MAX_AGE}, is replaced by Open-Meteo. If Open-Meteo cannot be reached (or its
 * values are older than {@link #MAX_AGE}), only the measured rain counts; without both the variable
 * is false and the irrigation runs as planned. Checked every {@link #TICK}.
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

	/** How long station values still count while the CCU cannot be reached. */
	static final Duration STATION_MAX_AGE = Duration.ofMinutes(15);

	static final Duration TICK = Duration.ofMinutes(1);

	static final String FILE = "weather.json";

	/** The state for the admin pages, the start page and /status. */
	public record Status(boolean configured, WeatherSettings settings, Forecast forecast, Instant lastError,
			String error, RainBalance rain, Boolean enough) {
	}

	private final OpenMeteoClient client;

	private final VariableRegistry registry;

	private final Path file;

	private final Clock clock;

	private final ZoneId zone;

	private final Instant created;

	private volatile CcuStatus ccu = CcuStatus.DISABLED;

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
		this.created = clock.instant();
		this.settings = load();
	}

	/** Lets the rain logic notice when station variables are no longer read from the CCU. */
	public void useCcu(CcuStatus ccu) {
		this.ccu = ccu;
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
				log.warn("Open-Meteo not readable, only measured rain counts: {}", message);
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
		try {
			registry.set(s.rainVariable(), Boolean.toString(enough(s)), ChangeSource.WEATHER);
		}
		catch (RuntimeException e) {
			log.warn("Rain variable '{}' cannot be set: {}", s.rainVariable(), e.getMessage());
		}
	}

	private boolean enough(WeatherSettings s) {
		BigDecimal total = balance(s).totalMm();
		return total != null && total.compareTo(s.thresholdMm()) >= 0;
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
			case WIND -> f.hourly(HourlyValue.WIND).get(now.truncatedTo(ChronoUnit.HOURS));
			// The value Open-Meteo gives at the full hour: the highest gusts of the hour before it.
			case GUSTS -> f.hourly(HourlyValue.GUSTS).get(now.truncatedTo(ChronoUnit.HOURS).minus(1, ChronoUnit.HOURS));
		});
	}

	/**
	 * The highest temperature forecast for the day in °C, e.g. for tomorrow; empty if not known.
	 * Without a forecast that is recent enough (e.g. right after the start) it is fetched at once.
	 */
	public Optional<BigDecimal> maxTemperature(LocalDate date) {
		if (fresh() == null) {
			fetch();
		}
		Forecast f = fresh();
		return Optional.ofNullable(f == null ? null : f.day(date)).map(Forecast.Day::maxC);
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

	/** The rain of yesterday and today, measured where possible, otherwise from Open-Meteo. */
	private RainBalance balance(WeatherSettings s) {
		Forecast f = fresh();
		Instant now = clock.instant();
		BigDecimal yesterday = measured(s.stationYesterdayVariable());
		BigDecimal today = measured(s.stationVariable());
		LocalDate date = LocalDate.ofInstant(now, zone);
		return new RainBalance(yesterday != null ? yesterday : dayRain(f, date.minusDays(1)), yesterday != null,
				today != null ? today : dayRain(f, date), today != null,
				today != null && f != null ? restOfToday(f, now) : null);
	}

	private static BigDecimal dayRain(Forecast f, LocalDate date) {
		Forecast.Day day = f == null ? null : f.day(date);
		return day == null ? null : day.rainMm();
	}

	/**
	 * The rain forecast from now until midnight. The current hour counts in proportion to the
	 * minutes left. {@code null} if hours are missing.
	 */
	private BigDecimal restOfToday(Forecast f, Instant now) {
		Instant midnight = LocalDate.ofInstant(now, zone).plusDays(1).atStartOfDay(zone).toInstant();
		BigDecimal weighted = BigDecimal.ZERO;
		long covered = 0;
		for (Map.Entry<Instant, BigDecimal> hour : f.hourly(HourlyValue.PRECIPITATION).entrySet()) {
			long from = Math.max(hour.getKey().getEpochSecond(), now.getEpochSecond());
			long to = Math.min(hour.getKey().getEpochSecond() + 3600, midnight.getEpochSecond());
			if (to > from) {
				covered += to - from;
				weighted = weighted.add(hour.getValue().multiply(BigDecimal.valueOf(to - from)));
			}
		}
		if (covered < midnight.getEpochSecond() - now.getEpochSecond()) {
			return null;
		}
		return weighted.divide(BigDecimal.valueOf(3600), 2, RoundingMode.HALF_UP);
	}

	/** The value of a station variable, {@code null} if there is none or it is out of date. */
	private BigDecimal measured(String key) {
		Variable variable = key == null ? null : registry.get(key).orElse(null);
		if (variable == null || !inStep(variable)) {
			return null;
		}
		String value = variable.value().value();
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

	/** Whether a variable that comes from the CCU is still read from there. */
	private boolean inStep(Variable variable) {
		if (!ccu.enabled() || !variable.settings().sendToCcu()) {
			return true;
		}
		if (ccu.status(variable.definition().key()).filter(s -> s.state() == CcuSync.State.ERROR).isPresent()) {
			return false;
		}
		// Not read yet right after the start: the stored value counts for the same time.
		Instant contact = ccu.lastContact() == null ? created : ccu.lastContact();
		return !contact.plus(STATION_MAX_AGE).isBefore(clock.instant());
	}

	public WeatherSettings settings() {
		return settings;
	}

	public Status status() {
		WeatherSettings s = settings;
		return new Status(client != null, s, forecast, lastError, error, balance(s), s.active() ? enough(s) : null);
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
		if (s.stationYesterdayVariable() != null) {
			check(s.stationYesterdayVariable(), VariableType.NUMBER, false);
			if (s.stationYesterdayVariable().equals(s.stationVariable())) {
				throw new IllegalArgumentException("Rain today and rain yesterday need two different variables.");
			}
		}
		if (s.thresholdMm() != null && s.thresholdMm().signum() <= 0) {
			throw new IllegalArgumentException("The threshold must be more than 0 mm.");
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("rainVariable", s.rainVariable());
		root.put("thresholdMm", s.thresholdMm() == null ? null : s.thresholdMm().toPlainString());
		root.put("stationVariable", s.stationVariable());
		root.put("stationYesterdayVariable", s.stationYesterdayVariable());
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
				threshold == null ? null : new BigDecimal(threshold), JsonFiles.string(root, "stationVariable", file),
				JsonFiles.string(root, "stationYesterdayVariable", file));
	}

}
