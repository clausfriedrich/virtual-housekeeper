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
 * </ul>
 *
 * @param variable    key of a housekeeper variable, {@code null} for a historian condition
 * @param historianId data point id in the CCU-Historian, {@code null} for a variable condition
 * @param statistic   for a historian condition
 * @param hours       for a historian condition: the period, the last hours up to now
 * @param operator    what is compared
 * @param threshold   for {@code <} and {@code >}, otherwise {@code null}
 */
public record Condition(String variable, Long historianId, Statistic statistic, Integer hours, Operator operator,
		BigDecimal threshold) {

	/** Statistic of a historian data point. */
	public enum Statistic {
		MIN, MAX, MEAN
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

	/** Longest period of a historian condition, 31 days. */
	public static final int MAX_HOURS = 744;

	private static final Pattern VARIABLE = Pattern
		.compile("([A-Za-z0-9_.\\-]+)\\s+(on|off|<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?)?");

	private static final Pattern HISTORIAN = Pattern.compile(
			"historian:(\\d+)\\s+(min|max|mean)\\s+(\\d+)\\s*h\\s+(<|>)\\s*([-+]?\\d+(?:[.,]\\d+)?)",
			Pattern.CASE_INSENSITIVE);

	public Condition {
		Objects.requireNonNull(operator, "operator");
		if ((variable == null) == (historianId == null)) {
			throw new IllegalArgumentException("A condition needs either a variable or a historian data point.");
		}
		if (historianId != null) {
			if (statistic == null || hours == null || hours < 1 || hours > MAX_HOURS) {
				throw new IllegalArgumentException(
						"A historian condition needs min, max or mean and 1 to " + MAX_HOURS + " hours.");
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
					Statistic.valueOf(h.group(2).toUpperCase(Locale.ROOT)), Integer.parseInt(h.group(3)),
					operator(h.group(4)), number(h.group(5)));
		}
		Matcher v = VARIABLE.matcher(s);
		if (v.matches()) {
			return new Condition(v.group(1), null, null, null, operator(v.group(2)),
					v.group(3) == null ? null : number(v.group(3)));
		}
		throw new IllegalArgumentException("Condition '" + s + "' not understood. Examples: 'rain.enough off', "
				+ "'temperature.outside < 5', 'historian:32 min 24h < 5'.");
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

	private static BigDecimal number(String s) {
		return new BigDecimal(s.replace(',', '.'));
	}

	@Override
	public String toString() {
		String left = historian() ? "historian:" + historianId + " " + statistic.name().toLowerCase(Locale.ROOT) + " "
				+ hours + "h" : variable;
		return left + " " + operator.symbol + (threshold == null ? "" : " " + threshold.toPlainString());
	}

}
