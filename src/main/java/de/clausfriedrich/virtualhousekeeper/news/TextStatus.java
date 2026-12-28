package de.clausfriedrich.virtualhousekeeper.news;

import java.util.Locale;

/** What is known about the text of an article. */
public enum TextStatus {

	/** The text will be fetched. */
	PENDING,
	/** The full text is stored. */
	COMPLETE,
	/** The article is behind a paywall; at most its beginning is stored. */
	PAYWALL,
	/** The text could not be fetched, also not after the retries. */
	ERROR,
	/** The robots.txt of the site does not allow fetching the page. */
	NOT_ALLOWED,
	/** The text was deleted by the cleanup, or the item was already too old for a text. */
	DELETED;

	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	static TextStatus of(String id) {
		return valueOf(id.toUpperCase(Locale.ROOT));
	}

}
