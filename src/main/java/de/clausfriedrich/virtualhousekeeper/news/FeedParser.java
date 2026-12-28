package de.clausfriedrich.virtualhousekeeper.news;

import java.io.ByteArrayInputStream;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import de.clausfriedrich.virtualhousekeeper.mail.HtmlText;

/**
 * Reads RSS 2.0 and Atom with the StAX parser of the JDK. DTDs and external entities are switched
 * off, because the content comes from the internet. HTML in titles and summaries becomes plain text.
 */
final class FeedParser {

	/**
	 * An item as delivered.
	 *
	 * @param id        guid or id, else the link; never {@code null}
	 * @param published {@code null} if missing or not readable
	 * @param modified  time of the last change, {@code null} if the feed names none
	 */
	record Entry(String id, String title, String link, String summary, Instant published, Instant modified) {
	}

	private static final String ATOM = "http://www.w3.org/2005/Atom";

	private static final String DUBLIN_CORE = "http://purl.org/dc/elements/1.1/";

	private static final String DUBLIN_CORE_TERMS = "http://purl.org/dc/terms/";

	private static final Pattern WEEKDAY = Pattern.compile("^\\p{L}+\\.?,\\s*");

	/** Zone names of RFC 822 and those of Germany; the formatter knows only GMT and offsets. */
	private static final Map<String, String> ZONES = Map.of("UT", "GMT", "UTC", "GMT", "Z", "GMT", "CET", "+0100",
			"MEZ", "+0100", "CEST", "+0200", "MESZ", "+0200", "EST", "-0500", "EDT", "-0400");

	private FeedParser() {
	}

	/**
	 * Entries with neither id nor link are left out: they could not be recognised again.
	 *
	 * @throws IllegalArgumentException if the content is not a readable RSS 2.0 or Atom feed
	 */
	static List<Entry> parse(byte[] xml) {
		XMLInputFactory factory = XMLInputFactory.newDefaultFactory();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		factory.setProperty(XMLInputFactory.IS_COALESCING, true);
		try {
			XMLStreamReader r = factory.createXMLStreamReader(withoutLeadingSpace(xml));
			while (r.hasNext() && r.next() != XMLStreamConstants.START_ELEMENT) {
				// comments and processing instructions before the root element
			}
			boolean atom = "feed".equals(r.getLocalName()) && ATOM.equals(r.getNamespaceURI());
			if (!atom && !"rss".equals(r.getLocalName())) {
				throw new IllegalArgumentException("neither RSS 2.0 nor Atom, but <" + r.getLocalName() + ">");
			}
			List<Entry> entries = new ArrayList<>();
			while (r.hasNext()) {
				if (r.next() == XMLStreamConstants.START_ELEMENT
						&& (atom ? isAtom(r, "entry") : isPlain(r, "item"))) {
					Entry e = atom ? atomEntry(r) : rssItem(r);
					if (e.id() != null) {
						entries.add(e);
					}
				}
			}
			return entries;
		}
		catch (XMLStreamException e) {
			throw new IllegalArgumentException("not readable as XML (line "
					+ (e.getLocation() == null ? "?" : e.getLocation().getLineNumber()) + ")", e);
		}
	}

	private static Entry rssItem(XMLStreamReader r) throws XMLStreamException {
		String guid = null;
		boolean permaLink = true;
		String title = null;
		String link = null;
		String summary = null;
		Instant published = null;
		Instant dcDate = null;
		Instant modified = null;
		while (r.next() != XMLStreamConstants.END_ELEMENT) {
			if (r.getEventType() != XMLStreamConstants.START_ELEMENT) {
				continue;
			}
			if (isPlain(r, "guid")) {
				permaLink = !"false".equalsIgnoreCase(r.getAttributeValue(null, "isPermaLink"));
				guid = text(r);
			}
			else if (isPlain(r, "title")) {
				title = html(text(r));
			}
			else if (isPlain(r, "link")) {
				link = text(r);
			}
			else if (isPlain(r, "description")) {
				summary = html(text(r));
			}
			else if (isPlain(r, "pubDate")) {
				published = time(text(r));
			}
			else if ("date".equals(r.getLocalName()) && DUBLIN_CORE.equals(r.getNamespaceURI())) {
				dcDate = time(text(r));
			}
			else if ("modified".equals(r.getLocalName()) && DUBLIN_CORE_TERMS.equals(r.getNamespaceURI())) {
				modified = time(text(r));
			}
			else {
				text(r);
			}
		}
		if (link == null && guid != null && permaLink && guid.startsWith("http")) {
			link = guid;
		}
		return new Entry(guid == null ? link : guid, title, link, summary, published == null ? dcDate : published,
				modified);
	}

	private static Entry atomEntry(XMLStreamReader r) throws XMLStreamException {
		String id = null;
		String title = null;
		String link = null;
		String summary = null;
		Instant published = null;
		Instant updated = null;
		while (r.next() != XMLStreamConstants.END_ELEMENT) {
			if (r.getEventType() != XMLStreamConstants.START_ELEMENT) {
				continue;
			}
			if (isAtom(r, "id")) {
				id = text(r);
			}
			else if (isAtom(r, "title")) {
				title = atomText(r);
			}
			else if (isAtom(r, "summary")) {
				summary = atomText(r);
			}
			else if (isAtom(r, "link")) {
				String rel = r.getAttributeValue(null, "rel");
				if (link == null && (rel == null || rel.equals("alternate"))) {
					link = blankToNull(r.getAttributeValue(null, "href"));
				}
				text(r);
			}
			else if (isAtom(r, "published")) {
				published = time(text(r));
			}
			else if (isAtom(r, "updated")) {
				updated = time(text(r));
			}
			else {
				text(r);
			}
		}
		return new Entry(id == null ? link : id, title, link, summary, published == null ? updated : published,
				updated);
	}

	/** Only {@code type="html"} holds escaped HTML; "text" (default) and "xhtml" are taken as they are. */
	private static String atomText(XMLStreamReader r) throws XMLStreamException {
		boolean html = "html".equals(r.getAttributeValue(null, "type"));
		String text = text(r);
		return html ? html(text) : text == null ? null : text.replaceAll("\\s+", " ");
	}

	/** The text of the current element with all elements in it; stops at its end. */
	private static String text(XMLStreamReader r) throws XMLStreamException {
		StringBuilder text = new StringBuilder();
		int depth = 1;
		while (depth > 0) {
			switch (r.next()) {
				case XMLStreamConstants.START_ELEMENT -> depth++;
				case XMLStreamConstants.END_ELEMENT -> depth--;
				case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE ->
					text.append(r.getText());
				default -> {
					// comments and processing instructions
				}
			}
		}
		return blankToNull(text.toString());
	}

	private static String html(String text) {
		return text == null ? null : blankToNull(HtmlText.toText(text));
	}

	/** Times as in RFC 822 (RSS), or as in ISO 8601 (Atom, and some RSS feeds). */
	static Instant time(String text) {
		if (text == null) {
			return null;
		}
		try {
			if (Character.isDigit(text.charAt(0)) && text.indexOf('T') == 10) {
				return OffsetDateTime.parse(text).toInstant();
			}
			// The weekday is left out: a wrong one would make the date unreadable.
			String s = WEEKDAY.matcher(text).replaceFirst("").replaceAll("\\s+", " ");
			int space = s.lastIndexOf(' ');
			String zone = s.substring(space + 1);
			s = s.substring(0, space + 1) + ZONES.getOrDefault(zone.toUpperCase(Locale.ROOT), zone);
			return DateTimeFormatter.RFC_1123_DATE_TIME.parse(s, Instant::from);
		}
		catch (DateTimeException e) {
			return null;
		}
	}

	private static boolean isPlain(XMLStreamReader r, String name) {
		return name.equals(r.getLocalName()) && (r.getNamespaceURI() == null || r.getNamespaceURI().isEmpty());
	}

	private static boolean isAtom(XMLStreamReader r, String name) {
		return name.equals(r.getLocalName()) && ATOM.equals(r.getNamespaceURI());
	}

	/** Some servers send empty lines before the XML declaration, which the parser refuses. */
	private static ByteArrayInputStream withoutLeadingSpace(byte[] xml) {
		int start = 0;
		while (start < xml.length && (xml[start] == ' ' || xml[start] == '\n' || xml[start] == '\r' || xml[start] == '\t')) {
			start++;
		}
		return new ByteArrayInputStream(xml, start, xml.length - start);
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
