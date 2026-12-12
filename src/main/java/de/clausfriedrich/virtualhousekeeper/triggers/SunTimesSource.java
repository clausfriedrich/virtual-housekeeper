package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Optional;

import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.astro.SunCalculator;
import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;

/**
 * Where the scheduler gets sunrise and sunset from. For now the own calculation; the computed astro
 * data points of the CCU-Historian are to come first, with the calculation as fallback.
 */
@FunctionalInterface
public interface SunTimesSource {

	/** Sun events of the local date, or empty if they cannot be determined (no location configured). */
	Optional<SunTimes> sunTimes(LocalDate date);

	/** Own calculation from the location; without a location, every date is empty. */
	static SunTimesSource calculated(Optional<Location> location, ZoneId zone) {
		if (location.isEmpty()) {
			return date -> Optional.empty();
		}
		SunCalculator calculator = new SunCalculator(location.get());
		return date -> Optional.of(calculator.calculate(date, zone));
	}

}
