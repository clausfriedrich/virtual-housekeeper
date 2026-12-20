package de.clausfriedrich.virtualhousekeeper.astro;

/**
 * Moon phase at an instant.
 *
 * @param age          difference of the ecliptic longitudes of moon and sun in degrees, 0 to 360: 0 new
 *                     moon, 90 first quarter, 180 full moon, 270 last quarter
 * @param illumination illuminated fraction of the moon's disc, 0 to 1
 */
public record MoonPhase(double age, double illumination) {

	private static final String[] NAMES = { "New moon", "Waxing crescent", "First quarter", "Waxing gibbous",
			"Full moon", "Waning gibbous", "Last quarter", "Waning crescent" };

	private static final String[] SYMBOLS = { "🌑", "🌒", "🌓", "🌔", "🌕", "🌖", "🌗", "🌘" };

	/** One of the eight phases, each 45° wide and centred on its main phase. */
	int index() {
		return (int) Math.floor(((age + 22.5) % 360) / 45);
	}

	/** English name of the phase, e.g. "Waxing gibbous". */
	public String name() {
		return NAMES[index()];
	}

	/** Moon emoji of the phase as seen from the northern hemisphere. */
	public String symbol() {
		return SYMBOLS[index()];
	}

	/** Illuminated fraction in whole percent. */
	public int percent() {
		return (int) Math.round(illumination * 100);
	}

}
