package de.clausfriedrich.virtualhousekeeper.mail;

import java.util.Map;

/**
 * Reading mails over IMAP (TLS), read from environment variables:
 * <ul>
 * <li>{@code MAIL_IMAP_HOST}: IMAP server, e.g. {@code imap.web.de}; without it mail is off</li>
 * <li>{@code MAIL_IMAP_PORT}: port with TLS, default {@value #DEFAULT_PORT}</li>
 * <li>{@code MAIL_USER}, {@code MAIL_PASSWORD}: login</li>
 * <li>{@code MAIL_MAX_MESSAGES}: most mails per request, default {@value #DEFAULT_MAX_MESSAGES}</li>
 * <li>{@code MAIL_MAX_ATTACHMENTS}: most attachments per mail handed out, default
 * {@value #DEFAULT_MAX_ATTACHMENTS}</li>
 * <li>{@code MAIL_MAX_ATTACHMENT_MB}: largest attachment handed out in MB, default
 * {@value #DEFAULT_MAX_ATTACHMENT_MB}</li>
 * </ul>
 */
public record MailConfig(String host, int port, String user, String password, int maxMessages, int maxAttachments,
		int maxAttachmentMb) {

	public static final String ENV_HOST = "MAIL_IMAP_HOST";

	public static final String ENV_PORT = "MAIL_IMAP_PORT";

	public static final String ENV_USER = "MAIL_USER";

	public static final String ENV_PASSWORD = "MAIL_PASSWORD";

	public static final String ENV_MAX_MESSAGES = "MAIL_MAX_MESSAGES";

	public static final String ENV_MAX_ATTACHMENTS = "MAIL_MAX_ATTACHMENTS";

	public static final String ENV_MAX_ATTACHMENT_MB = "MAIL_MAX_ATTACHMENT_MB";

	public static final int DEFAULT_PORT = 993;

	public static final int DEFAULT_MAX_MESSAGES = 100;

	public static final int DEFAULT_MAX_ATTACHMENTS = 5;

	public static final int DEFAULT_MAX_ATTACHMENT_MB = 5;

	/** @throws IllegalArgumentException if something is missing or invalid */
	public static MailConfig fromEnvironment(Map<String, String> env) {
		String host = blank(env.get(ENV_HOST));
		if (host == null) {
			return new MailConfig(null, DEFAULT_PORT, null, null, DEFAULT_MAX_MESSAGES, DEFAULT_MAX_ATTACHMENTS,
					DEFAULT_MAX_ATTACHMENT_MB);
		}
		if (host.contains("/") || host.contains(":") || host.contains(" ")) {
			throw new IllegalArgumentException(ENV_HOST + " must be a host name only, e.g. imap.web.de.");
		}
		String user = blank(env.get(ENV_USER));
		String password = blank(env.get(ENV_PASSWORD));
		if (user == null || password == null) {
			throw new IllegalArgumentException(
					ENV_HOST + " is set, so " + ENV_USER + " and " + ENV_PASSWORD + " are needed too.");
		}
		return new MailConfig(host, number(env, ENV_PORT, DEFAULT_PORT, 65535), user, password,
				number(env, ENV_MAX_MESSAGES, DEFAULT_MAX_MESSAGES, 10_000),
				number(env, ENV_MAX_ATTACHMENTS, DEFAULT_MAX_ATTACHMENTS, 100),
				number(env, ENV_MAX_ATTACHMENT_MB, DEFAULT_MAX_ATTACHMENT_MB, 100));
	}

	private static int number(Map<String, String> env, String name, int fallback, int max) {
		String v = blank(env.get(name));
		if (v == null) {
			return fallback;
		}
		try {
			int n = Integer.parseInt(v);
			if (n >= 1 && n <= max) {
				return n;
			}
		}
		catch (NumberFormatException e) {
			// below
		}
		throw new IllegalArgumentException(name + " must be a whole number from 1 to " + max + ", not '" + v + "'.");
	}

	public boolean enabled() {
		return host != null;
	}

	public long maxAttachmentBytes() {
		return maxAttachmentMb * 1024L * 1024L;
	}

	@Override
	public String toString() {
		return enabled() ? "mail on " + host + ":" + port : "mail off";
	}

	private static String blank(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
