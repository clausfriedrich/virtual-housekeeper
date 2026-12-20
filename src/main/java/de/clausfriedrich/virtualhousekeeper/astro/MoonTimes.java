package de.clausfriedrich.virtualhousekeeper.astro;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * Moon events of one local day. About once a month the moon does not rise or does not set on a day;
 * then that event is empty.
 *
 * @param date     local date the events belong to
 * @param moonrise upper edge of the moon at the horizon, rising
 * @param moonset  upper edge of the moon at the horizon, setting
 * @param phase    phase at the instant asked for
 */
public record MoonTimes(LocalDate date, Optional<ZonedDateTime> moonrise, Optional<ZonedDateTime> moonset,
		MoonPhase phase) {
}
