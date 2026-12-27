package de.clausfriedrich.virtualhousekeeper.climate;

import java.util.Map;

/**
 * Access to the Sensibo cloud, read from the environment variable {@code SENSIBO_API_KEY}; without it
 * the air conditioners are not read. The key gives full control of the Sensibo account (Sensibo
 * documents no read-only key), so it is never printed; the housekeeper only reads with it.
 *
 * @param apiKey {@code null} when disabled
 */
public record SensiboConfig(String apiKey) {

	public static final String ENV_API_KEY = "SENSIBO_API_KEY";

	/** @throws IllegalArgumentException if the key cannot be sent as a header */
	public static SensiboConfig fromEnvironment(Map<String, String> env) {
		String key = env.get(ENV_API_KEY);
		if (key == null || key.isBlank()) {
			return new SensiboConfig(null);
		}
		key = key.strip();
		if (!key.chars().allMatch(c -> c > ' ' && c < 127)) {
			throw new IllegalArgumentException(ENV_API_KEY + " contains characters that no key has, e.g. a space.");
		}
		return new SensiboConfig(key);
	}

	public boolean enabled() {
		return apiKey != null;
	}

	/** Never print the key. */
	@Override
	public String toString() {
		return enabled() ? "SensiboConfig[key=***]" : "SensiboConfig[disabled]";
	}

}
