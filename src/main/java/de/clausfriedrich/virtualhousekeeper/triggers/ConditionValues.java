package de.clausfriedrich.virtualhousekeeper.triggers;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Where the values of historian conditions come from (weather conditions: {@link Weather}). An empty answer means "not known right now":
 * the condition then counts as fulfilled, so that the trigger runs as planned.
 */
@FunctionalInterface
public interface ConditionValues {

	/** Nothing known: every historian condition counts as fulfilled. */
	ConditionValues NONE = (id, statistic, hours) -> Optional.empty();

	Optional<BigDecimal> statistic(long historianId, Condition.Statistic statistic, int hours);

	/**
	 * Where the values of weather conditions come from. An empty answer means "not known right now"
	 * (no location, Open-Meteo not reachable, values too old): the condition then counts as fulfilled.
	 */
	@FunctionalInterface
	interface Weather {

		/** Nothing known: every weather condition counts as fulfilled. */
		Weather NONE = value -> Optional.empty();

		Optional<BigDecimal> value(Condition.Weather value);

	}

}
