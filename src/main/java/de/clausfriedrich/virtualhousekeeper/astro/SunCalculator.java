package de.clausfriedrich.virtualhousekeeper.astro;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Own calculation of sunrise, sunset and civil twilight from the location, after the NOAA Solar
 * Calculator (Jean Meeus, "Astronomical Algorithms"). It is the fallback for the computed astro data
 * points of the CCU-Historian, so the presence simulation keeps working when the Historian is not
 * reachable. Accuracy is about one minute between the polar circles.
 */
public class SunCalculator {

	/** Altitude of the sun centre at sunrise and sunset: refraction (34') plus the sun's radius (16'). */
	static final double SUNRISE_ALTITUDE = -0.833;

	/** Altitude of the sun centre at civil dawn and dusk. */
	static final double CIVIL_TWILIGHT_ALTITUDE = -6.0;

	private static final double JULIAN_DAY_UNIX_EPOCH = 2440587.5;

	private static final double JULIAN_DAY_J2000 = 2451545.0;

	/** Iterations per event: each one recomputes the sun position at the previous estimate. */
	private static final int ITERATIONS = 3;

	private final Location location;

	public SunCalculator(Location location) {
		this.location = location;
	}

	/** Sun events of the given local date in the given time zone. */
	public SunTimes calculate(LocalDate date, ZoneId zone) {
		Instant noon = solarNoon(date, zone);
		return new SunTimes(date,
				event(date, zone, noon, CIVIL_TWILIGHT_ALTITUDE, true),
				event(date, zone, noon, SUNRISE_ALTITUDE, true),
				noon.atZone(zone),
				event(date, zone, noon, SUNRISE_ALTITUDE, false),
				event(date, zone, noon, CIVIL_TWILIGHT_ALTITUDE, false));
	}

	/** Solar noon of the local date: starts at local noon and refines with the equation of time. */
	private Instant solarNoon(LocalDate date, ZoneId zone) {
		Instant estimate = date.atTime(12, 0).atZone(zone).toInstant();
		for (int i = 0; i < ITERATIONS; i++) {
			SunPosition sun = SunPosition.at(estimate);
			estimate = utcMidnight(estimate).plus(minutes(720 - 4 * location.longitude() - sun.equationOfTime()));
		}
		return estimate;
	}

	/**
	 * Morning or evening crossing of the given altitude, or empty if the sun stays above or below it.
	 * The event is searched around the solar noon of the date, so it belongs to that local day.
	 */
	private Optional<ZonedDateTime> event(LocalDate date, ZoneId zone, Instant noon, double altitude,
			boolean morning) {
		Instant estimate = noon;
		for (int i = 0; i < ITERATIONS; i++) {
			SunPosition sun = SunPosition.at(estimate);
			Double hourAngle = hourAngle(sun.declination(), altitude);
			if (hourAngle == null) {
				return Optional.empty();
			}
			// Solar noon at the estimate's sun position, then half a day arc before or after it
			Instant sunNoon = noon.plus(minutes(SunPosition.at(noon).equationOfTime() - sun.equationOfTime()));
			estimate = sunNoon.plus(minutes((morning ? -4 : 4) * hourAngle));
		}
		ZonedDateTime result = estimate.atZone(zone);
		return result.toLocalDate().equals(date) ? Optional.of(result) : Optional.empty();
	}

	/** Hour angle in degrees at which the sun reaches the altitude, or {@code null} if it never does. */
	private Double hourAngle(double declination, double altitude) {
		double lat = Math.toRadians(location.latitude());
		double dec = Math.toRadians(declination);
		double cos = (Math.sin(Math.toRadians(altitude)) - Math.sin(lat) * Math.sin(dec))
				/ (Math.cos(lat) * Math.cos(dec));
		if (cos < -1 || cos > 1) {
			return null;
		}
		return Math.toDegrees(Math.acos(cos));
	}

	private static Instant utcMidnight(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
	}

	private static Duration minutes(double minutes) {
		return Duration.ofNanos(Math.round(minutes * 60e9));
	}

	/**
	 * Declination and equation of time at an instant.
	 *
	 * @param declination    degrees
	 * @param equationOfTime minutes, apparent minus mean solar time
	 */
	record SunPosition(double declination, double equationOfTime) {

		static SunPosition at(Instant instant) {
			double julianDay = JULIAN_DAY_UNIX_EPOCH + instant.toEpochMilli() / 86_400_000.0;
			double t = (julianDay - JULIAN_DAY_J2000) / 36525.0;

			double meanLongitude = normalize(280.46646 + t * (36000.76983 + t * 0.0003032));
			double meanAnomaly = 357.52911 + t * (35999.05029 - t * 0.0001537);
			double eccentricity = 0.016708634 - t * (0.000042037 + t * 0.0000001267);
			double m = Math.toRadians(meanAnomaly);
			double centre = Math.sin(m) * (1.914602 - t * (0.004817 + t * 0.000014))
					+ Math.sin(2 * m) * (0.019993 - t * 0.000101)
					+ Math.sin(3 * m) * 0.000289;
			double trueLongitude = meanLongitude + centre;
			double omega = Math.toRadians(125.04 - 1934.136 * t);
			double apparentLongitude = trueLongitude - 0.00569 - 0.00478 * Math.sin(omega);
			double meanObliquity = 23 + (26 + (21.448 - t * (46.815 + t * (0.00059 - t * 0.001813))) / 60) / 60;
			double obliquity = Math.toRadians(meanObliquity + 0.00256 * Math.cos(omega));

			double declination = Math.toDegrees(
					Math.asin(Math.sin(obliquity) * Math.sin(Math.toRadians(apparentLongitude))));

			double y = Math.pow(Math.tan(obliquity / 2), 2);
			double l0 = Math.toRadians(meanLongitude);
			double equationOfTime = 4 * Math.toDegrees(y * Math.sin(2 * l0)
					- 2 * eccentricity * Math.sin(m)
					+ 4 * eccentricity * y * Math.sin(m) * Math.cos(2 * l0)
					- 0.5 * y * y * Math.sin(4 * l0)
					- 1.25 * eccentricity * eccentricity * Math.sin(2 * m));
			return new SunPosition(declination, equationOfTime);
		}

		private static double normalize(double degrees) {
			double result = degrees % 360;
			return result < 0 ? result + 360 : result;
		}

	}

}
