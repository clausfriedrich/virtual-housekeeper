package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.presence.MacAddress;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/** Reads and writes {@value #SETTINGS} (what the admin chose) and {@value #STATE} (what was reported). */
final class CameraWatchStore {

	static final String SETTINGS = "camera-watch.json";

	static final String STATE = "camera-watch-state.json";

	private static final int FORMAT = 1;

	/** What survives a restart, so that nothing is reported twice. */
	record State(Map<String, Instant> offlineSince, List<String> seen, Instant omadaReported) {
	}

	private final Path settingsFile;

	private final Path stateFile;

	private State written;

	CameraWatchStore(Path dataDir) {
		this.settingsFile = dataDir.resolve(SETTINGS);
		this.stateFile = dataDir.resolve(STATE);
	}

	/** @throws IllegalStateException if the file exists but cannot be read; it is never overwritten then */
	CameraWatchSettings loadSettings() {
		Map<String, Object> root = JsonFiles.read(settingsFile);
		if (root == null) {
			return CameraWatchSettings.DEFAULT;
		}
		try {
			List<CameraWatchSettings.Watched> cameras = new ArrayList<>();
			if (root.get("cameras") instanceof List<?> list) {
				for (Object entry : list) {
					if (!(entry instanceof Map<?, ?>)) {
						throw new IllegalArgumentException("every camera must be a JSON object.");
					}
					@SuppressWarnings("unchecked")
					Map<String, Object> c = (Map<String, Object>) entry;
					String mac = JsonFiles.string(c, "mac", settingsFile);
					cameras.add(new CameraWatchSettings.Watched(JsonFiles.string(c, "camera", settingsFile),
							CameraWatchSettings.Address.parse(JsonFiles.string(c, "address", settingsFile)),
							mac == null ? null : MacAddress.parse(mac).orElse(mac),
							JsonFiles.string(c, "variable", settingsFile)));
				}
			}
			Integer wait = JsonFiles.integer(root, "waitMinutes", settingsFile);
			CameraWatchSettings s = new CameraWatchSettings(
					wait == null ? CameraWatchSettings.DEFAULT_WAIT_MINUTES : wait, cameras);
			s.validate();
			return s;
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(settingsFile + ": " + e.getMessage(), e);
		}
	}

	void saveSettings(CameraWatchSettings s) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT);
		root.put("waitMinutes", s.waitMinutes());
		root.put("cameras", s.cameras().stream().map(w -> {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("camera", w.camera());
			m.put("address", w.address().toString());
			if (w.mac() != null) {
				m.put("mac", w.mac());
			}
			if (w.variable() != null) {
				m.put("variable", w.variable());
			}
			return m;
		}).toList());
		JsonFiles.write(settingsFile, root);
	}

	State loadState() {
		Map<String, Object> root = JsonFiles.read(stateFile);
		if (root == null) {
			return new State(Map.of(), List.of(), null);
		}
		Map<String, Instant> since = new LinkedHashMap<>();
		JsonFiles.object(root, "offlineSince", stateFile).forEach((camera, t) -> {
			if (time(t) != null) {
				since.put(camera, time(t));
			}
		});
		List<String> seen = root.get("seen") instanceof List<?> list ? list.stream().map(String::valueOf).toList()
				: List.of();
		return new State(since, seen, time(root.get("omadaReported")));
	}

	/** Writes the state if it differs from what was written last. */
	void saveState(State state) {
		if (state.equals(written)) {
			return;
		}
		Map<String, Object> since = new LinkedHashMap<>();
		state.offlineSince().forEach((camera, t) -> since.put(camera, t.toString()));
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT);
		root.put("offlineSince", since);
		root.put("seen", state.seen());
		root.put("omadaReported", state.omadaReported() == null ? null : state.omadaReported().toString());
		JsonFiles.write(stateFile, root);
		written = state;
	}

	private static Instant time(Object value) {
		try {
			return value == null ? null : Instant.parse(String.valueOf(value));
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}

}
