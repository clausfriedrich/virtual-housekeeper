package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.sqlite.util.LibraryLoaderUtil;

/**
 * Unpacks the native library of SQLite for this platform into a directory. Called while the container
 * image is built; {@code -Dorg.sqlite.lib.path} then points there.
 */
public final class SqliteLibrary {

	private SqliteLibrary() {
	}

	/** @param args the directory */
	public static void main(String[] args) throws IOException {
		Path directory = Files.createDirectories(Path.of(args[0]));
		String name = LibraryLoaderUtil.getNativeLibName();
		String resource = LibraryLoaderUtil.getNativeLibResourcePath() + "/" + name;
		try (InputStream in = SqliteLibrary.class.getResourceAsStream(resource)) {
			if (in == null) {
				throw new IOException("sqlite-jdbc has no library for this platform: " + resource);
			}
			Files.copy(in, directory.resolve(name));
		}
	}

}
