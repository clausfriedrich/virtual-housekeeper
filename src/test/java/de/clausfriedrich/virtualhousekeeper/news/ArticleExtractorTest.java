package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

class ArticleExtractorTest {

	private static ArticleExtractor.Article page(String name) throws IOException {
		try (InputStream in = ArticleExtractorTest.class.getResourceAsStream("/news/" + name)) {
			return ArticleExtractor.extract(in.readAllBytes(), null, "https://a.example/");
		}
	}

	private static ArticleExtractor.Article html(String html) {
		return ArticleExtractor.extract(html.getBytes(StandardCharsets.UTF_8), "utf-8", "https://a.example/");
	}

	@Test
	void structuredDataComeFirst() throws Exception {
		assertEquals(new ArticleExtractor.Article(TextStatus.COMPLETE, """
				Die neue Brücke über den Fluss wird im Januar gebaut.

				Das teilte die Stadt am Montag mit & nannte erstmals Kosten von zwölf Millionen Euro.""",
				Instant.parse("2026-12-28T08:30:00Z")), page("article-jsonld.html"));
	}

	@Test
	void elseTheParagraphsOfTheArticle() throws Exception {
		assertEquals(new ArticleExtractor.Article(TextStatus.COMPLETE, """
				Die Feuerwehr übte am Sonntag den Ernstfall im alten Hafen der Stadt.
				Viele Helfer
				Rund 200 Einsatzkräfte waren dabei.
				Erster Punkt""", Instant.parse("2026-12-28T07:00:00Z")), page("article-paragraphs.html"));
	}

	@Test
	void behindAPaywallOnlyTheVisibleBeginning() throws Exception {
		assertEquals(new ArticleExtractor.Article(TextStatus.PAYWALL,
				"Der Anfang der Analyse ist für alle frei lesbar und erklärt, worum es in diesem Text überhaupt geht.", null),
				page("article-paywall.html"));
		ArticleExtractor.Article hidden = html("<script type=\"application/ld+json\">{\"@type\":\"NewsArticle\","
				+ "\"isAccessibleForFree\":false}</script><article><p>" + "Wort ".repeat(1000) + "</p></article>");
		assertEquals(TextStatus.PAYWALL, hidden.status());
		assertTrue(hidden.text().length() <= ArticleExtractor.PAYWALL_LENGTH + 2, "the rest is not kept");
	}

	@Test
	void noArticle() {
		assertEquals(TextStatus.ERROR, html("<main><p>Video</p></main>").status());
		assertNull(html("").text());
	}

}
