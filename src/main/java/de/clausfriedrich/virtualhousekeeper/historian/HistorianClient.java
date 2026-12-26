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
	 * Increase of meter readings over the last {@code hours} up to now ({@code get_counter_delta},
	 * handles overflows and resets). If the archive begins later, it is the increase since then.
	 * Data points without values in the period are missing from the answer.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default Map<Long, BigDecimal> counterDelta(List<Long> ids, int hours) {
		throw new UnsupportedOperationException();
	}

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

	/**
	 * A data point of the CCU-Historian, for choosing one in a form.
	 *
	 * @param id          Historian id; negative for values the Historian's MCP server computes
	 * @param iseName     e.g. {@code BidCos-RF.IEQ0207266:1.TEMPERATURE}
	 * @param displayName name from the CCU, may be {@code null}
	 * @param room        room(s), may be {@code null}
	 * @param function    function(s), may be {@code null}
	 * @param unit        may be {@code null}
	 * @param type        e.g. {@code FLOAT}, may be {@code null}
	 */
	record DataPoint(long id, String iseName, String displayName, String room, String function, String unit,
			String type) {
	}

	/**
	 * All data points of the CCU-Historian ({@code search_datapoints}).
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default List<DataPoint> dataPoints() {
		throw new UnsupportedOperationException();
	}

	/**
	 * One archived value.
	 *
	 * @param state status of the CCU-Historian; the two lowest bits are the quality (0 = bad, 2 = good),
	 *              e.g. 2, or 10 for the first value after an interruption
	 */
	record Sample(Instant time, BigDecimal value, int state) {

		public boolean good() {
			return (state & 3) == 2;
		}

	}

	/**
	 * The archived values of a data point from {@code begin} up to now, oldest first, at most
	 * {@code limit} ({@code get_timeseries}); empty if there are none.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default List<Sample> timeseries(long id, Instant begin, int limit) {
		throw new UnsupportedOperationException();
	}

	/** A data point with its latest archived value; time and value are {@code null} without one. */
	record LatestValue(DataPoint dataPoint, Instant time, BigDecimal value) {
	}

	/**
	 * The data points of motion sensors ({@code MOTION}), presence sensors
	 * ({@code PRESENCE_DETECTION_STATE}) and contacts or switches ({@code STATE}) of devices, without
	 * system variables.
	 *
	 * @throws RuntimeException if the CCU-Historian cannot be reached or answers with an error
	 */
	default List<LatestValue> presenceSensors() {
		throw new UnsupportedOperationException();
	}

	@Override
	void close();

}
