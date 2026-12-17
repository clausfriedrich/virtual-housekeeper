package de.clausfriedrich.virtualhousekeeper.webhook;

/** Decides whether a webhook request carries the right key for its camera. */
@FunctionalInterface
public interface WebhookKeys {

	/**
	 * @param camera camera name from the path
	 * @param key    value of the query parameter {@code key}, {@code null} if missing
	 * @return whether the camera is known and the key is its key
	 */
	boolean matches(String camera, String key);

}
