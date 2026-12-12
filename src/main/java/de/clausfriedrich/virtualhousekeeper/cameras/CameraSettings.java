package de.clausfriedrich.virtualhousekeeper.cameras;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Everything the admin configures for the cameras, stored in {@value CameraStore#FILE}.
 *
 * @param cameras     camera names; for the webhook the last part of the path
 * @param types       the camera's type name (upper case) to category; types not listed are
 *                    {@link CameraCategory#SONSTIGES}
 * @param assignments which variable a camera and category set, and for how long
 * @param rawLog      whether every webhook request is also written to the raw log
 */
public record CameraSettings(List<String> cameras, Map<String, CameraCategory> types, List<Assignment> assignments,
		boolean rawLog) {

	/** Shortest and default hold time. The default is twice the CCU-Historian's default cycle of 30 s. */
	public static final int MIN_HOLD_SECONDS = 1;

	public static final int DEFAULT_HOLD_SECONDS = 60;

	public static final int MAX_HOLD_SECONDS = 24 * 60 * 60;

	/** Same rule as the webhook path. */
	public static final Pattern CAMERA_NAME = Pattern.compile("[a-z0-9-]{1,64}");

	private static final Pattern TYPE_NAME = Pattern.compile("[A-Z0-9_]{1,64}");

	/**
	 * A camera and a category set a boolean variable to true; after {@code holdSeconds} without a
	 * further event of the same camera and category it falls back to false.
	 */
	public record Assignment(String camera, CameraCategory category, String variable, int holdSeconds) {
	}

	public CameraSettings {
		cameras = List.copyOf(cameras);
		types = Map.copyOf(new LinkedHashMap<>(types));
		assignments = List.copyOf(assignments);
	}

	/** Start values: the types seen at the cameras so far, no cameras, raw log on. */
	public static CameraSettings defaults() {
		Map<String, CameraCategory> types = new LinkedHashMap<>();
		types.put("PEOPLE", CameraCategory.PERSON);
		types.put("VEHICLE", CameraCategory.FAHRZEUG);
		return new CameraSettings(List.of(), types, List.of(), true);
	}

	/** Category of a camera type; unknown and missing types are {@link CameraCategory#SONSTIGES}. */
	public CameraCategory categoryOf(String type) {
		if (type == null) {
			return CameraCategory.SONSTIGES;
		}
		return types.getOrDefault(normalizeType(type), CameraCategory.SONSTIGES);
	}

	public boolean hasCamera(String name) {
		return cameras.contains(name);
	}

	public Optional<Assignment> assignment(String camera, CameraCategory category) {
		return assignments.stream().filter(a -> a.camera().equals(camera) && a.category() == category).findFirst();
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
			if (!TYPE_NAME.matcher(t).matches()) {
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
			if (a.holdSeconds() < MIN_HOLD_SECONDS || a.holdSeconds() > MAX_HOLD_SECONDS) {
				throw new IllegalArgumentException("The hold time must be between " + MIN_HOLD_SECONDS + " and "
						+ MAX_HOLD_SECONDS + " seconds.");
			}
		}
		long distinct = assignments.stream().map(a -> a.camera() + "/" + a.category()).distinct().count();
		if (distinct != assignments.size()) {
			throw new IllegalArgumentException("A camera and category can only be assigned once.");
		}
		return new CameraSettings(cameras, cleanTypes, assignments, rawLog);
	}

}
