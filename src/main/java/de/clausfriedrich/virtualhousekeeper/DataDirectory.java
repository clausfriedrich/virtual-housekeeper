package de.clausfriedrich.virtualhousekeeper;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Checks at startup that the data directory ({@code DATA_DIR}) can be written, before anything is
 * started. Without this check a folder with wrong owner only shows up later as an error that names
 * nothing but a path, e.g. when the admin interface creates its TLS certificate.
 */
final class DataDirectory {

	/** User ID of the process in the container image, see the Dockerfile. */
	static final int CONTAINER_UID = 10001;

	private DataDirectory() {
	}

	/**
	 * Creates the directory if needed and writes and deletes a test file in it.
	 *
	 * @throws IllegalStateException with a message that says what is wrong and how to fix it
	 */
	static void checkWritable(Path dir) {
		Path absolute = dir.toAbsolutePath();
		try {
			Files.createDirectories(absolute);
			Path probe = Files.createTempFile(absolute, ".write-test-", ".tmp");
			Files.delete(probe);
		}
		catch (AccessDeniedException e) {
			throw new IllegalStateException(notWritable(absolute, e), e);
		}
		catch (FileSystemException e) {
			throw new IllegalStateException(notWritable(absolute, e) + " (" + describe(e) + ")", e);
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot write to the data directory " + absolute + ": " + describe(e), e);
		}
	}

	private static String notWritable(Path dir, FileSystemException e) {
		return "The data directory " + dir + " is not writable for this process (" + describe(e)
				+ "). In the container the process runs as user ID " + CONTAINER_UID
				+ ": give it write access to the folder mounted at " + dir
				+ " on the host, e.g. 'sudo chown -R " + CONTAINER_UID + " <host folder>'.";
	}

	/**
	 * Type and message of an exception. Many I/O exceptions carry only a path as message
	 * (e.g. {@code AccessDeniedException: /data/tls}), so the type is needed to understand them.
	 */
	static String describe(Throwable e) {
		String message = e.getMessage();
		String type = e.getClass().getSimpleName();
		return message == null || message.isBlank() ? type : type + ": " + message;
	}

}
