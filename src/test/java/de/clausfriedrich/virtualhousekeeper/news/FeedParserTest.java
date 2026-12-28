package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

class FeedParserTest {

	private static byte[] file(String name) throws IOException {
		try (InputStream in = FeedParserTest.class.getResourceAsStream("/news/" + name)) {
			return in.readAllBytes();
		}
	}

	private static byte[] bytes(String xml) {
		return xml.getBytes(StandardCharsets.UTF_8);
	}

	@Test
	void readsRss() throws Exception {
		assertEquals(List.of(
				new FeedParser.Entry("li.100", "Brücke & Tunnel: Bau beginnt", "https://news.example/a",
						"Der Bau beginnt im Januar.", Instant.parse("2026-12-28T03:23:03Z"), Instant.parse("2026-12-28T04:00:00Z")),
				new FeedParser.Entry("https://news.example/b", "Mit Offset", "https://news.example/b", null,
						Instant.parse("2026-12-27T19:00:00Z"), null),
				new FeedParser.Entry("https://news.example/c", "Ohne guid, Zeit nach ISO 8601", "https://news.example/c",
						null, Instant.parse("2026-12-28T05:38:00Z"), null),
				new FeedParser.Entry("https://news.example/d", "Ohne Zeit", "https://news.example/d", null, null, null)),
				FeedParser.parse(file("rss.xml")), "the item without guid and link is left out");
	}

	@Test
	void readsAtom() throws Exception {
		assertEquals(List.of(
				new FeedParser.Entry("urn:1", "Wahl & Ergebnis", "https://atom.example/1", "Kurz gesagt",
						Instant.parse("2026-12-28T04:00:00Z"), Instant.parse("2026-12-28T05:00:00Z")),
				new FeedParser.Entry("urn:2", "a < b", "https://atom.example/2", "Text mit Auszeichnung",
						Instant.parse("2026-12-27T12:00:00Z"), Instant.parse("2026-12-27T12:00:00Z"))),
				FeedParser.parse(file("atom.xml")));
	}

	@Test
	void readsTimes() {
		Instant expected = Instant.parse("2026-12-28T05:51:41Z");
		assertEquals(expected, FeedParser.time("Mon, 28 Dec 2026 05:51:41 -0000"));
		assertEquals(expected, FeedParser.time("Mon, 28 Dec 2026 05:51:41 UT"));
		assertEquals(expected, FeedParser.time("28 Dec 2026 06:51:41 CET"));
		assertEquals(expected, FeedParser.time("Tue, 28 Dec 2026 06:51:41 +0100"), "a wrong weekday does not matter");
		assertNull(FeedParser.time("28.12.2026"));
		assertNull(FeedParser.time(null));
	}

	@Test
	void refusesOtherContent() {
		assertThrows(IllegalArgumentException.class, () -> FeedParser.parse(bytes("<html><body/></html>")));
		assertThrows(IllegalArgumentException.class, () -> FeedParser.parse(bytes("Wartungsarbeiten")));
		assertThrows(IllegalArgumentException.class, () -> FeedParser.parse(new byte[0]));
		assertThrows(IllegalArgumentException.class, () -> FeedParser.parse(bytes("<rss><channel><item>")));
	}

	@Test
	void doesNotResolveExternalEntities() {
		String xml = "<!DOCTYPE rss [<!ENTITY x SYSTEM \"file:///etc/hostname\">]>"
				+ "<rss><channel><item><link>https://a/</link><title>A&x;B</title></item></channel></rss>";
		try {
			List<FeedParser.Entry> entries = FeedParser.parse(bytes(xml));
			assertEquals("AB", entries.getFirst().title());
		}
		catch (IllegalArgumentException e) {
			assertFalse(e.getMessage().isBlank(), "refusing the feed is fine too");
		}
	}

	@Test
	void acceptsEmptyLinesBeforeTheDeclaration() {
		assertEquals(0, FeedParser.parse(bytes("\n\n<?xml version=\"1.0\"?><rss><channel/></rss>")).size());
	}

}
