package de.clausfriedrich.virtualhousekeeper.trends;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.clausfriedrich.virtualhousekeeper.weather.Forecast;
import de.clausfriedrich.virtualhousekeeper.weather.HourlyValue;

/**
 * One trend tile of the overview: a small chart of one value over a period. Tiles are pure
 * configuration ({@code trends.json}); none is built in.
 *
 * @param id          unique, letters, digits and {@code -}
 * @param title       shown on the tile
 * @param source      where the values come from
 * @param historianId data point of the CCU-Historian, only with {@link Source#HISTORIAN}
 * @param chart       kind of chart
 * @param range       period: {@code 48h}, {@code 7d} back from now, {@code next48h} ahead (only Open-Meteo), or both as
 *                    {@code 48h+next48h}
 * @param interval    width of one value in the chart, e.g. {@code 1h}, {@code 15m}, {@code 1d}
 * @param aggregate   what one value shows
 * @param unit        shown after the numbers, may be empty
 * @param decimals    decimal places, 0 to 3
 * @param order       position among the trend tiles, smaller first
 * @param group       trends with the same group are shown together in one tile with this title; empty for an own tile
 * @param forecast    what Open-Meteo forecasts, only with {@link Source#OPEN_METEO}; {@code null} is the precipitation
 */
public record TrendTile(String id, String title, Source source, Long historianId, Chart chart, String range,
		String interval, Aggregate aggregate, String unit, int decimals, int order, String group,
		HourlyValue forecast) {

	/** At most this many values per chart. */
	public static final int MAX_POINTS = 400;

	/** Open-Meteo has the forecast for at most this far ahead (today and two more days are fetched). */
	public static final Duration MAX_FORECAST = Duration.ofHours(48);

	/** Open-Meteo has past hours for at most this far back. */
	public static final Duration MAX_FORECAST_BACK = Duration.ofDays(Forecast.PAST_DAYS);

	public static final Duration MAX_RANGE = Duration.ofDays(31);

	private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");

	private static final Pattern SPAN = Pattern.compile("([1-9][0-9]{0,3})([mhd])");

	public enum Source {
		/** Archived values of the CCU-Historian. */
		HISTORIAN("historian"),
		/** Hourly forecast of Open-Meteo, see {@link HourlyValue}. */
		OPEN_METEO("openmeteo");

		private final String id;

		Source(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}

		public static Source of(String id) {
			for (Source s : values()) {
				if (s.id.equals(id)) {
					return s;
				}
			}
			throw new IllegalArgumentException("Unknown source '" + id + "'.");
		}
	}

	public enum Chart {
		/** Line of the values. */
		LINE("line"),
		/** Line of the means with a pale band between minimum and maximum of each interval. */
		BAND("band"),
		/** One bar per interval from zero. */
		BAR("bar");

		private final String id;

		Chart(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}

		public static Chart of(String id) {
			for (Chart c : values()) {
				if (c.id.equals(id)) {
					return c;
				}
			}
			throw new IllegalArgumentException("Unknown chart '" + id + "'.");
		}
	}

	public enum Aggregate {
		/** Mean of the interval, time-weighted for the CCU-Historian. */
		MEAN("mean"),
		/** Lowest value of the interval. */
		MIN("min"),
		/** Highest value of the interval. */
		MAX("max"),
		/** Increase of a meter reading in the interval, e.g. rain from a rain counter (CCU-Historian). */
		DELTA("delta"),
		/** Sum of the hourly millimetres in the interval (Open-Meteo rain and evapotranspiration). */
		SUM("sum");

		private final String id;

		Aggregate(String id) {
			this.id = id;
		}

		public String id() {
			return id;
		}

		/** Bars and sums show the total of the period as big value, the others the latest value. */
		public boolean summed() {
			return this == DELTA || this == SUM;
		}

		public static Aggregate of(String id) {
			for (Aggregate a : values()) {
				if (a.id.equals(id)) {
					return a;
				}
			}
			throw new IllegalArgumentException("Unknown value '" + id + "'.");
		}
	}

	public TrendTile {
		title = title == null ? "" : title.strip();
		unit = unit == null ? "" : unit.strip();
		range = range == null ? "" : range(part(range, false), part(range, true));
		interval = interval == null ? "" : interval.strip().toLowerCase(Locale.ROOT);
		group = group == null ? "" : group.strip();
		forecast = source != Source.OPEN_METEO ? null : forecast == null ? HourlyValue.PRECIPITATION : forecast;
	}

	/** Without the kind of forecast: precipitation. */
	public TrendTile(String id, String title, Source source, Long historianId, Chart chart, String range,
			String interval, Aggregate aggregate, String unit, int decimals, int order, String group) {
		this(id, title, source, historianId, chart, range, interval, aggregate, unit, decimals, order, group, null);
	}

	/** A trend with its own tile. */
	public TrendTile(String id, String title, Source source, Long historianId, Chart chart, String range,
			String interval, Aggregate aggregate, String unit, int decimals, int order) {
		this(id, title, source, historianId, chart, range, interval, aggregate, unit, decimals, order, "");
	}

	/** The same tile with another id. */
	public TrendTile withId(String newId) {
		return new TrendTile(newId, title, source, historianId, chart, range, interval, aggregate, unit, decimals,
				order, group, forecast);
	}

	/**
	 * The period from its two parts.
	 *
	 * @param past  e.g. {@code 48h}, empty for none
	 * @param ahead e.g. {@code 48h}, empty for none
	 */
	public static String range(String past, String ahead) {
		String p = past == null ? "" : past.strip().toLowerCase(Locale.ROOT);
		String a = ahead == null ? "" : ahead.strip().toLowerCase(Locale.ROOT);
		if (a.isEmpty()) {
			return p;
		}
		return (p.isEmpty() ? "" : p + "+") + (a.startsWith("next") ? a : "next" + a);
	}

	private static String part(String range, boolean ahead) {
		String r = range.strip().toLowerCase(Locale.ROOT);
		int next = r.indexOf("next");
		if (ahead) {
			return next < 0 ? "" : r.substring(next + 4).strip();
		}
		String past = next < 0 ? r : r.substring(0, next).strip();
		return next >= 0 && past.endsWith("+") ? past.substring(0, past.length() - 1).strip() : past;
	}

	/** The part of the period back from now, e.g. {@code 48h}; empty if there is none. */
	public String pastText() {
		return part(range, false);
	}

	/** The part of the period ahead (forecast), e.g. {@code 48h}; empty if there is none. */
	public String aheadText() {
		return part(range, true);
	}

	/** Whether the period includes the past. */
	public boolean past() {
		return !pastText().isEmpty();
	}

	/** Whether the period includes the time ahead (forecast). */
	public boolean ahead() {
		return !aheadText().isEmpty();
	}

	/** Length of the past part, zero if there is none. */
	public Duration pastDuration() {
		return past() ? span(pastText(), "past") : Duration.ZERO;
	}

	/** Length of the part ahead, zero if there is none. */
	public Duration aheadDuration() {
		return ahead() ? span(aheadText(), "forecast") : Duration.ZERO;
	}

	/** Length of the period, both parts together. */
	public Duration rangeDuration() {
		return pastDuration().plus(aheadDuration());
	}

	/** Width of one value. */
	public Duration intervalDuration() {
		return span(interval, "interval");
	}

	/** A readable period, e.g. "last 48 h", "next 2 d" or "last 48 h / next 48 h". */
	public String rangeText() {
		return (past() ? "last " + spanText(pastText()) : "") + (past() && ahead() ? " / " : "")
				+ (ahead() ? "next " + spanText(aheadText()) : "");
	}

	private static String spanText(String text) {
		Matcher m = SPAN.matcher(text);
		if (!m.matches()) {
			return text;
		}
		return m.group(1) + switch (m.group(2)) {
			case "m" -> " min";
			case "h" -> " h";
			default -> " d";
		};
	}

	/**
	 * Checks the tile.
	 *
	 * @throws IllegalArgumentException with a readable reason
	 */
	public void validate() {
		if (id == null || !ID.matcher(id).matches()) {
			throw new IllegalArgumentException("The id may only contain a-z, 0-9 and '-' (at most 40).");
		}
		if (title.isEmpty() || title.length() > 40) {
			throw new IllegalArgumentException("The title must have 1 to 40 characters.");
		}
		if (source == null || chart == null || aggregate == null) {
			throw new IllegalArgumentException("Source, chart and value must be set.");
		}
		if (unit.length() > 10) {
			throw new IllegalArgumentException("The unit may have at most 10 characters.");
		}
		if (group.length() > 40) {
			throw new IllegalArgumentException("The group may have at most 40 characters.");
		}
		if (decimals < 0 || decimals > 3) {
			throw new IllegalArgumentException("Decimals must be 0 to 3.");
		}
		if (range.isEmpty()) {
			throw new IllegalArgumentException("Past or forecast must be set, e.g. 48h.");
		}
		Duration r = rangeDuration();
		Duration i = intervalDuration();
		// With both parts they share the current interval.
		long values = r.dividedBy(i) - (past() && ahead() ? 1 : 0);
		if (values < 2 || pastDuration().toSeconds() % i.toSeconds() != 0
				|| aheadDuration().toSeconds() % i.toSeconds() != 0) {
			throw new IllegalArgumentException(
					"Past and forecast must be multiples of the interval (at least 2 values).");
		}
		if (r.dividedBy(i) > MAX_POINTS) {
			throw new IllegalArgumentException("At most " + MAX_POINTS + " values per chart: choose a wider interval.");
		}
		switch (source) {
			case HISTORIAN -> {
				if (historianId == null || historianId <= 0) {
					throw new IllegalArgumentException("A CCU-Historian tile needs the id of the data point.");
				}
				if (ahead()) {
					throw new IllegalArgumentException("The CCU-Historian has only past values: leave the forecast empty.");
				}
				if (r.compareTo(MAX_RANGE) > 0) {
					throw new IllegalArgumentException("At most 31 days back.");
				}
				if (aggregate == Aggregate.SUM) {
					throw new IllegalArgumentException("For the CCU-Historian choose mean, min, max or delta.");
				}
				if (chart == Chart.BAND && aggregate != Aggregate.MEAN) {
					throw new IllegalArgumentException("The band chart needs the value 'mean'.");
				}
			}
			case OPEN_METEO -> {
				if (aheadDuration().compareTo(MAX_FORECAST) > 0) {
					throw new IllegalArgumentException("Open-Meteo: at most 48h ahead.");
				}
				if (pastDuration().compareTo(MAX_FORECAST_BACK) > 0) {
					throw new IllegalArgumentException("Open-Meteo: at most 7d back.");
				}
				if (i.toSeconds() % 3600 != 0) {
					throw new IllegalArgumentException("Open-Meteo: the interval must be whole hours.");
				}
				if (forecast.summed() && aggregate != Aggregate.SUM) {
					throw new IllegalArgumentException("Open-Meteo " + forecast.label() + ": the value must be 'sum'.");
				}
				if (!forecast.summed() && (aggregate == Aggregate.SUM || aggregate == Aggregate.DELTA)) {
					throw new IllegalArgumentException(
							"Open-Meteo " + forecast.label() + ": the value must be 'mean', 'min' or 'max'.");
				}
				if (chart == Chart.BAND) {
					throw new IllegalArgumentException("Open-Meteo: choose line or bar.");
				}
			}
		}
	}

	private static Duration span(String text, String what) {
		Matcher m = SPAN.matcher(text);
		if (!m.matches()) {
			throw new IllegalArgumentException("The " + what + " must look like 15m, 48h or 7d.");
		}
		long n = Long.parseLong(m.group(1));
		return switch (m.group(2)) {
			case "m" -> Duration.ofMinutes(n);
			case "h" -> Duration.ofHours(n);
			default -> Duration.ofDays(n);
		};
	}

}
