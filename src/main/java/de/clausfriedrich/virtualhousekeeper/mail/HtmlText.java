package de.clausfriedrich.virtualhousekeeper.mail;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the HTML of a mail or a news feed into plain text. Comments, scripts, styles and the head are dropped;
 * all other text is kept, also text the HTML hides (e.g. white on white or {@code display:none}):
 * as plain text it is as visible as the rest.
 */
public final class HtmlText {

	private static final Pattern DROPPED = Pattern.compile(
			"<!--.*?-->|<(script|style|head|title|template)\\b[^>]*>.*?</\\1\\s*>|<!\\[CDATA\\[.*?]]>|<!DOCTYPE[^>]*>",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private static final Pattern BREAK = Pattern.compile(
			"<\\s*(br|/p|/div|/tr|/h[1-6]|/table|/blockquote|/ul|/ol|hr)\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern ITEM = Pattern.compile("<\\s*li\\b[^>]*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern CELL = Pattern.compile("<\\s*/t[dh]\\s*>", Pattern.CASE_INSENSITIVE);

	private static final Pattern TAG = Pattern.compile("<[^>]*>", Pattern.DOTALL);

	private static final Pattern ENTITY = Pattern.compile("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});");

	private static final Map<String, String> NAMED = Map.ofEntries(Map.entry("nbsp", " "), Map.entry("amp", "&"),
			Map.entry("lt", "<"), Map.entry("gt", ">"), Map.entry("quot", "\""), Map.entry("apos", "'"),
			Map.entry("auml", "ä"), Map.entry("ouml", "ö"), Map.entry("uuml", "ü"), Map.entry("Auml", "Ä"),
			Map.entry("Ouml", "Ö"), Map.entry("Uuml", "Ü"), Map.entry("szlig", "ß"), Map.entry("euro", "€"),
			Map.entry("eacute", "é"), Map.entry("egrave", "è"), Map.entry("agrave", "à"), Map.entry("ccedil", "ç"),
			Map.entry("ndash", "–"), Map.entry("mdash", "—"), Map.entry("hellip", "…"), Map.entry("bull", "•"),
			Map.entry("laquo", "«"), Map.entry("raquo", "»"), Map.entry("bdquo", "„"), Map.entry("ldquo", "“"),
			Map.entry("rdquo", "”"), Map.entry("lsquo", "‘"), Map.entry("rsquo", "’"), Map.entry("copy", "©"),
			Map.entry("reg", "®"), Map.entry("trade", "™"), Map.entry("shy", ""), Map.entry("zwnj", ""),
			Map.entry("zwj", ""));

	private HtmlText() {
	}

	public static String toText(String html) {
		String s = DROPPED.matcher(html).replaceAll(" ");
		s = BREAK.matcher(s).replaceAll("\n");
		s = ITEM.matcher(s).replaceAll("\n- ");
		s = CELL.matcher(s).replaceAll(" \t");
		s = TAG.matcher(s).replaceAll("");
		s = entities(s);
		StringBuilder out = new StringBuilder();
		for (String line : s.split("\r?\n", -1)) {
			out.append(line.replaceAll("[ \\t\\u00A0\\u200B]+", " ").strip()).append('\n');
		}
		return out.toString().replaceAll("\n{3,}", "\n\n").strip();
	}

	private static String entities(String s) {
		Matcher m = ENTITY.matcher(s);
		StringBuilder sb = new StringBuilder();
		while (m.find()) {
			String name = m.group(1);
			String replacement;
			if (name.startsWith("#")) {
				try {
					int cp = name.length() > 1 && (name.charAt(1) == 'x' || name.charAt(1) == 'X')
							? Integer.parseInt(name.substring(2), 16) : Integer.parseInt(name.substring(1));
					replacement = Character.isValidCodePoint(cp) && cp != 0 ? Character.toString(cp) : "";
				}
				catch (NumberFormatException e) {
					replacement = m.group();
				}
			}
			else {
				String v = NAMED.get(name);
				if (v == null) {
					v = NAMED.get(name.toLowerCase(Locale.ROOT));
				}
				replacement = v == null ? m.group() : v;
			}
			m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
		}
		m.appendTail(sb);
		return sb.toString();
	}

}
