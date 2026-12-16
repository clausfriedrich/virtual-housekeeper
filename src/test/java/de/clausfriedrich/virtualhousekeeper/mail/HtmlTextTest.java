package de.clausfriedrich.virtualhousekeeper.mail;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HtmlTextTest {

	@Test
	void entitiesAndLines() {
		assertEquals("Grüße & “Zitat” – 5 €\nNeue Zeile",
				HtmlText.toText("Gr&uuml;&szlig;e &amp; &ldquo;Zitat&rdquo; &ndash; 5&nbsp;&euro;<br/>Neue Zeile"));
		assertEquals("A € B ü", HtmlText.toText("A &#8364; B &#xFC;"));
		assertEquals("&unbekannt; bleibt", HtmlText.toText("&unbekannt; bleibt"));
	}

	@Test
	void tablesAndEmptyLines() {
		assertEquals("Name Wert\nA 1", HtmlText.toText(
				"<table><tr><th>Name</th><th>Wert</th></tr><tr><td>A</td><td>1</td></tr></table>"));
		assertEquals("Eins\n\nZwei", HtmlText.toText("<p>Eins</p><p></p><p></p><p></p><p>Zwei</p>"));
	}

	@Test
	void dropsCommentsScriptsAndStylesCaseInsensitive() {
		assertEquals("Text", HtmlText.toText("<STYLE type=x>a{}</STYLE><!-- c\nd --><Script>x</Script>Text"));
	}

}
