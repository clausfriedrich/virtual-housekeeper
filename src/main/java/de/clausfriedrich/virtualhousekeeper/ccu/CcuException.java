package de.clausfriedrich.virtualhousekeeper.ccu;

/** The CCU could not be reached or answered with an error. */
public class CcuException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public CcuException(String message) {
		super(message);
	}

	public CcuException(String message, Throwable cause) {
		super(message, cause);
	}

}
