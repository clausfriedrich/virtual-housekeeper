package de.clausfriedrich.virtualhousekeeper.triggers;

import java.util.Optional;

/**
 * The symbols that can stand in front of a trigger's name in the calendar instead of {@code TR:},
 * e.g. {@code 💧 BEW Kreis 1}. An emoji may be followed by the invisible variation selector U+FE0F,
 * which phones add to some emojis; it makes no difference when reading.
 */
public enum CalendarSymbol {

	WATER("💧", "Irrigation"), LIGHT("💡", "Light"), WINDOW("🪟", "Shutters and blinds"),
	THERMOMETER("🌡\uFE0F", "Heating (thermometer)"), FIRE("🔥", "Heating (flame)"), CAMERA("📷", "Camera"),
	HOUSE("🏠", "Presence simulation"), PLUG("🔌", "Sockets"), RADIO("📻", "Radio"),
	SNOWFLAKE("❄\uFE0F", "Air conditioning");

	private static final String VARIATION_SELECTOR = "\uFE0F";

	private final String emoji;

	private final String label;

	CalendarSymbol(String emoji, String label) {
		this.emoji = emoji;
		this.label = label;
	}

	/** The symbol as written in the calendar. */
	public String emoji() {
		return emoji;
	}

	/** What it is meant for, shown in the selection. */
	public String label() {
		return label;
	}

	/** The symbol the text starts with. */
	public static Optional<CalendarSymbol> at(String text) {
		for (CalendarSymbol s : values()) {
			if (text.startsWith(s.bare())) {
				return Optional.of(s);
			}
		}
		return Optional.empty();
	}

	/** The text after this symbol, which it must start with. */
	public String after(String text) {
		String rest = text.substring(bare().length());
		return (rest.startsWith(VARIATION_SELECTOR) ? rest.substring(1) : rest).strip();
	}

	/**
	 * The symbol with this name, ignoring upper and lower case; {@code null} for an empty name.
	 *
	 * @throws IllegalArgumentException for an unknown name
	 */
	public static CalendarSymbol parse(String name) {
		if (name == null || name.isBlank()) {
			return null;
		}
		for (CalendarSymbol s : values()) {
			if (s.name().equalsIgnoreCase(name.strip())) {
				return s;
			}
		}
		throw new IllegalArgumentException("Unknown calendar symbol '" + name + "'.");
	}

	private String bare() {
		return emoji.replace(VARIATION_SELECTOR, "");
	}

}
