package de.clausfriedrich.virtualhousekeeper.presence;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Whether somebody is at home, from motion sensors and outer doors. Pure logic without threads or
 * clock; all state can be stored and brought back. Not thread-safe.
 * <ul>
 * <li>Motion proves that somebody is there. No motion proves nothing, so the state stays.</li>
 * <li>When an outer door opened and closed again it is checked anew: motion after that means somebody
 * is there; if it stays quiet for the quiet time, nobody is. Until then the old state stays.</li>
 * <li>A motion sensor stays on for minutes after a motion; only a new message counts.</li>
 * <li>The sensors send at most one message in {@link #REPEAT}. A message exactly at the end of that
 * pause can stem from a motion during it, i.e. of somebody who was just leaving. After a door closed it
 * therefore does not count yet; whoever is still there causes the next one.</li>
 * </ul>
 */
final class DoorMotionLogic {

	/** Pause between two messages of a motion sensor (240 s in the archive), with a little room. */
	static final Duration REPEAT = Duration.ofSeconds(241);

	/** A message of a sensor; {@code on} is motion or an open door. */
	record Message(PresenceSettings.Sensor sensor, boolean door, Instant time, boolean on) {
	}

	/** {@code null}: not known yet. */
	Boolean somebody;

	String reason;

	final Set<Long> openDoors = new LinkedHashSet<>();

	/** When an outer door last closed after it had been open, and which. */
	Instant lastClosed;

	String lastDoor;

	/** Whether the quiet time after {@link #lastClosed} runs. */
	boolean checking;

	/** Last motion message per sensor. */
	final Map<Long, Instant> lastMotion = new LinkedHashMap<>();

	/** Last message of any kind per sensor; what is newer has not been handled yet. */
	final Map<Long, Instant> handled = new LinkedHashMap<>();

	void clear() {
		somebody = null;
		reason = null;
		openDoors.clear();
		lastClosed = null;
		lastDoor = null;
		checking = false;
		lastMotion.clear();
		handled.clear();
	}

	/** Handles a message; call it in the order of time. */
	void message(Message m, Duration quiet) {
		long id = m.sensor().id();
		Instant before = handled.get(id);
		if (before != null && !m.time().isAfter(before)) {
			return;
		}
		advance(m.time(), quiet);
		handled.put(id, m.time());
		if (m.door()) {
			door(m);
		}
		else if (m.on()) {
			motion(m);
		}
	}

	private void door(Message m) {
		long id = m.sensor().id();
		if (m.on()) {
			openDoors.add(id);
			checking = false;
			return;
		}
		if (!openDoors.remove(id)) {
			return;
		}
		if (lastClosed == null || m.time().isAfter(lastClosed)) {
			lastClosed = m.time();
			lastDoor = m.sensor().name();
		}
		// A message that arrives late: there was motion after the door already.
		checking = lastMotion.values().stream().noneMatch(t -> t.isAfter(lastClosed));
	}

	private void motion(Message m) {
		Instant previous = lastMotion.put(m.sensor().id(), m.time());
		if (lastClosed != null && (checking || Boolean.FALSE.equals(somebody))) {
			boolean beforeClosing = !m.time().isAfter(lastClosed);
			boolean maybeBeforeClosing = previous != null && !previous.isAfter(lastClosed)
					&& !m.time().isAfter(previous.plus(REPEAT));
			if (beforeClosing || maybeBeforeClosing) {
				return;
			}
		}
		checking = false;
		somebody = true;
		reason = "motion '" + m.sensor().name() + "'";
	}

	/** Ends the quiet time if it is over; call it only when all messages up to {@code now} are handled. */
	void advance(Instant now, Duration quiet) {
		if (checking && !now.isBefore(lastClosed.plus(quiet))) {
			checking = false;
			somebody = false;
			reason = "no motion for " + quiet.toMinutes() + " min after door '" + lastDoor + "' closed";
		}
	}

}
