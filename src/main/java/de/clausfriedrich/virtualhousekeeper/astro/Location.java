package de.clausfriedrich.virtualhousekeeper.astro;

import java.util.Map;
import java.util.Optional;

/**
 * Geographic location for the own sun calculation, read from environment variables:
 * <ul>
 * <li>{@code LOCATION_LATITUDE}: degrees, north positive, -90 to 90</li>
 * <li>{@code LOCATION_LONGITUDE}: degrees, east positive, -180 to 180</li>
 * </ul>
 * Both or neither must be set. A decimal point is expected ({@code 52.52}, not {@code 52,52}).
 *
 * @param latitude  degrees, north positive
 * @param longitude degrees, east positive
 */
public record Location(double latitude, double longitude) {

	public static final String ENV_LATITUDE = "LOCATION_LATITUDE";
	public static final String ENV_LONGITUDE = "LOCATION_LONGITUDE";

	public Location {
		if (!(latitude >= -90 && latitude <= 90)) {
			throw new IllegalArgumentException(ENV_LATITUDE + " must be between -90 and 90.");
		}
		if (!(longitude >= -180 && longitude <= 180)) {
			throw new IllegalArgumentException(ENV_LONGITUDE + " must be between -180 and 180.");
		}
	}

	/**
	 * Reads the location from the given environment variables.
	 *
	 * @return empty if neither variable is set
	 * @throws IllegalArgumentException if only one is set or a value is invalid
	 */
	public static Optional<Location> fromEnvironment(Map<String, String> env) {
		String latitude = env.get(ENV_LATITUDE);
		String longitude = env.get(ENV_LONGITUDE);
		boolean hasLatitude = latitude != null && !latitude.isBlank();
		boolean hasLongitude = longitude != null && !longitude.isBlank();
		if (!hasLatitude && !hasLongitude) {
			return Optional.empty();
		}
		if (!hasLatitude || !hasLongitude) {
			throw new IllegalArgumentException(ENV_LATITUDE + " and " + ENV_LONGITUDE + " must be set together.");
		}
		return Optional.of(new Location(parse(ENV_LATITUDE, latitude), parse(ENV_LONGITUDE, longitude)));
	}

	private static double parse(String name, String value) {
		try {
			return Double.parseDouble(value.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(
					name + " must be a number in degrees with a decimal point, not '" + value.strip() + "'.");
		}
	}

}
