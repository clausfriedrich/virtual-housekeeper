package de.clausfriedrich.virtualhousekeeper.news;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.jsoup.select.Selector.SelectorParseException;

import de.clausfriedrich.virtualhousekeeper.mail.HtmlText;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Takes the text of an article out of its page: from the structured data (JSON-LD, {@code articleBody}), else
 * from the paragraphs of the article area.
 * <p>
 * If the page says that the article is not free ({@code isAccessibleForFree}), only the beginning of the visible
 * paragraphs is kept: some sites deliver the full text hidden in the page, and that is not used.
 */
final class ArticleExtractor {

	/**
	 * @param status   {@link TextStatus#COMPLETE}, {@link TextStatus#PAYWALL} or {@link TextStatus#ERROR}
	 * @param text     {@code null} if none was found
	 * @param modified last change named by the page, {@code null} if none
	 */
	record Article(TextStatus status, String text, Instant modified) {
	}

	/** What the structured data of a page say. */
	private static final class Metadata {

		private String body;

		private boolean paid;

		private final Set<String> paidParts = new HashSet<>();

		private Instant modified;

	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** A shorter text is not taken for an article. */
	static final int MIN_LENGTH = 80;

	/** Most of an article that is not free. */
	static final int PAYWALL_LENGTH = 1500;

	/** Tried in this order. */
	private static final List<String> AREAS = List.of("[itemprop=articleBody]", "article", "main, [role=main]");

	private static final String NOT_TEXT = "script, style, noscript, template, nav, aside, footer, form, button, figure, "
			+ "iframe, svg, dialog, [hidden], [aria-hidden=true], [class*=teaser], [class*=related], [class*=newsletter], "
			+ "[class*=recommend], [class*=comment], [class*=share], [class*=sharing], [class*=breadcrumb]";

	private ArticleExtractor() {
	}

	/**
	 * @param charset from the HTTP header, {@code null} if it names none
	 */
	static Article extract(byte[] html, String charset, String url) {
		Document page;
		try {
			page = Jsoup.parse(new ByteArrayInputStream(html), charset, url);
		}
		catch (IOException e) {
			return new Article(TextStatus.ERROR, null, null);
		}
		Metadata data = metadata(page);
		if (data.paid) {
			data.paidParts.forEach(css -> remove(page, css));
			String start = paragraphs(page);
			return new Article(TextStatus.PAYWALL, start == null ? null : beginning(start), data.modified);
		}
		String text = data.body != null && data.body.length() >= MIN_LENGTH ? data.body : paragraphs(page);
		return text == null || text.length() < MIN_LENGTH ? new Article(TextStatus.ERROR, null, data.modified)
				: new Article(TextStatus.COMPLETE, text, data.modified);
	}

	// ---------------------------------------------------------------------------------- structured data

	private static Metadata metadata(Document page) {
		Metadata data = new Metadata();
		for (Element script : page.select("script[type=application/ld+json]")) {
			try {
				read(JSON.readTree(script.data()), data, 0);
			}
			catch (JacksonException e) {
				// one broken block does not spoil the others
			}
		}
		Element tier = page.selectFirst("meta[property=article:content_tier]");
		if (tier != null && tier.attr("content").equalsIgnoreCase("locked")) {
			data.paid = true;
		}
		if (data.modified == null) {
			Element modified = page.selectFirst("meta[property=article:modified_time]");
			data.modified = modified == null ? null : time(modified.attr("content"));
		}
		return data;
	}

	/** Looks for articles at any level, e.g. in {@code @graph} or a list. */
	private static void read(JsonNode node, Metadata data, int depth) {
		if (depth > 8) {
			return;
		}
		if (node.isObject() && isArticle(node.path("@type"))) {
			String body = plain(node.path("articleBody").asString(""));
			if (body != null && (data.body == null || body.length() > data.body.length())) {
				data.body = body;
			}
			data.paid |= isFalse(node.path("isAccessibleForFree"));
			JsonNode parts = node.path("hasPart");
			for (JsonNode part : parts.isArray() ? parts : List.of(parts)) {
				if (isFalse(part.path("isAccessibleForFree"))) {
					data.paid = true;
					String css = part.path("cssSelector").asString("");
					if (!css.isBlank()) {
						data.paidParts.add(css);
					}
				}
			}
			Instant modified = time(node.path("dateModified").asString(""));
			if (modified != null && (data.modified == null || modified.isAfter(data.modified))) {
				data.modified = modified;
			}
			return;
		}
		if (node.isObject() || node.isArray()) {
			for (JsonNode child : node) {
				read(child, data, depth + 1);
			}
		}
	}

	/** {@code NewsArticle}, {@code ReportageNewsArticle}, {@code LiveBlogPosting} and so on. */
	private static boolean isArticle(JsonNode type) {
		if (type.isArray()) {
			for (JsonNode t : type) {
				if (isArticle(t)) {
					return true;
				}
			}
			return false;
		}
		String name = type.asString("");
		return name.endsWith("Article") || name.endsWith("BlogPosting");
	}

	private static boolean isFalse(JsonNode value) {
		return value.isBoolean() ? !value.asBoolean() : value.asString("").toLowerCase(Locale.ROOT).endsWith("false");
	}

	private static Instant time(String text) {
		try {
			return text.isBlank() ? null : OffsetDateTime.parse(text.strip()).toInstant();
		}
		catch (DateTimeException e) {
			return null;
		}
	}

	private static String plain(String text) {
		String t = HtmlText.toText(text);
		return t.isBlank() ? null : t;
	}

	// ---------------------------------------------------------------------------------- paragraphs

	/** The text of the area with the most text, a line break between the paragraphs; {@code null} if none. */
	private static String paragraphs(Document page) {
		page.select(NOT_TEXT).remove();
		for (String area : AREAS) {
			String longest = null;
			for (Element e : page.select(area)) {
				String text = paragraphs(e);
				if (longest == null || text.length() > longest.length()) {
					longest = text;
				}
			}
			if (longest != null && longest.length() >= MIN_LENGTH) {
				return longest;
			}
		}
		return null;
	}

	private static String paragraphs(Element area) {
		List<String> lines = new ArrayList<>();
		Elements blocks = area.select("p, h2, h3, li:not(:has(p))");
		for (Element block : blocks) {
			String text = block.text().strip();
			// A line that is only a link leads to another article
			boolean onlyLink = !text.isEmpty() && block.select("a").text().strip().equals(text);
			if (!text.isEmpty() && !onlyLink) {
				lines.add(text);
			}
		}
		// Headings with nothing below them belong to removed parts
		while (!lines.isEmpty() && blocks.last() != null && blocks.last().tagName().startsWith("h")
				&& lines.getLast().equals(blocks.last().text().strip())) {
			lines.removeLast();
			blocks.remove(blocks.size() - 1);
		}
		return String.join("\n", lines);
	}

	private static void remove(Document page, String css) {
		try {
			page.select(css).remove();
		}
		catch (SelectorParseException e) {
			// not a selector that jsoup knows; the length limit remains
		}
	}

	private static String beginning(String text) {
		if (text.length() <= PAYWALL_LENGTH) {
			return text;
		}
		int end = text.lastIndexOf(' ', PAYWALL_LENGTH);
		return text.substring(0, end < 0 ? PAYWALL_LENGTH : end) + " …";
	}

}
