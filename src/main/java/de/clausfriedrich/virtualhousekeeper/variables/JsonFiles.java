package de.clausfriedrich.virtualhousekeeper.variables;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Reading and atomic writing of the JSON files in the data directory (Jackson 3 from the MCP SDK). */
public final class JsonFiles {

	static final JsonMapper JSON = JsonMapper.builder().build();

	private JsonFiles() {
	}

	/**
	 * Reads a JSON object, or returns {@code null} if the file does not exist.
	 *
	 * @throws IllegalStateException if the file exists but cannot be read or is not a JSON object;
	 *                               the file is then left untouched
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Object> read(Path file) {
		if (!Files.exists(file)) {
			return null;
		}
		try {
			Object parsed = JSON.readValue(Files.readString(file, StandardCharsets.UTF_8), Object.class);
			if (!(parsed instanceof Map)) {
				throw new IllegalStateException(file + " does not contain a JSON object.");
			}
			return (Map<String, Object>) parsed;
		}
		catch (IOException e) {
			throw new IllegalStateException("Cannot read " + file + ": " + e.getMessage(), e);
		}
		catch (JacksonException e) {
			throw new IllegalStateException(file + " is not valid JSON: " + e.getOriginalMessage(), e);
		}
	}

	/**
	 * Writes the object as formatted JSON. A temporary file is written first and then moved over
	 * the target, so a crash never leaves a half-written file behind.
	 */
	public static void write(Path file, Object content) {
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(content) + "\n",
					StandardCharsets.UTF_8);
			try {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			}
			catch (AtomicMoveNotSupportedException e) {
				Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot write " + file + ": " + e.getMessage(), e);
		}
	}

	@SuppressWarnings("unchecked")
	public static Map<String, Object> object(Map<String, Object> parent, String name, Path file) {
		Object value = parent.get(name);
		if (value == null) {
			return Map.of();
		}
		if (!(value instanceof Map)) {
			throw new IllegalStateException(file + ": '" + name + "' must be a JSON object.");
		}
		return (Map<String, Object>) value;
	}

	public static boolean bool(Map<String, Object> parent, String name, boolean defaultValue, Path file) {
		Object value = parent.get(name);
		if (value == null) {
			return defaultValue;
		}
		if (!(value instanceof Boolean b)) {
			throw new IllegalStateException(file + ": '" + name + "' must be true or false.");
		}
		return b;
	}

	public static Integer integer(Map<String, Object> parent, String name, Path file) {
		Object value = parent.get(name);
		if (value == null) {
			return null;
		}
		if (!(value instanceof Integer i)) {
			throw new IllegalStateException(file + ": '" + name + "' must be a whole number.");
		}
		return i;
	}

	public static String string(Map<String, Object> parent, String name, Path file) {
		Object value = parent.get(name);
		if (value == null) {
			return null;
		}
		if (!(value instanceof String s)) {
			throw new IllegalStateException(file + ": '" + name + "' must be a string.");
		}
		return s;
	}

}
