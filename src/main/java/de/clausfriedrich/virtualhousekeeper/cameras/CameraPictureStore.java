package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraPictures.Checked;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/** Reads and writes {@value #SETTINGS} (what the admin chose) and {@value #STATE} (what was reported). */
final class CameraPictureStore {

	static final String SETTINGS = "camera-pictures.json";

	static final String STATE = "camera-pictures-state.json";

	private static final int FORMAT = 1;

	private final Path settingsFile;

	private final Path stateFile;

	CameraPictureStore(Path dataDir) {
		this.settingsFile = dataDir.resolve(SETTINGS);
		this.stateFile = dataDir.resolve(STATE);
	}

	/** @throws IllegalStateException if the file exists but cannot be read; it is never overwritten then */
	Map<String, Checked> loadSettings() {
		Map<String, Checked> result = new TreeMap<>();
		Map<String, Object> root = JsonFiles.read(settingsFile);
		if (root != null) {
			Map<String, Object> cameras = JsonFiles.object(root, "cameras", settingsFile);
			for (String camera : cameras.keySet()) {
				Map<String, Object> c = JsonFiles.object(cameras, camera, settingsFile);
				Checked checked = new Checked(JsonFiles.bool(c, "https", true, settingsFile),
						JsonFiles.string(c, "fingerprint", settingsFile), JsonFiles.integer(c, "dayLimit", settingsFile),
						JsonFiles.integer(c, "nightLimit", settingsFile), JsonFiles.string(c, "variable", settingsFile),
						JsonFiles.string(c, "emptyVariable", settingsFile));
				try {
					checked.validate();
				}
				catch (IllegalArgumentException e) {
					throw new IllegalStateException(settingsFile + ": " + e.getMessage(), e);
				}
				result.put(camera, checked);
			}
		}
		return result;
	}

	void saveSettings(Map<String, Checked> settings) {
		Map<String, Object> cameras = new LinkedHashMap<>();
		settings.forEach((camera, c) -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("https", c.https());
			if (c.fingerprint() != null) {
				m.put("fingerprint", c.fingerprint());
			}
			if (c.dayLimit() != null) {
				m.put("dayLimit", c.dayLimit());
			}
			if (c.nightLimit() != null) {
				m.put("nightLimit", c.nightLimit());
			}
			if (c.variable() != null) {
				m.put("variable", c.variable());
			}
			if (c.emptyVariable() != null) {
				m.put("emptyVariable", c.emptyVariable());
			}
			cameras.put(camera, m);
		});
		write(settingsFile, "cameras", cameras);
	}

	/** Cameras reported as covered, with the begin. */
	Map<String, Instant> loadState() {
		Map<String, Instant> result = new TreeMap<>();
		Map<String, Object> root = JsonFiles.read(stateFile);
		if (root != null) {
			JsonFiles.object(root, "coveredSince", stateFile).forEach((camera, time) -> {
				try {
					result.put(camera, Instant.parse(String.valueOf(time)));
				}
				catch (DateTimeParseException e) {
					// then it is reported again
				}
			});
		}
		return result;
	}

	void saveState(Map<String, Instant> coveredSince) {
		Map<String, Object> times = new LinkedHashMap<>();
		coveredSince.forEach((camera, time) -> times.put(camera, time.toString()));
		write(stateFile, "coveredSince", times);
	}

	private static void write(Path file, String name, Map<String, Object> content) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT);
		root.put(name, content);
		JsonFiles.write(file, root);
	}

}
