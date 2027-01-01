package de.clausfriedrich.virtualhousekeeper.weather;

/**
 * The values Open-Meteo forecasts per hour. What Open-Meteo gives for the hour before a time (sums,
 * means, maxima) is stored by the start of that hour; temperature and wind are the values at the
 * full hour.
 */
public enum HourlyValue {

	/** Rain, showers and snow of the hour. */
	PRECIPITATION("precipitation", "rain", "mm", true, true),
	/** Probability of more than 0.1 mm in the hour. */
	PRECIPITATION_PROBABILITY("precipitation_probability", "rain probability", "%", true, false),
	/** Temperature 2 m above ground at the full hour. */
	TEMPERATURE("temperature_2m", "temperature", "°C", false, false),
	/** Wind speed 10 m above ground at the full hour. */
	WIND("wind_speed_10m", "wind", "km/h", false, false),
	/** Highest gusts 10 m above ground in the hour. */
	GUSTS("wind_gusts_10m", "gusts", "km/h", true, false),
	/** Mean solar radiation on a horizontal surface in the hour. */
	RADIATION("shortwave_radiation", "solar radiation", "W/m²", true, false),
	/**
	 * Reference evapotranspiration (ET₀, FAO-56) of a well watered lawn in the hour. It is the value
	 * used to estimate irrigation; Open-Meteo's {@code evapotranspiration} depends on its modelled
	 * soil water instead and does not know the irrigation of the garden.
	 */
	EVAPOTRANSPIRATION("et0_fao_evapotranspiration", "evapotranspiration", "mm", true, true);

	private final String id;

	private final String label;

	private final String unit;

	private final boolean precedingHour;

	private final boolean summed;

	HourlyValue(String id, String label, String unit, boolean precedingHour, boolean summed) {
		this.id = id;
		this.label = label;
		this.unit = unit;
		this.precedingHour = precedingHour;
		this.summed = summed;
	}

	/** Name of the variable at Open-Meteo, also used in {@code trends.json}. */
	public String id() {
		return id;
	}

	/** For the pages, e.g. "rain probability". */
	public String label() {
		return label;
	}

	public String unit() {
		return unit;
	}

	/** Whether Open-Meteo's value at a time belongs to the hour before it. */
	boolean precedingHour() {
		return precedingHour;
	}

	/** Whether several hours add up (millimetres); the others have a mean, minimum and maximum. */
	public boolean summed() {
		return summed;
	}

	public static HourlyValue of(String id) {
		for (HourlyValue v : values()) {
			if (v.id.equals(id)) {
				return v;
			}
		}
		throw new IllegalArgumentException("Unknown forecast '" + id + "'.");
	}

}
