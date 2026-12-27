package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Everything the admin configures for the cameras, stored in {@value CameraStore#FILE}.
 *
 * @param cameras     camera names; for the webhook the last part of the path
 * @param types       the camera's type name (upper case) to category. The empty name
 *                    ({@value #ANY_OTHER_TYPE}) catches every type not listed; without it, types not
 *                    listed are {@link CameraCategory#SONSTIGES}
 * @param assignments which variables a camera and category set, and for how long; a camera and category
 *                    may have several assignments with different variables
 * @param rawLog      whether every webhook request is also written to the raw log
 * @param keys        camera name to the key the camera must send as {@code ?key=} in the webhook URL
 */
public record CameraSettings(List<String> cameras, Map<String, CameraCategory> types, List<Assignment> assignments,
		boolean rawLog, Map<String, String> keys) {

	/** Shortest and default hold time. The default is twice the CCU-Historian's default cycle of 30 s. */
	public static final int MIN_HOLD_SECONDS = 1;

	public static final int DEFAULT_HOLD_SECONDS = 60;

	public static final int MAX_HOLD_SECONDS = 24 * 60 * 60;

	/** Key of the catch-all row in {@link #types()}. */
	public static final String ANY_OTHER_TYPE = "";

	/** Length of a generated key: 16 of 62 characters, about 95 bits. */
	public static final int KEY_LENGTH = 16;

	/** Shortest key the admin may enter. */
	public static final int MIN_KEY_LENGTH = 12;

	public static final int MAX_KEY_LENGTH = 64;

	private static final String KEY_CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

	/** Only characters that need no encoding in a URL. */
	public static final Pattern KEY = Pattern.compile("[A-Za-z0-9]{" + MIN_KEY_LENGTH + "," + MAX_KEY_LENGTH + "}");

	private static final SecureRandom RANDOM = new SecureRandom();

	/** Same rule as the webhook path. */
	public static final Pattern CAMERA_NAME = Pattern.compile("[a-z0-9-]{1,64}");

	private static final Pattern TYPE_NAME = Pattern.compile("[A-Z0-9_]{1,64}");

	/**
	 * A camera and a category set a boolean variable to true; after {@code holdSeconds} without a
	 * further event of the same camera and category it falls back to false. Several assignments of the
	 * same camera and category are independent of each other.
	 *
	 * @param counterVariable optional number variable, raised by one every time the assignment
	 *                        becomes active (not on every message); {@code null} for none
	 * @param switchTime      when detections count; outside of it they neither switch nor count nor
	 *                        extend the hold time. {@code null} means {@link SwitchTime#ALWAYS}
	 */
	public record Assignment(String camera, CameraCategory category, String variable, int holdSeconds,
			String counterVariable, SwitchTime switchTime) {

		public Assignment {
			counterVariable = counterVariable == null || counterVariable.isBlank() ? null : counterVariable;
			switchTime = switchTime == null ? SwitchTime.ALWAYS : switchTime;
		}

		/** At any time. */
		public Assignment(String camera, CameraCategory category, String variable, int holdSeconds,
				String counterVariable) {
			this(camera, category, variable, holdSeconds, counterVariable, SwitchTime.ALWAYS);
		}

		/** The same assignment with another switch time. */
		public Assignment withSwitchTime(SwitchTime time) {
			return new Assignment(camera, category, variable, holdSeconds, counterVariable, time);
		}

		/** Without counter, at any time. */
		public Assignment(String camera, CameraCategory category, String variable, int holdSeconds) {
			this(camera, category, variable, holdSeconds, null);
		}

	}

	public CameraSettings {
		cameras = List.copyOf(cameras);
		types = Map.copyOf(new LinkedHashMap<>(types));
		assignments = List.copyOf(assignments);
		keys = keys == null ? Map.of() : Map.copyOf(keys);
	}

	/** Without keys; {@link #withMissingKeys()} adds them. */
	public CameraSettings(List<String> cameras, Map<String, CameraCategory> types, List<Assignment> assignments,
			boolean rawLog) {
		this(cameras, types, assignments, rawLog, Map.of());
	}

	/**
	 * Start values: the types seen at the cameras so far, motion and test messages explicitly as
	 * SONSTIGES (so that a catch-all row does not take them), no cameras, raw log on.
	 */
	public static CameraSettings defaults() {
		Map<String, CameraCategory> types = new LinkedHashMap<>();
		types.put("PEOPLE", CameraCategory.PERSON);
		types.put("VEHICLE", CameraCategory.FAHRZEUG);
		types.put("MD", CameraCategory.SONSTIGES);
		types.put("TEST", CameraCategory.SONSTIGES);
		return new CameraSettings(List.of(), types, List.of(), true);
	}

	/** A new random key of {@value #KEY_LENGTH} characters from A-Z, a-z and 0-9. */
	public static String newKey() {
		StringBuilder sb = new StringBuilder(KEY_LENGTH);
		for (int i = 0; i < KEY_LENGTH; i++) {
			sb.append(KEY_CHARACTERS.charAt(RANDOM.nextInt(KEY_CHARACTERS.length())));
		}
		return sb.toString();
	}

	/** These settings with a new key for every camera that has none, and without keys of removed cameras. */
	public CameraSettings withMissingKeys() {
		Map<String, String> k = new LinkedHashMap<>();
		for (String camera : cameras) {
			String key = keys.get(camera);
			k.put(camera, key == null ? newKey() : key);
		}
		return k.equals(keys) ? this : new CameraSettings(cameras, types, assignments, rawLog, k);
	}

	/** The key of a camera, or {@code null} if the camera is unknown. */
	public String key(String camera) {
		return keys.get(camera);
	}

	/**
	 * Whether {@code key} is the key of the camera. Compares in constant time; an unknown camera or a
	 * missing key never matches.
	 */
	public boolean keyMatches(String camera, String key) {
		String expected = camera == null ? null : keys.get(camera);
		if (expected == null || key == null) {
			return false;
		}
		return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), key.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Category of a camera type: the row of the type, else the catch-all row, else
	 * {@link CameraCategory#SONSTIGES}. A missing type counts as "any other type".
	 */
	public CameraCategory categoryOf(String type) {
		String t = type == null ? ANY_OTHER_TYPE : normalizeType(type);
		CameraCategory category = types.get(t);
		if (category == null) {
			category = types.get(ANY_OTHER_TYPE);
		}
		return category == null ? CameraCategory.SONSTIGES : category;
	}

	public boolean hasCamera(String name) {
		return cameras.contains(name);
	}

	/** All assignments of a camera and category, in the order of the settings. */
	public List<Assignment> assignments(String camera, CameraCategory category) {
		return assignments.stream().filter(a -> a.camera().equals(camera) && a.category() == category).toList();
	}

	/** The assignment of a camera and category that sets this variable; there is at most one. */
	public Optional<Assignment> assignment(String camera, CameraCategory category, String variable) {
		return assignments(camera, category).stream().filter(a -> a.variable().equals(variable)).findFirst();
	}

	/** Type names are compared in upper case without surrounding spaces. */
	public static String normalizeType(String type) {
		return type.strip().toUpperCase(Locale.ROOT);
	}

	/**
	 * Checks names and numbers, without looking at the variables.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	CameraSettings validate() {
		for (String camera : cameras) {
			if (!CAMERA_NAME.matcher(camera).matches()) {
				throw new IllegalArgumentException("Camera name '" + camera
						+ "' is not allowed: use a-z, 0-9 and '-' only (at most 64 characters).");
			}
		}
		if (cameras.stream().distinct().count() != cameras.size()) {
			throw new IllegalArgumentException("A camera name is used twice.");
		}
		Map<String, CameraCategory> cleanTypes = new LinkedHashMap<>();
		types.forEach((type, category) -> {
			String t = normalizeType(type);
			if (!t.equals(ANY_OTHER_TYPE) && !TYPE_NAME.matcher(t).matches()) {
				throw new IllegalArgumentException(
						"Type '" + type + "' is not allowed: use A-Z, 0-9 and '_' only (at most 64 characters).");
			}
			if (category == null) {
				throw new IllegalArgumentException("Type '" + t + "' has no category.");
			}
			cleanTypes.put(t, category);
		});
		for (Assignment a : assignments) {
			if (!cameras.contains(a.camera())) {
				throw new IllegalArgumentException("Assignment for unknown camera '" + a.camera() + "'.");
			}
			if (a.category() == null || !a.category().triggers()) {
				throw new IllegalArgumentException("Only PERSON, FAHRZEUG and TIER can set a variable.");
			}
			if (a.variable() == null || a.variable().isBlank()) {
				throw new IllegalArgumentException("Choose a variable for " + a.camera() + " / " + a.category() + ".");
			}
			if (a.variable().equals(a.counterVariable())) {
				throw new IllegalArgumentException("The counter must be another variable than the one set.");
			}
			if (a.holdSeconds() < MIN_HOLD_SECONDS || a.holdSeconds() > MAX_HOLD_SECONDS) {
				throw new IllegalArgumentException("The hold time must be between " + MIN_HOLD_SECONDS + " and "
						+ MAX_HOLD_SECONDS + " seconds.");
			}
		}
		for (Map.Entry<String, String> e : keys.entrySet()) {
			if (!cameras.contains(e.getKey())) {
				throw new IllegalArgumentException("Key for unknown camera '" + e.getKey() + "'.");
			}
			if (e.getValue() == null || !KEY.matcher(e.getValue()).matches()) {
				throw new IllegalArgumentException("The key of camera '" + e.getKey() + "' must have "
						+ MIN_KEY_LENGTH + " to " + MAX_KEY_LENGTH + " characters from A-Z, a-z and 0-9.");
			}
		}
		Set<List<Object>> targets = new HashSet<>();
		Set<List<Object>> counters = new HashSet<>();
		for (Assignment a : assignments) {
			if (!targets.add(List.of(a.camera(), a.category(), a.variable()))) {
				throw new IllegalArgumentException("Variable '" + a.variable() + "' is assigned twice to " + a.camera()
						+ " / " + a.category() + ".");
			}
			// Otherwise one visit would count more than once.
			if (a.counterVariable() != null
					&& !counters.add(List.of(a.camera(), a.category(), a.counterVariable()))) {
				throw new IllegalArgumentException("The counter '" + a.counterVariable()
						+ "' is already used by another assignment of " + a.camera() + " / " + a.category() + ".");
			}
		}
		return new CameraSettings(cameras, cleanTypes, assignments, rawLog, keys);
	}

}
