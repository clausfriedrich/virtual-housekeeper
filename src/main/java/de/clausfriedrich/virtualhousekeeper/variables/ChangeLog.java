package de.clausfriedrich.virtualhousekeeper.variables;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Change log in {@value #FILE} in the data directory: one JSON object per line, appended for
 * every change of a value. Values of secret variables are written as {@code ***}.
 */
public final class ChangeLog {

	private static final Logger log = LoggerFactory.getLogger(ChangeLog.class);

	public static final String FILE = "changes.jsonl";

	private final Path file;

	public ChangeLog(Path dataDir) {
		this.file = dataDir.resolve(FILE);
	}

	synchronized void append(ChangeLogEntry entry) {
		Map<String, Object> line = new LinkedHashMap<>();
		line.put("time", entry.time().toString());
		line.put("key", entry.key());
		line.put("source", entry.source().name());
		line.put("oldValue", entry.oldValue());
		line.put("newValue", entry.newValue());
		try {
			Files.createDirectories(file.toAbsolutePath().getParent());
			Files.writeString(file, JsonFiles.JSON.writeValueAsString(line) + "\n", StandardCharsets.UTF_8,
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot write the change log " + file + ": " + e.getMessage(), e);
		}
	}

	/** The newest entries, newest first. Lines that cannot be read are skipped with a warning. */
	public synchronized List<ChangeLogEntry> newest(int limit) {
		if (!Files.exists(file)) {
			return List.of();
		}
		List<String> lines;
		try {
			lines = Files.readAllLines(file, StandardCharsets.UTF_8);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot read the change log " + file + ": " + e.getMessage(), e);
		}
		List<ChangeLogEntry> entries = new ArrayList<>();
		for (int i = lines.size() - 1; i >= 0 && entries.size() < limit; i--) {
			String line = lines.get(i);
			if (line.isBlank()) {
				continue;
			}
			try {
				@SuppressWarnings("unchecked")
				Map<String, Object> m = JsonFiles.JSON.readValue(line, Map.class);
				entries.add(new ChangeLogEntry(Instant.parse((String) m.get("time")), (String) m.get("key"),
						ChangeSource.valueOf((String) m.get("source")), (String) m.get("oldValue"),
						(String) m.get("newValue")));
			}
			catch (RuntimeException e) {
				log.warn("Skipping unreadable line {} of {}: {}", i + 1, file, e.getMessage());
			}
		}
		return Collections.unmodifiableList(entries);
	}

}
