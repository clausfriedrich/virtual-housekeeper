package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * Persistence of the camera settings in {@value #FILE} in the data directory. A missing file means
 * {@link CameraSettings#defaults()}; a file that cannot be read stops the start instead of being
 * overwritten.
 */
final class CameraStore {

	static final String FILE = "cameras.json";

	static final int FORMAT_VERSION = 1;

	private final Path file;

	CameraStore(Path dataDir) {
		this.file = dataDir.resolve(FILE);
	}

	CameraSettings load() {
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return CameraSettings.defaults();
		}
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
		try {
			List<String> cameras = new ArrayList<>();
			for (Object camera : list(root, "cameras")) {
				cameras.add(String.valueOf(camera));
			}
			Map<String, CameraCategory> types = new LinkedHashMap<>();
			JsonFiles.object(root, "types", file)
				.forEach((type, category) -> types.put(type, category(String.valueOf(category))));
			List<CameraSettings.Assignment> assignments = new ArrayList<>();
			for (Object entry : list(root, "assignments")) {
				if (!(entry instanceof Map<?, ?>)) {
					throw new IllegalArgumentException("every assignment must be a JSON object.");
				}
				@SuppressWarnings("unchecked")
				Map<String, Object> a = (Map<String, Object>) entry;
				Integer hold = JsonFiles.integer(a, "holdSeconds", file);
				assignments.add(new CameraSettings.Assignment(JsonFiles.string(a, "camera", file),
						category(JsonFiles.string(a, "category", file)), JsonFiles.string(a, "variable", file),
						hold == null ? CameraSettings.DEFAULT_HOLD_SECONDS : hold,
						JsonFiles.string(a, "counterVariable", file),
						switchTime(JsonFiles.string(a, "switchTime", file))));
			}
			Map<String, String> keys = new LinkedHashMap<>();
			JsonFiles.object(root, "keys", file).forEach((camera, key) -> keys.put(camera, String.valueOf(key)));
			return new CameraSettings(cameras, types, assignments, JsonFiles.bool(root, "rawLog", true, file), keys)
				.validate();
		}
		catch (IllegalArgumentException e) {
			throw new IllegalStateException(file + ": " + e.getMessage(), e);
		}
	}

	void save(CameraSettings settings) {
		Map<String, Object> types = new LinkedHashMap<>();
		settings.types().entrySet().stream()
			.sorted(Map.Entry.comparingByKey())
			.forEach(e -> types.put(e.getKey(), e.getValue().name()));
		List<Map<String, Object>> assignments = new ArrayList<>();
		for (CameraSettings.Assignment a : settings.assignments()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("camera", a.camera());
			m.put("category", a.category().name());
			m.put("variable", a.variable());
			m.put("holdSeconds", a.holdSeconds());
			if (a.counterVariable() != null) {
				m.put("counterVariable", a.counterVariable());
			}
			if (a.switchTime() != SwitchTime.ALWAYS) {
				m.put("switchTime", a.switchTime().name());
			}
			assignments.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("cameras", settings.cameras());
		root.put("types", types);
		root.put("assignments", assignments);
		root.put("rawLog", settings.rawLog());
		root.put("keys", new LinkedHashMap<>(settings.keys()));
		JsonFiles.write(file, root);
	}

	private List<?> list(Map<String, Object> root, String name) {
		Object value = root.get(name);
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw new IllegalArgumentException("'" + name + "' must be a JSON array.");
		}
		return list;
	}

	/** Files from before the switch time have none: always. */
	private static SwitchTime switchTime(String name) {
		if (name == null) {
			return SwitchTime.ALWAYS;
		}
		try {
			return SwitchTime.valueOf(name.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("unknown switch time '" + name + "'.");
		}
	}

	private static CameraCategory category(String name) {
		if (name == null) {
			throw new IllegalArgumentException("category missing.");
		}
		try {
			return CameraCategory.valueOf(name.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("unknown category '" + name + "'.");
		}
	}

}
