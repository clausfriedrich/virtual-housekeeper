package de.clausfriedrich.virtualhousekeeper.contacts;

import java.time.DateTimeException;
import java.time.MonthDay;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.contacts.ContactDate.Kind;

/**
 * Takes the name and the yearly dates out of vCards (3.0 as iCloud writes them, and 4.0) and
 * nothing else: {@code FN} (or {@code N}) as name, {@code BDAY} as birthday, {@code X-ABDATE}
 * with the label from {@code X-ABLabel} of the same group, and {@code ANNIVERSARY}, as
 * anniversaries. Apple writes the year 1604 (and {@code X-APPLE-OMIT-YEAR}) when the year is not
 * known; such dates get no year.
 */
public final class VCardDates {

	/** Year Apple writes when the year of a date is not known. */
	static final int UNKNOWN_YEAR = 1604;

	private record Line(String group, String name, Map<String, String> params, String value) {
	}

	private VCardDates() {
	}

	/**
	 * The dates of all vCards in the text. Dates that cannot be read are left out.
	 */
	public static List<ContactDate> parse(String text) {
		List<ContactDate> result = new ArrayList<>();
		List<Line> card = null;
		for (String raw : unfold(text).split("\r?\n|\r")) {
			if (raw.isBlank()) {
				continue;
			}
			Line line = line(raw);
			if (line == null) {
				continue;
			}
			if (line.name().equals("BEGIN") && line.value().equalsIgnoreCase("VCARD")) {
				card = new ArrayList<>();
			}
			else if (line.name().equals("END") && line.value().equalsIgnoreCase("VCARD")) {
				if (card != null) {
					result.addAll(dates(card));
				}
				card = null;
			}
			else if (card != null) {
				card.add(line);
			}
		}
		return result;
	}

	private static List<ContactDate> dates(List<Line> card) {
		String name = name(card);
		List<ContactDate> result = new ArrayList<>();
		if (name == null) {
			return result;
		}
		Map<String, String> labels = new LinkedHashMap<>();
		for (Line l : card) {
			if (l.name().equals("X-ABLABEL") && l.group() != null) {
				labels.put(l.group(), label(unescape(l.value())));
			}
		}
		boolean birthday = false;
		for (Line l : card) {
			switch (l.name()) {
				case "BDAY" -> {
					if (!birthday) {
						ContactDate d = date(name, Kind.BIRTHDAY, null, l);
						if (d != null) {
							result.add(d);
							birthday = true;
						}
					}
				}
				case "X-ABDATE" -> add(result, date(name, Kind.ANNIVERSARY, l.group() == null ? null : labels.get(l.group()), l));
				case "ANNIVERSARY" -> add(result, date(name, Kind.ANNIVERSARY, "Anniversary", l));
				default -> {
					// Everything else of the contact is not read.
				}
			}
		}
		return result;
	}

	private static void add(List<ContactDate> list, ContactDate d) {
		if (d != null) {
			list.add(d);
		}
	}

	private static String name(List<Line> card) {
		for (Line l : card) {
			if (l.name().equals("FN")) {
				String fn = unescape(l.value()).strip();
				if (!fn.isEmpty()) {
					return fn;
				}
			}
		}
		for (Line l : card) {
			if (l.name().equals("N")) {
				List<String> parts = split(l.value(), ';');
				List<String> words = new ArrayList<>();
				// Prefix, given, additional, family, suffix.
				for (int i : new int[] { 3, 1, 2, 0, 4 }) {
					if (i < parts.size()) {
						String p = unescape(parts.get(i)).replace(',', ' ').strip();
						if (!p.isEmpty()) {
							words.add(p);
						}
					}
				}
				if (!words.isEmpty()) {
					return String.join(" ", words);
				}
			}
		}
		return null;
	}

	/** Apple's own labels look like {@code _$!<Anniversary>!$_}; others are the user's text. */
	static String label(String raw) {
		String s = raw.strip();
		if (s.startsWith("_$!<") && s.endsWith(">!$_")) {
			s = s.substring(4, s.length() - 4).strip();
		}
		return s.isEmpty() ? null : s;
	}

	private static ContactDate date(String name, Kind kind, String label, Line l) {
		String v = l.value().strip();
		int t = v.indexOf('T');
		if (t >= 0) {
			v = v.substring(0, t);
		}
		Integer year;
		String monthDay;
		if (v.startsWith("--")) {
			year = null;
			monthDay = v.substring(2).replace("-", "");
		}
		else {
			String digits = v.replace("-", "");
			if (digits.length() != 8) {
				return null;
			}
			try {
				year = Integer.parseInt(digits.substring(0, 4));
			}
			catch (NumberFormatException e) {
				return null;
			}
			monthDay = digits.substring(4);
		}
		if (monthDay.length() != 4) {
			return null;
		}
		MonthDay day;
		try {
			day = MonthDay.of(Integer.parseInt(monthDay.substring(0, 2)), Integer.parseInt(monthDay.substring(2)));
		}
		catch (NumberFormatException | DateTimeException e) {
			return null;
		}
		if (year != null && (year == UNKNOWN_YEAR || l.params().containsKey("X-APPLE-OMIT-YEAR"))) {
			year = null;
		}
		return new ContactDate(name, kind, label, day, year);
	}

	/** Joins folded lines (a line break followed by a space or tab). */
	static String unfold(String text) {
		return text.replaceAll("\r?\n[ \t]|\r[ \t]", "");
	}

	/** Group, name and parameters before the first colon outside quotes, the value after it. */
	private static Line line(String raw) {
		boolean quoted = false;
		int colon = -1;
		for (int i = 0; i < raw.length(); i++) {
			char c = raw.charAt(i);
			if (c == '"') {
				quoted = !quoted;
			}
			else if (c == ':' && !quoted) {
				colon = i;
				break;
			}
		}
		if (colon < 0) {
			return null;
		}
		List<String> head = split(raw.substring(0, colon), ';');
		String full = head.getFirst();
		int dot = full.lastIndexOf('.');
		String group = dot < 0 ? null : full.substring(0, dot).toLowerCase(Locale.ROOT);
		String name = full.substring(dot + 1).toUpperCase(Locale.ROOT);
		Map<String, String> params = new LinkedHashMap<>();
		for (String p : head.subList(1, head.size())) {
			int eq = p.indexOf('=');
			params.put((eq < 0 ? p : p.substring(0, eq)).toUpperCase(Locale.ROOT), eq < 0 ? "" : p.substring(eq + 1));
		}
		return new Line(group, name, params, raw.substring(colon + 1));
	}

	/** Splits at {@code sep} outside quotes and not escaped with a backslash. */
	private static List<String> split(String s, char sep) {
		List<String> parts = new ArrayList<>();
		StringBuilder b = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				b.append(c).append(s.charAt(++i));
			}
			else if (c == '"') {
				quoted = !quoted;
				b.append(c);
			}
			else if (c == sep && !quoted) {
				parts.add(b.toString());
				b.setLength(0);
			}
			else {
				b.append(c);
			}
		}
		parts.add(b.toString());
		return parts;
	}

	static String unescape(String s) {
		StringBuilder b = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char n = s.charAt(++i);
				b.append(n == 'n' || n == 'N' ? '\n' : n);
			}
			else {
				b.append(c);
			}
		}
		return b.toString();
	}

}
