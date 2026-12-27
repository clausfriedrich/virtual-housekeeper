package de.clausfriedrich.virtualhousekeeper.cameras;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hold times of the active camera assignments. Pure logic without threads or clock: the
 * caller passes the time, so tests need no real waiting. Not thread-safe; the pipeline uses it from
 * one thread only.
 */
final class HoldTimers {

	/** An assignment: a camera, a category and the variable they set. */
	record Key(String camera, CameraCategory category, String variable) {

		/** Without the variable: holds are kept per variable, so this names the source. */
		@Override
		public String toString() {
			return camera + "/" + category;
		}

	}

	/** An active assignment and when it ends without a further event. */
	record Active(Key key, Instant until) {
	}

	private final Map<Key, Instant> deadlines = new LinkedHashMap<>();

	/**
	 * An event: the assignment becomes active, or its hold time starts again.
	 *
	 * @return {@code true} if the assignment was not active before
	 */
	boolean event(Key key, Instant now, Duration hold) {
		return deadlines.put(key, now.plus(hold)) == null;
	}

	/** Ends and returns all assignments whose hold time is over at {@code now}. */
	List<Key> expire(Instant now) {
		List<Key> ended = new ArrayList<>();
		for (Iterator<Map.Entry<Key, Instant>> it = deadlines.entrySet().iterator(); it.hasNext();) {
			Map.Entry<Key, Instant> e = it.next();
			if (!e.getValue().isAfter(now)) {
				ended.add(e.getKey());
				it.remove();
			}
		}
		return ended;
	}

	/** Ends an assignment at once, e.g. when it was removed from the settings. */
	boolean remove(Key key) {
		return deadlines.remove(key) != null;
	}

	boolean isActive(Key key) {
		return deadlines.containsKey(key);
	}

	List<Active> active() {
		List<Active> result = new ArrayList<>();
		deadlines.forEach((key, until) -> result.add(new Active(key, until)));
		return result;
	}

}
