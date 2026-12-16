package de.clausfriedrich.virtualhousekeeper.http;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Counts wrong tokens per address and locks an address that sent too many within the window (see
 * {@link LockoutConfig}). Only in memory: a restart lifts all locks. A correct token clears the
 * count of its address, but not a lock.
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

	public TokenLockout(LockoutConfig config, Clock clock) {
		this.config = config;
		this.clock = clock;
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
	public synchronized boolean failure(String address) {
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
