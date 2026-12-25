package de.clausfriedrich.virtualhousekeeper.triggers;

/**
 * The sign at the end of a trigger entry's title that shows what became of it, e.g.
 * {@code 💧 BEW Kreis 1 ✅}. It is no part of the trigger's name.
 */
public enum CalendarMark {

	/** Not played yet, or running: no sign. */
	NONE(""),

	/** The trigger ran, to the planned end or shorter. */
	RAN("✅"),

	/** The trigger did not start. */
	SKIPPED("⏭\uFE0F");

	private static final String VARIATION_SELECTOR = "\uFE0F";

	private final String sign;

	CalendarMark(String sign) {
		this.sign = sign;
	}

	/** The title with this sign instead of the one it has. */
	public String on(String title) {
		String plain = strip(title);
		return this == NONE ? plain : plain + " " + sign;
	}

	/** Whether the title ends with this sign. */
	public boolean marks(String title) {
		return this != NONE && bare(title.strip()).endsWith(bare(sign));
	}

	/** The title without signs at its end. */
	public static String strip(String title) {
		String result = title.strip();
		boolean found = true;
		while (found) {
			found = false;
			for (CalendarMark mark : values()) {
				if (mark.marks(result)) {
					String text = bare(result);
					result = text.substring(0, text.length() - bare(mark.sign).length()).strip();
					found = true;
				}
			}
		}
		return result;
	}

	/** The text without a variation selector (U+FE0F) at its end; phones add or drop it. */
	private static String bare(String text) {
		return text.endsWith(VARIATION_SELECTOR) ? text.substring(0, text.length() - 1) : text;
	}

}
