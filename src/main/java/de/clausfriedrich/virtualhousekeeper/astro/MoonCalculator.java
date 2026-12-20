package de.clausfriedrich.virtualhousekeeper.astro;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Own calculation of moonrise, moonset and the moon phase from the location. The moon position follows
 * the low-precision series of Montenbruck and Pfleger ("Astronomy on the Personal Computer", MiniMoon),
 * accurate to a few arc minutes; rise and set are accurate to about two minutes.
 */
public class MoonCalculator {

	/**
	 * Geocentric altitude of the moon centre at rise and set: horizontal parallax (about 57') minus
	 * refraction (34') and the moon's radius (15.5'), as used by Montenbruck and Pfleger.
	 */
	static final double RISE_ALTITUDE = 0.133;

	private static final double JULIAN_DAY_UNIX_EPOCH = 2440587.5;

	private static final double JULIAN_DAY_J2000 = 2451545.0;

	private static final double ARC_SECONDS_PER_RADIAN = 206264.8062;

	/** Obliquity of the ecliptic at J2000 in radians; its change is far below the accuracy here. */
	private static final double OBLIQUITY = Math.toRadians(23.43929111);

	/** Steps through the day in which a crossing of the rise altitude is searched. */
	private static final Duration STEP = Duration.ofMinutes(10);

	private final Location location;

	public MoonCalculator(Location location) {
		this.location = location;
	}

	/** Moonrise and moonset of the given local date and the phase at the given instant. */
	public MoonTimes calculate(LocalDate date, ZoneId zone, Instant phaseAt) {
		Instant start = date.atStartOfDay(zone).toInstant();
		Instant end = date.plusDays(1).atStartOfDay(zone).toInstant();
		Optional<ZonedDateTime> rise = Optional.empty();
		Optional<ZonedDateTime> set = Optional.empty();
		Instant previous = start;
		double previousAltitude = altitude(start);
		while (previous.isBefore(end)) {
			Instant next = previous.plus(STEP);
			if (next.isAfter(end)) {
				next = end;
			}
			double nextAltitude = altitude(next);
			if (previousAltitude < 0 && nextAltitude >= 0 && rise.isEmpty()) {
				rise = Optional.of(crossing(previous, next, true).atZone(zone));
			}
			else if (previousAltitude >= 0 && nextAltitude < 0 && set.isEmpty()) {
				set = Optional.of(crossing(previous, next, false).atZone(zone));
			}
			previous = next;
			previousAltitude = nextAltitude;
		}
		return new MoonTimes(date, rise, set, phase(phaseAt));
	}

	/** Moon phase at the instant. */
	public static MoonPhase phase(Instant instant) {
		double t = centuries(instant);
		Ecliptic moon = Ecliptic.moon(t);
		double sunLongitude = sunLongitude(t);
		double elongation = Math.acos(Math.cos(moon.latitude()) * Math.cos(moon.longitude() - sunLongitude));
		double age = normalize(Math.toDegrees(moon.longitude() - sunLongitude));
		return new MoonPhase(age, (1 - Math.cos(elongation)) / 2);
	}

	/** Bisects between two instants whose altitudes lie on both sides of the rise altitude. */
	private Instant crossing(Instant below, Instant above, boolean rising) {
		Instant low = below;
		Instant high = above;
		while (Duration.between(low, high).toSeconds() > 1) {
			Instant middle = low.plus(Duration.between(low, high).dividedBy(2));
			boolean up = altitude(middle) >= 0;
			if (up == rising) {
				high = middle;
			}
			else {
				low = middle;
			}
		}
		return low.plus(Duration.between(low, high).dividedBy(2));
	}

	/** Altitude of the moon centre above the rise altitude, in degrees (positive means risen). */
	private double altitude(Instant instant) {
		double t = centuries(instant);
		Ecliptic moon = Ecliptic.moon(t);
		// Ecliptic to equatorial coordinates
		double x = Math.cos(moon.latitude()) * Math.cos(moon.longitude());
		double y = Math.cos(OBLIQUITY) * Math.cos(moon.latitude()) * Math.sin(moon.longitude())
				- Math.sin(OBLIQUITY) * Math.sin(moon.latitude());
		double z = Math.sin(OBLIQUITY) * Math.cos(moon.latitude()) * Math.sin(moon.longitude())
				+ Math.cos(OBLIQUITY) * Math.sin(moon.latitude());
		double rightAscension = Math.atan2(y, x);
		double declination = Math.asin(z);
		double hourAngle = Math.toRadians(siderealTime(instant) + location.longitude()) - rightAscension;
		double lat = Math.toRadians(location.latitude());
		double sinAltitude = Math.sin(lat) * Math.sin(declination)
				+ Math.cos(lat) * Math.cos(declination) * Math.cos(hourAngle);
		return Math.toDegrees(Math.asin(sinAltitude)) - RISE_ALTITUDE;
	}

	/** Greenwich mean sidereal time in degrees. */
	private static double siderealTime(Instant instant) {
		double days = julianDay(instant) - JULIAN_DAY_J2000;
		double t = days / 36525;
		return normalize(280.46061837 + 360.98564736629 * days + t * t * (0.000387933 - t / 38710000));
	}

	/** Apparent ecliptic longitude of the sun in radians (low precision, about 0.01°). */
	private static double sunLongitude(double t) {
		double meanAnomaly = Math.toRadians(357.52911 + 35999.05029 * t);
		double meanLongitude = 280.46646 + 36000.76983 * t;
		return Math.toRadians(meanLongitude + 1.914602 * Math.sin(meanAnomaly)
				+ 0.019993 * Math.sin(2 * meanAnomaly));
	}

	private static double julianDay(Instant instant) {
		return JULIAN_DAY_UNIX_EPOCH + instant.toEpochMilli() / 86_400_000.0;
	}

	private static double centuries(Instant instant) {
		return (julianDay(instant) - JULIAN_DAY_J2000) / 36525;
	}

	private static double normalize(double degrees) {
		double result = degrees % 360;
		return result < 0 ? result + 360 : result;
	}

	private static double frac(double value) {
		return value - Math.floor(value);
	}

	/**
	 * Geocentric ecliptic position of the moon.
	 *
	 * @param longitude radians
	 * @param latitude  radians
	 */
	record Ecliptic(double longitude, double latitude) {

		/** MiniMoon of Montenbruck and Pfleger; {@code t} in Julian centuries since J2000. */
		static Ecliptic moon(double t) {
			double l0 = frac(0.606433 + 1336.855225 * t);
			double l = 2 * Math.PI * frac(0.374897 + 1325.552410 * t);
			double ls = 2 * Math.PI * frac(0.993133 + 99.997361 * t);
			double d = 2 * Math.PI * frac(0.827361 + 1236.853086 * t);
			double f = 2 * Math.PI * frac(0.259086 + 1342.227825 * t);
			double dl = 22640 * Math.sin(l) - 4586 * Math.sin(l - 2 * d) + 2370 * Math.sin(2 * d)
					+ 769 * Math.sin(2 * l) - 668 * Math.sin(ls) - 412 * Math.sin(2 * f)
					- 212 * Math.sin(2 * l - 2 * d) - 206 * Math.sin(l + ls - 2 * d) + 192 * Math.sin(l + 2 * d)
					- 165 * Math.sin(ls - 2 * d) - 125 * Math.sin(d) - 110 * Math.sin(l + ls)
					+ 148 * Math.sin(l - ls) - 55 * Math.sin(2 * f - 2 * d);
			double s = f + (dl + 412 * Math.sin(2 * f) + 541 * Math.sin(ls)) / ARC_SECONDS_PER_RADIAN;
			double h = f - 2 * d;
			double n = -526 * Math.sin(h) + 44 * Math.sin(l + h) - 31 * Math.sin(-l + h) - 23 * Math.sin(ls + h)
					+ 11 * Math.sin(-ls + h) - 25 * Math.sin(-2 * l + f) + 21 * Math.sin(-l + f);
			double longitude = 2 * Math.PI * frac(l0 + dl / 1296e3);
			double latitude = (18520 * Math.sin(s) + n) / ARC_SECONDS_PER_RADIAN;
			return new Ecliptic(longitude, latitude);
		}

	}

}
