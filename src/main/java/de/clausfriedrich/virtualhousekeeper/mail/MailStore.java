package de.clausfriedrich.virtualhousekeeper.mail;

import java.nio.charset.Charset;
import java.time.Instant;
import java.util.List;

/** Reads the inbox and never changes it: no flags (not even "seen"), no moving, no deleting. */
public interface MailStore {

	/** An attachment as listed with its mail. */
	record AttachmentInfo(int index, String name, String contentType, long size) {
	}

	/**
	 * A mail. Everything but {@code id}, {@code received} and {@code unread} comes from the sender.
	 *
	 * @param id          stable id for {@link #attachments}
	 * @param received    when the server received it
	 * @param text        the text, HTML turned into plain text
	 * @param problem     why the mail could not be read, {@code null} if it could
	 */
	record Mail(String id, Instant received, boolean unread, String from, List<String> to, List<String> cc,
			String subject, String text, List<AttachmentInfo> attachments, String problem) {
	}

	/**
	 * The mails received from {@code from} (inclusive) to {@code to} (exclusive), newest first, at
	 * most {@code limit}.
	 *
	 * @param total how many mails matched before the limit
	 */
	record Inbox(List<Mail> mails, int total) {
	}

	/**
	 * An attachment with its content, or why it is left out ({@code data} then {@code null}).
	 *
	 * @param charset the charset of a text attachment, UTF-8 if it names none
	 */
	record Attachment(AttachmentInfo info, byte[] data, String skipped, Charset charset) {
	}

	/**
	 * @throws MailException if the inbox cannot be read
	 */
	Inbox inbox(Instant from, Instant to, boolean unreadOnly, int limit);

	/**
	 * The attachments of one mail.
	 *
	 * @param indexes  the attachments wanted (1-based), all if empty
	 * @param maxCount at most this many are handed out, the rest are reported as skipped
	 * @param maxBytes larger attachments are reported as skipped
	 * @throws MailException if the mail is not found or cannot be read
	 */
	List<Attachment> attachments(String id, List<Integer> indexes, int maxCount, long maxBytes);

}
