package de.clausfriedrich.virtualhousekeeper.historian;

import java.math.BigDecimal;
import java.time.Instant;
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

	/**
	 * One interval of a course. Statistics ({@link #series}) fill minimum, maximum, mean and the
	 * last value; meter readings ({@link #counterDeltas}) fill only the increase.
	 *
	 * @param count number of archived values in the interval; 0 = no values (all others {@code null})
	 */
	record Bucket(Instant begin, Instant end, long count, BigDecimal min, BigDecimal max, BigDecimal mean,
			BigDecimal last, BigDecimal delta) {
	}

	/**
	 * Statistics per interval ({@code get_statistics} with {@code interval}) from {@code begin} up to
	 * now. Data points without values in the period may be missing from the answer.
	 *
	 * @param interval e.g. {@code "1h"}
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default Map<Long, List<Bucket>> series(List<Long> ids, Instant begin, String interval) {
		throw new UnsupportedOperationException();
	}

	/**
	 * Increase of meter readings per interval ({@code get_counter_delta}, handles overflows and
	 * resets) from {@code begin} up to now.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default Map<Long, List<Bucket>> counterDeltas(List<Long> ids, Instant begin, String interval) {
		throw new UnsupportedOperationException();
	}

	@Override
	void close();

}
