package de.clausfriedrich.virtualhousekeeper.contacts;

/** The contacts cannot be read; the message says why and can be shown as it is. */
public class ContactsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public ContactsException(String message) {
		super(message);
	}

	public ContactsException(String message, Throwable cause) {
		super(message, cause);
	}

}
