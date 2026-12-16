package de.clausfriedrich.virtualhousekeeper.mail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import jakarta.mail.BodyPart;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.ContentType;
import jakarta.mail.internet.MimeUtility;

/**
 * Splits a mail into its text and its attachments. The text is the plain text part; without one,
 * the HTML part as plain text. Of {@code multipart/alternative} only the plain text (else the
 * last) variant counts. Attachments are numbered from 1 in the order they appear: parts marked as
 * attachment, parts with a file name, attached mails and anything that is not text.
 */
final class MailParts {

	/** An attachment with the part that holds its content. */
	record Found(MailStore.AttachmentInfo info, Part part) {
	}

	private final List<String> plain = new ArrayList<>();

	private final List<String> html = new ArrayList<>();

	private final List<Found> attachments = new ArrayList<>();

	private MailParts() {
	}

	static MailParts of(Part message) throws MessagingException, IOException {
		MailParts parts = new MailParts();
		parts.walk(message, 0);
		return parts;
	}

	String text() {
		if (!plain.isEmpty()) {
			return String.join("\n\n", plain).strip();
		}
		List<String> texts = new ArrayList<>();
		for (String h : html) {
			texts.add(HtmlText.toText(h));
		}
		return String.join("\n\n", texts).strip();
	}

	List<Found> attachments() {
		return List.copyOf(attachments);
	}

	private void walk(Part p, int depth) throws MessagingException, IOException {
		if (depth > 20) {
			return;
		}
		if (p.isMimeType("multipart/*")) {
			Object content = p.getContent();
			if (!(content instanceof Multipart mp)) {
				attachment(p);
				return;
			}
			if (p.isMimeType("multipart/alternative") && mp.getCount() > 0) {
				BodyPart chosen = mp.getBodyPart(mp.getCount() - 1);
				for (int i = 0; i < mp.getCount(); i++) {
					if (mp.getBodyPart(i).isMimeType("text/plain") && !isAttachment(mp.getBodyPart(i))) {
						chosen = mp.getBodyPart(i);
						break;
					}
				}
				walk(chosen, depth + 1);
				return;
			}
			for (int i = 0; i < mp.getCount(); i++) {
				walk(mp.getBodyPart(i), depth + 1);
			}
			return;
		}
		if (isAttachment(p) || p.isMimeType("message/*")) {
			attachment(p);
		}
		else if (p.isMimeType("text/plain")) {
			plain.add(text(p));
		}
		else if (p.isMimeType("text/html")) {
			html.add(text(p));
		}
		else {
			attachment(p);
		}
	}

	private static boolean isAttachment(Part p) throws MessagingException {
		return Part.ATTACHMENT.equalsIgnoreCase(p.getDisposition()) || fileName(p) != null;
	}

	private void attachment(Part p) throws MessagingException {
		int index = attachments.size() + 1;
		String name = fileName(p);
		String type = baseType(p);
		if (name == null) {
			name = type.equals("message/rfc822") ? "attached-mail-" + index + ".eml" : "attachment-" + index;
		}
		attachments.add(new Found(new MailStore.AttachmentInfo(index, name, type, p.getSize()), p));
	}

	static String baseType(Part p) throws MessagingException {
		try {
			return new ContentType(p.getContentType()).getBaseType().toLowerCase(Locale.ROOT);
		}
		catch (RuntimeException | MessagingException e) {
			return "application/octet-stream";
		}
	}

	private static String fileName(Part p) {
		try {
			String name = p.getFileName();
			if (name == null || name.isBlank()) {
				return null;
			}
			try {
				name = MimeUtility.decodeText(name);
			}
			catch (UnsupportedEncodingException e) {
				// keep as is
			}
			return name.strip();
		}
		catch (MessagingException | RuntimeException e) {
			return null;
		}
	}

	/** The text of a text part, decoded with its charset (UTF-8 if it names none or an unknown one). */
	static String text(Part p) throws MessagingException, IOException {
		try {
			Object content = p.getContent();
			if (content instanceof String s) {
				return s;
			}
		}
		catch (UnsupportedEncodingException e) {
			// unknown charset: below
		}
		byte[] bytes;
		try (InputStream in = p.getInputStream()) {
			bytes = in.readAllBytes();
		}
		return new String(bytes, charset(p));
	}

	static Charset charset(Part p) {
		try {
			String name = new ContentType(p.getContentType()).getParameter("charset");
			return name == null ? StandardCharsets.UTF_8 : Charset.forName(MimeUtility.javaCharset(name));
		}
		catch (RuntimeException | MessagingException e) {
			return StandardCharsets.UTF_8;
		}
	}

	/**
	 * The decoded content of a part, {@code null} if it has more than {@code maxBytes}.
	 */
	static byte[] content(Part p, long maxBytes) throws MessagingException, IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (InputStream in = p.getInputStream()) {
			byte[] buffer = new byte[64 * 1024];
			long total = 0;
			int n;
			while ((n = in.read(buffer)) > 0) {
				total += n;
				if (total > maxBytes) {
					return null;
				}
				out.write(buffer, 0, n);
			}
		}
		return out.toByteArray();
	}

}
