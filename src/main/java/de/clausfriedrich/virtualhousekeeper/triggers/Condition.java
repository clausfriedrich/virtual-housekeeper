package de.clausfriedrich.virtualhousekeeper.triggers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A condition of a trigger: a value it must have for the trigger to switch on. Written as one line:
 * <ul>
 * <li>{@code presence.simulation on}, {@code rain.enough off}: a boolean variable</li>
 * <li>{@code temperature.outside < 5}, {@code wind > 30.5}: a number variable</li>
 * <li>{@code historian:32 min 24h < 5}: a statistic of a CCU-Historian data point over the last hours,
 * {@code min}, {@code max} or {@code mean}</li>
 * <li>{@code historian:1293 delta 7d < 10}: the increase of a counter over the last days or hours,
 * e.g. the rain of the last 7 days from a rain counter</li>
 * <li>{@code weather:temp_max > 28}, {@code weather:wind > 30}: a value of the Open-Meteo forecast,
 * see {@link Weather}</li>
 * <li>{@code climate:Wohnzimmer temp > 26}, {@code climate:Wohnzimmer power off}: a value of an air
 * conditioner from Sensibo, by the name of its room, see {@link Climate}</li>
 * </ul>
 *
 * @param variable    key of a housekeeper variable, {@code null} for a historian or weather condition
 * @param historianId data point id in the CCU-Historian, {@code null} for a variable or weather
 *                    condition
 * @param statistic   for a historian condition
 * @param hours       for a historian condition: the period, the last hours up to now
 * @param operator    what is compared
 * @param threshold   for {@code <} and {@code >}, otherwise {@code null}
 * @param weather     value of the Open-Meteo forecast, {@code null} for a variable or historian
 *                    condition
 * @param room        name of the room of an air conditioner, {@code null} for any other condition
 * @param climate     its value, {@code null} for any other condition
 */
public record Condition(String variable, Long historianId, Statistic statistic, Integer hours, Operator operator,
		BigDecimal threshold, Weather weather, String room, Climate climate) {

	/** A variable or historian condition. */
	public Condition(String variable, Long historianId, Statistic statistic, Integer hours, Operator operator,
			BigDecimal threshold) {
		this(variable, historianId, statistic, hours, operator, threshold, null, null, null);
	}

	/** A weather condition. */
	public Condition(Weather weather, Operator operator, BigDecimal threshold) {
		this(null, null, null, null, operator, threshold, weather, null, null);
	}

	/** A condition on an air conditioner. */
	public Condition(String room, Climate climate, Operator operator, BigDecimal threshold) {
		this(null, null, null, null, operator, threshold, null, room, climate);
	}

	/** Statistic of a historian data point; {@code DELTA} is the increase of a counter. */
	public enum Statistic {
		MIN, MAX, MEAN, DELTA
	}

	public enum Operator {

		ON("on"), OFF("off"), GREATER(">"), LESS("<");

		final String symbol;

		Operator(String symbol) {
			this.symbol = symbol;
		}

		boolean numeric() {
			return this == GREATER || this == LESS;
		}

	}

	/** A value of the Open-Meteo forecast. */
	public enum Weather {

		/** Highest temperature of today, °C. */
		TEMP_MAX("temp_max", "°C"),
		/** Lowest temperature of today, °C. */
		TEMP_MIN("temp_min", "°C"),
		/** Wind speed (10 m) of the current hour, km/h. */
		WIND("wind", "km/h"),
		/** Gusts (10 m) of the current hour, km/h. */
		GUSTS("gusts", "km/h");

		public final String key;

		public final String unit;

		Weather(String key, String unit) {
			this.key = key;
			this.unit = unit;
		}

		static Weather of(String key) {
			for (Weather w : values()) {
				if (w.key.equalsIgnoreCase(key)) {
					return w;
				}
			}
			throw new IllegalArgumentException("Unknown weather value '" + key + "'. Known: temp_max, temp_min, "
					+ "wind, gusts.");
		}

	}

	/** A value of an air conditioner. */
	public enum Climate {

		/** Temperature of the room, °C. */
		TEMP,
		/** Humidity of the room, %. */
		HUMIDITY,
		/** On or off. */
		POWER

	}

	/** Longest period of a historian condition, 31 days. */
	public static final int MAX_HOURS = 744;

	private static final Pattern VARIABLE = Pattern
		.compile("([A-Za-z0-9_.\\-]+)\\s+(on|off|<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?)?");

	private static final Pattern HISTORIAN = Pattern.compile(
			"historian:(\\d+)\\s+(min|max|mean|delta)\\s+(\\d{1,4})\\s*(h|d)\\s+(<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?)",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern WEATHER = Pattern.compile("weather:([A-Za-z_]+)\\s*(<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?)",
			Pattern.CASE_INSENSITIVE);

	/** The name of a room may contain spaces; the last words are the value and the comparison. */
	private static final Pattern CLIMATE = Pattern.compile(
			"climate:\\s*(\\S.*?)\\s+(temp|humidity|power)\\s*(?:\\s(on|off)|(<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?))",
			Pattern.CASE_INSENSITIVE);

	public Condition {
		Objects.requireNonNull(operator, "operator");
		if ((variable != null ? 1 : 0) + (historianId != null ? 1 : 0) + (weather != null ? 1 : 0)
				+ (climate != null ? 1 : 0) != 1) {
			throw new IllegalArgumentException(
					"A condition needs either a variable, a historian data point, a weather value or an air conditioner.");
		}
		if ((climate != null) != (room != null)) {
			throw new IllegalArgumentException("A climate condition needs a room and a value.");
		}
		if (climate != null && operator.numeric() == (climate == Climate.POWER)) {
			throw new IllegalArgumentException(climate == Climate.POWER ? "'power' takes on or off."
					: "A climate condition on temp or humidity compares with < or >.");
		}
		if (weather != null && !operator.numeric()) {
			throw new IllegalArgumentException("A weather condition compares with < or >.");
		}
		if (historianId != null) {
			if (statistic == null || hours == null || hours < 1 || hours > MAX_HOURS) {
				throw new IllegalArgumentException(
						"A historian condition needs min, max, mean or delta and 1 to " + MAX_HOURS + " hours or "
								+ MAX_HOURS / 24 + " days.");
			}
			if (!operator.numeric()) {
				throw new IllegalArgumentException("A historian condition compares with < or >.");
			}
		}
		if (operator.numeric() != (threshold != null)) {
			throw new IllegalArgumentException(operator.numeric() ? "'" + operator.symbol + "' needs a number."
					: "'" + operator.symbol + "' takes no number.");
		}
	}

	public boolean historian() {
		return historianId != null;
	}

	public boolean isWeather() {
		return weather != null;
	}

	public boolean isClimate() {
		return climate != null;
	}

	/** Whether a known value fulfils the condition. */
	boolean test(boolean value) {
		return operator == Operator.ON ? value : !value;
	}

	boolean test(BigDecimal value) {
		int c = value.compareTo(threshold);
		return operator == Operator.GREATER ? c > 0 : c < 0;
	}

	/** One condition as a line. */
	public static Condition parse(String line) {
		String s = line.strip();
		Matcher h = HISTORIAN.matcher(s);
		if (h.matches()) {
			return new Condition(null, Long.parseLong(h.group(1)),
					Statistic.valueOf(h.group(2).toUpperCase(Locale.ROOT)), hours(h.group(3), h.group(4)),
					operator(h.group(5)), number(h.group(6)));
		}
		if (s.regionMatches(true, 0, "weather:", 0, 8)) {
			Matcher w = WEATHER.matcher(s);
			if (!w.matches()) {
				throw new IllegalArgumentException("Condition '" + s + "' not understood. Examples: "
						+ "'weather:temp_max > 28', 'weather:wind > 30'.");
			}
			return new Condition(Weather.of(w.group(1)), operator(w.group(2)), number(w.group(3)));
		}
		if (s.regionMatches(true, 0, "climate:", 0, 8)) {
			Matcher c = CLIMATE.matcher(s);
			if (!c.matches()) {
				throw new IllegalArgumentException("Condition '" + s + "' not understood. Examples: "
						+ "'climate:Wohnzimmer temp > 26', 'climate:Wohnzimmer humidity > 60', "
						+ "'climate:Wohnzimmer power off'.");
			}
			return new Condition(c.group(1), Climate.valueOf(c.group(2).toUpperCase(Locale.ROOT)),
					operator(c.group(3) != null ? c.group(3) : c.group(4)),
					c.group(5) == null ? null : number(c.group(5)));
		}
		Matcher v = VARIABLE.matcher(s);
		if (v.matches()) {
			return new Condition(v.group(1), null, null, null, operator(v.group(2)),
					v.group(3) == null ? null : number(v.group(3)));
		}
		throw new IllegalArgumentException("Condition '" + s + "' not understood. Examples: 'rain.enough off', "
				+ "'temperature.outside < 5', 'historian:32 min 24h < 5', 'historian:1293 delta 7d < 10', "
				+ "'weather:temp_max > 28', 'climate:Wohnzimmer temp > 26'.");
	}

	/** One condition per line; empty lines are skipped. */
	public static List<Condition> parseLines(String text) {
		List<Condition> result = new ArrayList<>();
		if (text != null) {
			for (String line : text.split("\\R")) {
				if (!line.isBlank()) {
					result.add(parse(line));
				}
			}
		}
		return result;
	}

	private static Operator operator(String s) {
		for (Operator o : Operator.values()) {
			if (o.symbol.equals(s.toLowerCase(Locale.ROOT))) {
				return o;
			}
		}
		throw new IllegalArgumentException("Unknown operator '" + s + "'.");
	}

	private static int hours(String count, String unit) {
		return Integer.parseInt(count) * (unit.equalsIgnoreCase("d") ? 24 : 1);
	}

	/** Whole days of a counter as {@code 7d}, everything else in hours. */
	private String period() {
		return statistic == Statistic.DELTA && hours % 24 == 0 ? hours / 24 + "d" : hours + "h";
	}

	private static BigDecimal number(String s) {
		return new BigDecimal(s.replace(',', '.'));
	}

	@Override
	public String toString() {
		String left = historian() ? "historian:" + historianId + " " + statistic.name().toLowerCase(Locale.ROOT) + " "
				+ period() : isWeather() ? "weather:" + weather.key
						: isClimate() ? "climate:" + room + " " + climate.name().toLowerCase(Locale.ROOT) : variable;
		return left + " " + operator.symbol + (threshold == null ? "" : " " + threshold.toPlainString());
	}

}
