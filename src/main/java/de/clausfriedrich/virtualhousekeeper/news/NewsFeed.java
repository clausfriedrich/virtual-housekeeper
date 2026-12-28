package de.clausfriedrich.virtualhousekeeper.news;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * One configured news feed.
 *
 * @param source  the medium, e.g. {@code Tagesschau}; duplicates are detected within a source
 * @param section feed or section of the source, e.g. {@code Ausland}
 * @param url     address of the RSS or Atom feed, http or https
 * @param active  whether the feed is fetched
 * @param top     whether the items of this feed are marked as top news
 */
public record NewsFeed(String source, String section, String url, boolean active, boolean top) {

	static final int MAX_NAME = 60;

	/** @throws IllegalArgumentException if a name is missing or too long or the address is not usable */
	public NewsFeed {
		source = name(source, "Source");
		section = name(section, "Section");
		url = address(url);
	}

	private static String name(String text, String what) {
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException(what + " is missing.");
		}
		String name = text.strip();
		if (name.length() > MAX_NAME || name.chars().anyMatch(Character::isISOControl)) {
			throw new IllegalArgumentException(what + " must have at most " + MAX_NAME + " characters in one line.");
		}
		return name;
	}

	private static String address(String text) {
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("The address is missing.");
		}
		try {
			URI uri = new URI(text.strip());
			boolean http = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
			if (http && uri.getHost() != null && uri.getUserInfo() == null) {
				return uri.toString();
			}
		}
		catch (URISyntaxException e) {
			// same message as below
		}
		throw new IllegalArgumentException("'" + text.strip()
				+ "' is not a usable address: it must start with http:// or https:// and contain no login.");
	}

	/** Source and section for messages. */
	public String label() {
		return source + " / " + section;
	}

}
