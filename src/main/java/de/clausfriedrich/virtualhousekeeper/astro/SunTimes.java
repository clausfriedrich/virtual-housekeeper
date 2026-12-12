package de.clausfriedrich.virtualhousekeeper.astro;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Sun events of one local day. An event is empty when the sun does not cross its altitude on that day,
 * e.g. no sunrise during the polar night.
 *
 * @param date       local date the events belong to
 * @param civilDawn  morning, sun centre 6° below the horizon
 * @param sunrise    morning, upper edge of the sun at the horizon (with refraction)
 * @param solarNoon  sun at its highest point
 * @param sunset     evening, upper edge of the sun at the horizon (with refraction)
 * @param civilDusk  evening, sun centre 6° below the horizon
 */
public record SunTimes(LocalDate date, Optional<ZonedDateTime> civilDawn, Optional<ZonedDateTime> sunrise,
		ZonedDateTime solarNoon, Optional<ZonedDateTime> sunset, Optional<ZonedDateTime> civilDusk) {
}
