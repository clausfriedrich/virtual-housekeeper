package de.clausfriedrich.virtualhousekeeper.trends;

import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.Bucket;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Aggregate;
import de.clausfriedrich.virtualhousekeeper.trends.TrendTile.Source;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;
import de.clausfriedrich.virtualhousekeeper.weather.Forecast;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;

/**
 * The trend tiles of the overview: their configuration in {@code trends.json} and the values of
 * their charts. Values of the CCU-Historian are fetched in the background every {@link #REFRESH}
 * and after a tile was saved, so the overview never waits for the network. The forecast tiles take
 * the hourly values the weather service fetched from Open-Meteo.
 */
public final class TrendService implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(TrendService.class);

	static final String FILE = "trends.json";

	static final Duration REFRESH = Duration.ofMinutes(10);

	/** Values of the CCU-Historian older than this count as not current. */
	static final Duration MAX_AGE = Duration.ofMinutes(30);

	/** A forecast older than this counts as not current (as for the rain logic). */
	static final Duration MAX_FORECAST_AGE = Duration.ofHours(6);

	/** At most this many data points per call of the CCU-Historian. */
	static final int BATCH = 20;

	/**
	 * One value of a chart.
	 *
	 * @param begin start of the interval
	 * @param end   end of the interval (start plus the interval, also for the current one)
	 * @param value {@code null} if there are no values in the interval
	 * @param min   lowest value of the interval, only for the band chart
	 * @param max   highest value of the interval, only for the band chart
	 */
	public record Point(Instant begin, Instant end, BigDecimal value, BigDecimal min, BigDecimal max) {
	}

	/**
	 * What a tile shows.
	 *
	 * @param from    start of the period
	 * @param to      end of the period
	 * @param points  one per interval, oldest first; empty if not known
	 * @param big     the latest value (forecast: the one of the current interval), or the sum of the period for
	 *                {@link Aggregate#summed()}; may be {@code null}
	 * @param min     lowest value in the chart, {@code null} without values
	 * @param max     highest value in the chart, {@code null} without values
	 * @param problem why there are no current values, {@code null} if all is well
	 * @param ahead   only for a sum over past and forecast: the sum from the current hour on, then
	 *                {@code big} is the sum until now; otherwise {@code null}
	 */
	public record Series(Instant from, Instant to, List<Point> points, BigDecimal big, BigDecimal min,
			BigDecimal max, String problem, BigDecimal ahead) {

		public Series(Instant from, Instant to, List<Point> points, BigDecimal big, BigDecimal min, BigDecimal max,
				String problem) {
			this(from, to, points, big, min, max, problem, null);
		}

		public boolean hasValues() {
			return problem == null && points.stream().anyMatch(p -> p.value() != null);
		}
	}

	/** How long the list of data points of the CCU-Historian is kept for the form. */
	static final Duration DATA_POINTS_MAX_AGE = Duration.ofHours(1);

	/**
	 * The data points of the CCU-Historian for choosing one in the form.
	 *
	 * @param list  sorted by name; empty if not known
	 * @param error why the list is missing, {@code null} if all is well
	 */
	public record DataPoints(List<HistorianClient.DataPoint> list, String error) {
	}

	private record Fetched(List<Bucket> buckets, Instant from, Instant at) {
	}

	private final HistorianClient historian;

	private final Supplier<Forecast> forecast;

	private final Path file;

	private final Clock clock;

	private final ZoneId zone;

	private final List<TrendTile> tiles = new CopyOnWriteArrayList<>();

	private final Map<String, Fetched> cache = new ConcurrentHashMap<>();

	private final Map<String, String> errors = new ConcurrentHashMap<>();

	private ScheduledExecutorService executor;

	private List<HistorianClient.DataPoint> dataPoints;

	private Instant dataPointsAt;

	/**
	 * @param historian {@code null} if the CCU-Historian is not configured
	 * @param forecast  the latest forecast of Open-Meteo, may give {@code null}
	 * @throws IllegalStateException if {@code trends.json} cannot be read
	 */
	public TrendService(HistorianClient historian, Supplier<Forecast> forecast, Path dataDir, Clock clock,
			ZoneId zone) {
		this.historian = historian;
		this.forecast = forecast == null ? () -> null : forecast;
		this.file = dataDir.resolve(FILE);
		this.clock = clock;
		this.zone = zone;
		tiles.addAll(load());
	}

	/** Fetches at once and then regularly on an own thread. */
	public synchronized void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "trends");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::refreshSafely, 0, REFRESH.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	/** Whether the CCU-Historian is configured. */
	public boolean historianConfigured() {
		return historian != null;
	}

	/**
	 * The data points of the CCU-Historian with a positive id, sorted by name. Fetched when first
	 * needed and again after {@link #DATA_POINTS_MAX_AGE}; after an error the last list is kept.
	 */
	public synchronized DataPoints dataPoints() {
		if (historian == null) {
			return new DataPoints(List.of(), "The CCU-Historian is not configured.");
		}
		Instant now = clock.instant();
		if (dataPoints != null && dataPointsAt.plus(DATA_POINTS_MAX_AGE).isAfter(now)) {
			return new DataPoints(dataPoints, null);
		}
		try {
			dataPoints = historian.dataPoints()
				.stream()
				.filter(d -> d.id() > 0)
				.sorted(Comparator.comparing((HistorianClient.DataPoint d) -> label(d), String.CASE_INSENSITIVE_ORDER)
					.thenComparingLong(HistorianClient.DataPoint::id))
				.toList();
			dataPointsAt = now;
			return new DataPoints(dataPoints, null);
		}
		catch (RuntimeException e) {
			log.warn("Data points of the CCU-Historian not readable: {}", e.getMessage());
			return new DataPoints(dataPoints == null ? List.of() : dataPoints,
					"The CCU-Historian could not be read: " + e.getMessage());
		}
	}

	/** Display name, otherwise the ISE name. */
	public static String label(HistorianClient.DataPoint d) {
		return d.displayName() == null ? d.iseName() : d.displayName();
	}

	/** The tiles sorted by order and title. */
	public List<TrendTile> list() {
		return tiles.stream()
			.sorted(Comparator.comparingInt(TrendTile::order).thenComparing(TrendTile::title))
			.toList();
	}

	public java.util.Optional<TrendTile> get(String id) {
		return tiles.stream().filter(t -> t.id().equals(id)).findFirst();
	}

	/**
	 * Adds a tile (empty id: made from the title) or replaces the one with the same id, saves and
	 * fetches its values in the background.
	 *
	 * @return the saved tile
	 * @throws IllegalArgumentException if the tile is not valid
	 */
	public synchronized TrendTile save(TrendTile tile) {
		TrendTile t = tile.id() == null || tile.id().isBlank() ? tile.withId(newId(tile.title())) : tile;
		t.validate();
		List<TrendTile> next = new ArrayList<>(tiles);
		next.removeIf(x -> x.id().equals(t.id()));
		next.add(t);
		write(next);
		tiles.clear();
		tiles.addAll(next);
		cache.remove(t.id());
		errors.remove(t.id());
		log.info("Trend tile '{}' saved.", t.id());
		refreshLater();
		return t;
	}

	/** Deletes a tile; unknown ids are ignored. */
	public synchronized void delete(String id) {
		List<TrendTile> next = new ArrayList<>(tiles);
		if (next.removeIf(x -> x.id().equals(id))) {
			write(next);
			tiles.clear();
			tiles.addAll(next);
			cache.remove(id);
			errors.remove(id);
			log.info("Trend tile '{}' deleted.", id);
		}
	}

	private String newId(String title) {
		String base = java.text.Normalizer.normalize(title == null ? "" : title, java.text.Normalizer.Form.NFD)
			.replaceAll("\\p{M}", "")
			.toLowerCase(java.util.Locale.ROOT)
			.replace("ß", "ss")
			.replaceAll("[^a-z0-9]+", "-")
			.replaceAll("^-+|-+$", "");
		if (base.isEmpty()) {
			base = "tile";
		}
		base = base.length() > 34 ? base.substring(0, 34) : base;
		String id = base;
		for (int n = 2; get(id).isPresent(); n++) {
			id = base + "-" + n;
		}
		return id;
	}

	// --- values -------------------------------------------------------------------------------------

	/** The current time, as the periods of the tiles see it. */
	public Instant now() {
		return clock.instant();
	}

	/** What the tile shows now. */
	public Series series(TrendTile tile) {
		Instant now = clock.instant();
		Duration interval = tile.intervalDuration();
		Duration range = tile.rangeDuration();
		if (tile.source() == Source.OPEN_METEO) {
			// Only ahead it starts with the current hour, whatever the interval. With a past part it has the
			// intervals of the CCU-Historian, so that both can be compared.
			if (!tile.past()) {
				Instant from = floor(now, Duration.ofHours(1));
				return forecastSeries(tile, from, from.plus(range), interval, now);
			}
			Instant from = begin(tile, now);
			Instant to = tile.ahead() ? floor(now, interval).plus(tile.aheadDuration()) : from.plus(range);
			return forecastSeries(tile, from, to, interval, now);
		}
		Instant from = begin(tile, now);
		Instant to = from.plus(range);
		if (historian == null) {
			return empty(from, to, "CCU-Historian not configured");
		}
		Fetched f = cache.get(tile.id());
		if (f == null) {
			String error = errors.get(tile.id());
			return empty(from, to, error != null ? "CCU-Historian not readable" : "Not fetched yet");
		}
		if (f.at().plus(MAX_AGE).isBefore(now)) {
			return empty(from, to, "No current values");
		}
		List<Point> points = new ArrayList<>();
		BigDecimal latest = null;
		for (Bucket b : f.buckets()) {
			if (b.count() == 0 && b.delta() == null) {
				points.add(new Point(b.begin(), b.begin().plus(interval), null, null, null));
				continue;
			}
			BigDecimal value = switch (tile.aggregate()) {
				case MEAN -> b.mean();
				case MIN -> b.min();
				case MAX -> b.max();
				case DELTA -> b.delta();
				case SUM -> null;
			};
			if (tile.aggregate() == Aggregate.DELTA && value == null) {
				value = BigDecimal.ZERO;
			}
			points.add(new Point(b.begin(), b.begin().plus(interval), value, b.min(), b.max()));
			if (b.last() != null) {
				latest = b.last();
			}
			else if (value != null) {
				latest = value;
			}
		}
		Instant fFrom = f.from();
		return finish(tile, fFrom, fFrom.plus(range), points, latest);
	}

	private Series forecastSeries(TrendTile tile, Instant from, Instant to, Duration interval, Instant now) {
		Forecast fc = forecast.get();
		Map<Instant, BigDecimal> hourly = fc == null ? Map.of() : fc.hourly(tile.forecast());
		if (hourly.isEmpty()) {
			return empty(from, to, "No forecast");
		}
		if (fc.fetchedAt().plus(MAX_FORECAST_AGE).isBefore(now)) {
			return empty(from, to, "No current forecast");
		}
		List<Point> points = new ArrayList<>();
		BigDecimal current = null;
		for (Instant t = from; t.isBefore(to); t = t.plus(interval)) {
			List<BigDecimal> values = new ArrayList<>();
			for (Instant h = t; h.isBefore(t.plus(interval)); h = h.plus(Duration.ofHours(1))) {
				// Like measured values, a period only back ends now, also within a wide interval.
				BigDecimal value = !tile.ahead() && h.isAfter(now) ? null : hourly.get(h);
				if (value != null) {
					values.add(value);
				}
			}
			BigDecimal value = combine(tile.aggregate(), values);
			points.add(new Point(t, t.plus(interval), value, null, null));
			if (!t.isAfter(now) && t.plus(interval).isAfter(now)) {
				current = value;
			}
		}
		Series s = finish(tile, from, to, points, current);
		if (!tile.aggregate().summed() || !tile.past() || !tile.ahead()) {
			return s;
		}
		// The same totals as two trends would have: the current hour counts in both.
		return new Series(from, to, s.points(), sum(hourly, from, now.plusMillis(1)), s.min(), s.max(), null,
				sum(hourly, floor(now, Duration.ofHours(1)), to));
	}

	/** Sum of the hours that start in the period, {@code null} without any. */
	private static BigDecimal sum(Map<Instant, BigDecimal> hourly, Instant from, Instant to) {
		return combine(Aggregate.SUM, hourly.entrySet().stream()
			.filter(e -> !e.getKey().isBefore(from) && e.getKey().isBefore(to)).map(Map.Entry::getValue).toList());
	}

	/** One value for the hours of an interval, {@code null} without hours. */
	private static BigDecimal combine(Aggregate aggregate, List<BigDecimal> values) {
		if (values.isEmpty()) {
			return null;
		}
		return switch (aggregate) {
			case MIN -> Collections.min(values);
			case MAX -> Collections.max(values);
			case MEAN -> values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
				.divide(BigDecimal.valueOf(values.size()), MathContext.DECIMAL32);
			case SUM, DELTA -> values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
		};
	}

	private static Series finish(TrendTile tile, Instant from, Instant to, List<Point> points, BigDecimal latest) {
		BigDecimal min = null;
		BigDecimal max = null;
		BigDecimal sum = null;
		for (Point p : points) {
			if (p.value() == null) {
				continue;
			}
			min = min == null || p.value().compareTo(min) < 0 ? p.value() : min;
			max = max == null || p.value().compareTo(max) > 0 ? p.value() : max;
			sum = sum == null ? p.value() : sum.add(p.value());
		}
		BigDecimal big = tile.aggregate().summed() ? sum : latest;
		return new Series(from, to, List.copyOf(points), big, min, max, null);
	}

	private static Series empty(Instant from, Instant to, String problem) {
		return new Series(from, to, List.of(), null, null, null, problem);
	}

	/** First interval of a past period: the last one is the current, still running interval. */
	Instant begin(TrendTile tile, Instant now) {
		Duration interval = tile.intervalDuration();
		return floor(now, interval).plus(interval).minus(tile.pastDuration());
	}

	/** Start of the interval that contains {@code now}, in local time (days start at midnight). */
	Instant floor(Instant now, Duration interval) {
		ZonedDateTime t = now.atZone(zone);
		long minutes = interval.toMinutes();
		if (minutes >= 24 * 60) {
			return t.truncatedTo(ChronoUnit.DAYS).toInstant();
		}
		if (minutes >= 60) {
			long hours = minutes / 60;
			ZonedDateTime hour = t.truncatedTo(ChronoUnit.HOURS);
			return hour.minusHours(24 % hours == 0 ? hour.getHour() % hours : 0).toInstant();
		}
		ZonedDateTime minute = t.truncatedTo(ChronoUnit.MINUTES);
		return minute.minusMinutes(60 % minutes == 0 ? minute.getMinute() % minutes : 0).toInstant();
	}

	// --- fetching -----------------------------------------------------------------------------------

	private void refreshLater() {
		ScheduledExecutorService e = executor;
		if (e != null) {
			try {
				e.execute(this::refreshSafely);
			}
			catch (RejectedExecutionException ex) {
				// stopped
			}
		}
	}

	private void refreshSafely() {
		try {
			refresh();
		}
		catch (RuntimeException e) {
			log.error("Error while reading trends from the CCU-Historian", e);
		}
	}

	private record Group(boolean counter, String interval, Instant from) {
	}

	/** Fetches the values of all CCU-Historian tiles, several data points per call where possible. */
	void refresh() {
		if (historian == null) {
			return;
		}
		Instant now = clock.instant();
		Map<Group, List<TrendTile>> groups = new LinkedHashMap<>();
		for (TrendTile t : list()) {
			if (t.source() == Source.HISTORIAN) {
				groups.computeIfAbsent(new Group(t.aggregate() == Aggregate.DELTA, t.interval(), begin(t, now)),
						g -> new ArrayList<>()).add(t);
			}
		}
		for (Map.Entry<Group, List<TrendTile>> e : groups.entrySet()) {
			Group g = e.getKey();
			List<Long> ids = e.getValue().stream().map(TrendTile::historianId).distinct().toList();
			for (int i = 0; i < ids.size(); i += BATCH) {
				List<Long> batch = ids.subList(i, Math.min(ids.size(), i + BATCH));
				try {
					Map<Long, List<Bucket>> values = g.counter() ? historian.counterDeltas(batch, g.from(), g.interval())
							: historian.series(batch, g.from(), g.interval());
					Instant at = clock.instant();
					for (TrendTile t : e.getValue()) {
						if (batch.contains(t.historianId())) {
							cache.put(t.id(), new Fetched(values.getOrDefault(t.historianId(), List.of()), g.from(), at));
							errors.remove(t.id());
						}
					}
				}
				catch (RuntimeException ex) {
					String message = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
					for (TrendTile t : e.getValue()) {
						if (batch.contains(t.historianId()) && !message.equals(errors.put(t.id(), message))) {
							log.warn("Trend '{}' not readable from the CCU-Historian: {}", t.id(), message);
						}
					}
				}
			}
		}
	}

	// --- file ---------------------------------------------------------------------------------------

	private void write(List<TrendTile> list) {
		List<Map<String, Object>> out = new ArrayList<>();
		for (TrendTile t : list) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", t.id());
			m.put("title", t.title());
			Map<String, Object> source = new LinkedHashMap<>();
			source.put("type", t.source().id());
			if (t.source() == Source.HISTORIAN) {
				source.put("id", t.historianId());
			}
			else {
				source.put("value", t.forecast().id());
			}
			m.put("source", source);
			m.put("chart", t.chart().id());
			m.put("range", t.range());
			m.put("interval", t.interval());
			m.put("aggregate", t.aggregate().id());
			m.put("unit", t.unit());
			m.put("decimals", t.decimals());
			m.put("order", t.order());
			if (!t.group().isEmpty()) {
				m.put("group", t.group());
			}
			out.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", 1);
		root.put("tiles", out);
		JsonFiles.write(file, root);
	}

	@SuppressWarnings("unchecked")
	private List<TrendTile> load() {
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return List.of();
		}
		Object list = root.get("tiles");
		if (list == null) {
			return List.of();
		}
		if (!(list instanceof List<?> items)) {
			throw new IllegalStateException(file + ": 'tiles' must be a JSON array.");
		}
		List<TrendTile> result = new ArrayList<>();
		for (Object item : items) {
			if (!(item instanceof Map)) {
				throw new IllegalStateException(file + ": every tile must be a JSON object.");
			}
			Map<String, Object> m = (Map<String, Object>) item;
			try {
				Map<String, Object> source = JsonFiles.object(m, "source", file);
				Integer historianId = JsonFiles.integer(source, "id", file);
				String forecast = JsonFiles.string(source, "value", file);
				Integer decimals = JsonFiles.integer(m, "decimals", file);
				Integer order = JsonFiles.integer(m, "order", file);
				TrendTile t = new TrendTile(JsonFiles.string(m, "id", file), JsonFiles.string(m, "title", file),
						Source.of(Objects.requireNonNullElse(JsonFiles.string(source, "type", file), "")),
						historianId == null ? null : historianId.longValue(),
						TrendTile.Chart.of(Objects.requireNonNullElse(JsonFiles.string(m, "chart", file), "")),
						JsonFiles.string(m, "range", file), JsonFiles.string(m, "interval", file),
						Aggregate.of(Objects.requireNonNullElse(JsonFiles.string(m, "aggregate", file), "")),
						JsonFiles.string(m, "unit", file), decimals == null ? 1 : decimals, order == null ? 0 : order,
						JsonFiles.string(m, "group", file), forecast == null ? null : HourlyValue.of(forecast));
				t.validate();
				result.add(t);
			}
			catch (IllegalArgumentException e) {
				throw new IllegalStateException(file + ": tile " + m.get("id") + ": " + e.getMessage(), e);
			}
		}
		return result;
	}

}
