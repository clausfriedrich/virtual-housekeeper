package de.clausfriedrich.virtualhousekeeper.omada;

/** The Omada controller could not be reached or answered with an error. Its message names no address. */
public class OmadaException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public OmadaException(String message) {
		super(message);
	}

	public OmadaException(String message, Throwable cause) {
		super(message, cause);
	}

}
