package de.clausfriedrich.virtualhousekeeper.calendar;

/** The calendar cannot be read or written; the message is meant for the admin. */
public class CalendarException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public CalendarException(String message) {
		super(message);
	}

	public CalendarException(String message, Throwable cause) {
		super(message, cause);
	}

}
