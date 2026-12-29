package de.clausfriedrich.virtualhousekeeper.radio;

/** A speaker is not reachable or refused a command; the message is for the admin and the log. */
public final class SpeakerException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public SpeakerException(String message) {
		super(message);
	}

	public SpeakerException(String message, Throwable cause) {
		super(message, cause);
	}

}
