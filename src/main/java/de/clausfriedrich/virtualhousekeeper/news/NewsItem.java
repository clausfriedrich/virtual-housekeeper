package de.clausfriedrich.virtualhousekeeper.news;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * One item of the archive, with what the feed delivered.
 *
 * @param sections  the feeds of the source in which the item appeared
 * @param id        guid (RSS) or id (Atom), the link if there is none
 * @param link      {@code null} if the feed gave none
 * @param summary   plain text, {@code null} if the feed gave none
 * @param published {@code null} if the feed gave no readable time
 * @param fetched   when the item was fetched for the first time
 */
public record NewsItem(String source, List<String> sections, String id, String title, String link, String summary,
		OffsetDateTime published, OffsetDateTime fetched) {

	public NewsItem {
		sections = List.copyOf(sections);
	}

	/** The time that counts for order, search and deletion: published, else fetched. */
	public OffsetDateTime time() {
		return published == null ? fetched : published;
	}

}
