package de.clausfriedrich.virtualhousekeeper.news;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * One item of the archive.
 *
 * @param id         number in the database
 * @param sections   the feeds of the source in which the item appeared
 * @param guid       guid (RSS) or id (Atom), the link if there is none
 * @param link       {@code null} if the feed gave none
 * @param summary    plain text, {@code null} if the feed gave none
 * @param text       text of the article; {@code null} if there is none, and always in search results
 * @param textStatus what is known about the text
 * @param textError  why the last fetch of the article failed, {@code null} if it did not
 * @param top        whether the item appeared in a top feed
 * @param published  {@code null} if the feed gave no readable time
 * @param modified   last change, {@code null} if none is known
 * @param fetched    when the item was found for the first time
 */
public record NewsItem(long id, String source, List<String> sections, String guid, String title, String link,
		String summary, String text, TextStatus textStatus, String textError, boolean top, OffsetDateTime published,
		OffsetDateTime modified, OffsetDateTime fetched) {
}
