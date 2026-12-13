package de.clausfriedrich.virtualhousekeeper.variables;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One hold rule for all sources that switch a variable on for a while (triggers, calendar triggers,
 * cameras): a variable falls back to its end value only when no source holds it any more.
 * <p>
 * A source calls {@link #hold} when it sets its value and {@link #release} when its time is over;
 * only if {@code release} answers {@code true} does it set the end value. A manual change (admin,
 * CCU, AI) is not a holder: a source that starts or ends still sets its value ("a calendar always
 * overrides a manual start"). Kept in memory only; after a restart the sources hold again.
 * Thread-safe.
 */
public final class VariableHolds {

	private final Map<String, Set<String>> holders = new LinkedHashMap<>();

	/** The holder (e.g. {@code trigger 'Wohnen'}) holds the variable. */
	public synchronized void hold(String variable, String holder) {
		holders.computeIfAbsent(variable, k -> new LinkedHashSet<>()).add(holder);
	}

	/**
	 * The holder lets the variable go.
	 *
	 * @return {@code true} if no other source holds it, i.e. the caller may set the end value
	 */
	public synchronized boolean release(String variable, String holder) {
		Set<String> set = holders.get(variable);
		if (set == null) {
			return true;
		}
		set.remove(holder);
		if (set.isEmpty()) {
			holders.remove(variable);
			return true;
		}
		return false;
	}

	public synchronized boolean isHeld(String variable) {
		return holders.containsKey(variable);
	}

	/** Who holds the variable right now, in the order they started. */
	public synchronized List<String> holders(String variable) {
		return List.copyOf(holders.getOrDefault(variable, Set.of()));
	}

	/** All held variables with their holders, for the admin pages. */
	public synchronized Map<String, List<String>> all() {
		Map<String, List<String>> result = new LinkedHashMap<>();
		holders.forEach((k, v) -> result.put(k, List.copyOf(v)));
		return result;
	}

}
