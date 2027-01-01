package de.clausfriedrich.virtualhousekeeper.cameras;

/** Where the still pictures of the cameras come from. */
interface PictureSource {

	/**
	 * How a camera is reached.
	 *
	 * @param https       whether HTTPS is used, otherwise plain HTTP
	 * @param fingerprint SHA-256 of the certificate the camera must show; only with HTTPS
	 */
	record Access(String ip, boolean https, String fingerprint) {
	}

	/** No picture; the message is for the admin and holds neither the password nor the session token. */
	class PictureException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		PictureException(String message) {
			super(message);
		}

	}

	/**
	 * The current picture as JPEG.
	 *
	 * @param large the full resolution instead of the small one
	 * @throws PictureException if there is none
	 */
	byte[] picture(Access access, boolean large);

	/**
	 * Fingerprint of the certificate the camera shows right now. Nothing secret is sent.
	 *
	 * @throws PictureException if there is none
	 */
	String fingerprint(String ip);

	/** Ends the sessions at the cameras. */
	default void close() {
	}

}
