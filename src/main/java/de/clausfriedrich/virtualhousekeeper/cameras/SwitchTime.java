package de.clausfriedrich.virtualhousekeeper.cameras;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;

/** When a detection may set the variable of an assignment. */
public enum SwitchTime {

	/** At any time. */
	ALWAYS("Always"),

	/** From sunset to sunrise. */
	DARK("Only in the dark"),

	/** From sunrise to sunset. */
	DAYLIGHT("Only in daylight");

	private final String label;

	SwitchTime(String label) {
		this.label = label;
	}

	/** Name on the admin page. */
	public String label() {
		return label;
	}

	/**
	 * Whether a detection at {@code time} may switch; empty if sunrise and sunset of that day are
	 * unknown (no location configured, or the sun does not rise or set).
	 */
	Optional<Boolean> allows(Instant time, ZoneId zone, SunTimesSource sun) {
		if (this == ALWAYS) {
			return Optional.of(true);
		}
		ZonedDateTime local = time.atZone(zone);
		SunTimes times = sun.sunTimes(local.toLocalDate()).orElse(null);
		if (times == null || times.sunrise().isEmpty() || times.sunset().isEmpty()) {
			return Optional.empty();
		}
		boolean daylight = !local.isBefore(times.sunrise().get()) && local.isBefore(times.sunset().get());
		return Optional.of(daylight == (this == DAYLIGHT));
	}

}
