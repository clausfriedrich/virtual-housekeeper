package de.clausfriedrich.virtualhousekeeper.climate;

import java.time.Duration;

/** Sensibo could not be reached or answered with an error. */
public class SensiboException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final transient Duration retryAfter;

	public SensiboException(String message) {
		this(message, null, null);
	}

	/** @param retryAfter how long Sensibo asks to wait, {@code null} if it does not say */
	public SensiboException(String message, Duration retryAfter, Throwable cause) {
		super(message, cause);
		this.retryAfter = retryAfter;
	}

	public Duration retryAfter() {
		return retryAfter;
	}

}
