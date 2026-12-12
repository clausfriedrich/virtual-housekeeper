package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataDirectoryTest {

	@TempDir
	Path temp;

	@Test
	void createsMissingDirectoryAndLeavesNoTestFile() throws IOException {
		Path dir = temp.resolve("data");
		DataDirectory.checkWritable(dir);
		assertTrue(Files.isDirectory(dir));
		try (var files = Files.list(dir)) {
			assertEquals(0, files.count());
		}
	}

	@Test
	void unusableDirectoryGivesClearMessage() throws IOException {
		Path file = Files.writeString(temp.resolve("not-a-directory"), "x");
		IllegalStateException e = assertThrows(IllegalStateException.class, () -> DataDirectory.checkWritable(file));
		assertTrue(e.getMessage().contains("not writable"), e.getMessage());
		assertTrue(e.getMessage().contains("chown -R 10001"), e.getMessage());
		assertTrue(e.getMessage().contains("FileAlreadyExistsException"), e.getMessage());
	}

	@Test
	void describeNamesTheExceptionType() {
		assertEquals("AccessDeniedException: /data/tls", DataDirectory.describe(new AccessDeniedException("/data/tls")));
		assertEquals("IOException", DataDirectory.describe(new IOException()));
	}

}
