package de.clausfriedrich.virtualhousekeeper.variables;

import java.math.BigDecimal;
import java.util.Locale;

/** Data type of a variable. Values are kept as canonical strings and checked against the type. */
public enum VariableType {

	BOOLEAN, NUMBER, STRING;

	/** Longest value a {@link #STRING} variable accepts. */
	public static final int MAX_STRING_LENGTH = 1000;

	/**
	 * Checks a value and returns its canonical form ({@code true}/{@code false}, plain decimal
	 * number without trailing zeros, or the string itself).
	 *
	 * @throws IllegalArgumentException if the value does not fit the type
	 */
	public String normalize(String raw) {
		if (raw == null) {
			throw new IllegalArgumentException("A value is required.");
		}
		return switch (this) {
			case BOOLEAN -> switch (raw.strip().toLowerCase(Locale.ROOT)) {
				case "true" -> "true";
				case "false" -> "false";
				default -> throw new IllegalArgumentException("'" + raw + "' is not a boolean (true or false).");
			};
			case NUMBER -> {
				try {
					BigDecimal number = new BigDecimal(raw.strip()).stripTrailingZeros();
					yield number.signum() == 0 ? "0" : number.toPlainString();
				}
				catch (NumberFormatException e) {
					throw new IllegalArgumentException("'" + raw + "' is not a number.");
				}
			}
			case STRING -> {
				if (raw.length() > MAX_STRING_LENGTH) {
					throw new IllegalArgumentException(
							"The value is longer than " + MAX_STRING_LENGTH + " characters.");
				}
				yield raw;
			}
		};
	}

	/** The canonical string as a JSON-friendly object: Boolean, BigDecimal or String. */
	public Object toJson(String canonical) {
		if (canonical == null) {
			return null;
		}
		return switch (this) {
			case BOOLEAN -> Boolean.valueOf(canonical);
			case NUMBER -> new BigDecimal(canonical);
			case STRING -> canonical;
		};
	}

}
