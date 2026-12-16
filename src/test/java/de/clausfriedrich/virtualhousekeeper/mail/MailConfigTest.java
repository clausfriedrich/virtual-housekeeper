package de.clausfriedrich.virtualhousekeeper.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class MailConfigTest {

	@Test
	void offWithoutHost() {
		assertFalse(MailConfig.fromEnvironment(Map.of()).enabled());
		assertFalse(MailConfig.fromEnvironment(Map.of("MAIL_IMAP_HOST", " ")).enabled());
	}

	@Test
	void defaults() {
		MailConfig c = MailConfig.fromEnvironment(
				Map.of("MAIL_IMAP_HOST", "imap.web.de", "MAIL_USER", "me@web.de", "MAIL_PASSWORD", "secret"));
		assertTrue(c.enabled());
		assertEquals(993, c.port());
		assertEquals(100, c.maxMessages());
		assertEquals(5, c.maxAttachments());
		assertEquals(5, c.maxAttachmentMb());
		assertEquals(5L * 1024 * 1024, c.maxAttachmentBytes());
		assertFalse(c.toString().contains("secret"));
		assertFalse(c.toString().contains("me@web.de"));
	}

	@Test
	void limitsFromTheEnvironment() {
		MailConfig c = MailConfig.fromEnvironment(Map.of("MAIL_IMAP_HOST", "imap.example.org", "MAIL_IMAP_PORT", "1993",
				"MAIL_USER", "u", "MAIL_PASSWORD", "p", "MAIL_MAX_MESSAGES", "20", "MAIL_MAX_ATTACHMENTS", "3",
				"MAIL_MAX_ATTACHMENT_MB", "10"));
		assertEquals(1993, c.port());
		assertEquals(20, c.maxMessages());
		assertEquals(3, c.maxAttachments());
		assertEquals(10, c.maxAttachmentMb());
	}

	@Test
	void refusesMissingLoginAndWrongNumbers() {
		assertThrows(IllegalArgumentException.class,
				() -> MailConfig.fromEnvironment(Map.of("MAIL_IMAP_HOST", "imap.web.de", "MAIL_USER", "u")));
		assertThrows(IllegalArgumentException.class, () -> MailConfig.fromEnvironment(
				Map.of("MAIL_IMAP_HOST", "imap.web.de", "MAIL_USER", "u", "MAIL_PASSWORD", "p", "MAIL_MAX_MESSAGES", "0")));
		assertThrows(IllegalArgumentException.class, () -> MailConfig.fromEnvironment(
				Map.of("MAIL_IMAP_HOST", "imap.web.de", "MAIL_USER", "u", "MAIL_PASSWORD", "p", "MAIL_IMAP_PORT", "x")));
		assertThrows(IllegalArgumentException.class, () -> MailConfig
			.fromEnvironment(Map.of("MAIL_IMAP_HOST", "imaps://imap.web.de", "MAIL_USER", "u", "MAIL_PASSWORD", "p")));
	}

}
