package de.clausfriedrich.virtualhousekeeper.http;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;

/**
 * Counts wrong tokens per address and locks an address that sent too many within the window (see
 * {@link LockoutConfig}). Only in memory: a restart lifts all locks. A correct token clears the
 * count of its address, but not a lock. Each wrong token ({@code mcp_token_rejected}) and each
 * lock ({@code mcp_locked}) is written to the event log (group admin) with the address.
 */
public final class TokenLockout {

	/** Upper bound of tracked addresses; beyond it the quietest are forgotten. */
	static final int MAX_ADDRESSES = 10_000;

	private static final class State {

		final Deque<Instant> failures = new ArrayDeque<>();

		Instant lockedUntil;

	}

	private final LockoutConfig config;

	private final Clock clock;

	private final Map<String, State> states = new HashMap<>();

	private final EventLog events;

	/** Without event log. */
	public TokenLockout(LockoutConfig config, Clock clock) {
		this(config, clock, EventLog.discarding());
	}

	public TokenLockout(LockoutConfig config, Clock clock, EventLog events) {
		this.config = config;
		this.clock = clock;
		this.events = events;
	}

	/** How long the address stays locked, {@code null} if it is not locked. */
	public synchronized Duration lockedFor(String address) {
		State s = states.get(address);
		if (s == null || s.lockedUntil == null) {
			return null;
		}
		Instant now = clock.instant();
		if (!now.isBefore(s.lockedUntil)) {
			states.remove(address);
			return null;
		}
		return Duration.between(now, s.lockedUntil);
	}

	/**
	 * Notes a wrong token.
	 *
	 * @return {@code true} if this failure locked the address
	 */
	public boolean failure(String address) {
		int[] count = new int[1];
		boolean locked = count(address, count);
		if (count[0] == 0) {
			return false;
		}
		events.write(Event.of(EventGroup.ADMIN, "mcp_token_rejected")
			.withBy("mcp")
			.withNote(address + ", wrong or missing token " + count[0] + " of " + config.failures() + " in "
					+ config.window().toMinutes() + " min"));
		if (locked) {
			events.write(Event.of(EventGroup.ADMIN, "mcp_locked")
				.withBy("mcp")
				.withNote(address + " locked for " + config.lock().toMinutes() + " min after " + config.failures()
						+ " wrong tokens"));
		}
		return locked;
	}

	private synchronized boolean count(String address, int[] count) {
		Instant now = clock.instant();
		State s = states.get(address);
		if (s == null) {
			if (states.size() >= MAX_ADDRESSES) {
				forgetQuiet(now);
			}
			s = new State();
			states.put(address, s);
		}
		if (s.lockedUntil != null && now.isBefore(s.lockedUntil)) {
			return false;
		}
		s.lockedUntil = null;
		Instant start = now.minus(config.window());
		while (!s.failures.isEmpty() && !s.failures.peekFirst().isAfter(start)) {
			s.failures.removeFirst();
		}
		s.failures.addLast(now);
		count[0] = s.failures.size();
		if (s.failures.size() >= config.failures()) {
			s.failures.clear();
			s.lockedUntil = now.plus(config.lock());
			return true;
		}
		return false;
	}

	/** A correct token: the failures of the address no longer count. */
	public synchronized void success(String address) {
		State s = states.get(address);
		if (s != null && s.lockedUntil == null) {
			states.remove(address);
		}
	}

	/** Drops addresses without a lock and without failures in the window, else the oldest entry. */
	private void forgetQuiet(Instant now) {
		Instant start = now.minus(config.window());
		Iterator<Map.Entry<String, State>> it = states.entrySet().iterator();
		while (it.hasNext()) {
			State s = it.next().getValue();
			boolean locked = s.lockedUntil != null && now.isBefore(s.lockedUntil);
			boolean recent = !s.failures.isEmpty() && s.failures.peekLast().isAfter(start);
			if (!locked && !recent) {
				it.remove();
			}
		}
		if (states.size() >= MAX_ADDRESSES) {
			states.remove(states.keySet().iterator().next());
		}
	}

	synchronized int tracked() {
		return states.size();
	}

}
