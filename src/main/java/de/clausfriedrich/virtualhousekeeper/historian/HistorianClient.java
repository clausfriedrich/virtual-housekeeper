package de.clausfriedrich.virtualhousekeeper.historian;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Reads statistics from the CCU-Historian. */
public interface HistorianClient extends AutoCloseable {

	/** Minimum, maximum and mean of a data point over a period. */
	record Statistics(BigDecimal min, BigDecimal max, BigDecimal mean) {
	}

	/**
	 * Statistics of the data points over the last {@code hours} up to now. Data points without
	 * values in the period are missing from the answer.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	Map<Long, Statistics> statistics(List<Long> ids, int hours);

	@Override
	void close();

}
