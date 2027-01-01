package de.clausfriedrich.virtualhousekeeper.phone;

import java.time.Instant;

/** Sends short messages to the phone. */
@FunctionalInterface
public interface PhoneMessages {

	/** Sends nothing. */
	PhoneMessages NONE = (time, text) -> {
	};

	/**
	 * Hands a message over for sending. Returns at once and never throws, so that whoever reports
	 * something is not held up by an unreachable service.
	 *
	 * @param time when the reported event happened
	 */
	void send(Instant time, String text);

	/**
	 * The same with a picture. If it cannot be attached, the text is sent without it.
	 *
	 * @param jpeg {@code null} for none
	 */
	default void send(Instant time, String text, byte[] jpeg) {
		send(time, text);
	}

}
