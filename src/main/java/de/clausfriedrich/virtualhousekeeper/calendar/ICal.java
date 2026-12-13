package de.clausfriedrich.virtualhousekeeper.calendar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads and writes the few parts of iCalendar (RFC 5545) the housekeeper needs: the VEVENTs of a
 * calendar object with UID, SUMMARY, DESCRIPTION, DTSTART, DTEND or DURATION. Times with a TZID
 * are read in that zone (in {@code zone} if it is unknown), floating times in {@code zone}.
 * Alarms and other components are skipped.
 */
final class ICal {

	private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;

	private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");

	private ICal() {
	}

	/** A property line: name, parameters (upper-case names) and value. */
	record Property(String name, Map<String, String> params, String value) {
	}

	/**
	 * The events of a calendar object.
	 *
	 * @throws IllegalArgumentException if a date cannot be read
	 */
	static List<CalendarEntry> parse(String text, String href, String etag, ZoneId zone) {
		List<CalendarEntry> result = new ArrayList<>();
		List<Property> event = null;
		int nested = 0;
		for (String line : unfold(text)) {
			Property p = property(line);
			if (p == null) {
				continue;
			}
			if (p.name().equals("BEGIN")) {
				if (event == null && p.value().equalsIgnoreCase("VEVENT")) {
					event = new ArrayList<>();
				}
				else if (event != null) {
					nested++;
				}
			}
			else if (p.name().equals("END")) {
				if (event != null && nested > 0) {
					nested--;
				}
				else if (event != null && p.value().equalsIgnoreCase("VEVENT")) {
					CalendarEntry e = entry(event, href, etag, zone);
					if (e != null) {
						result.add(e);
					}
					event = null;
				}
			}
			else if (event != null && nested == 0) {
				event.add(p);
			}
		}
		return result;
	}

	private static CalendarEntry entry(List<Property> props, String href, String etag, ZoneId zone) {
		Map<String, Property> first = new HashMap<>();
		for (Property p : props) {
			first.putIfAbsent(p.name(), p);
		}
		Property dtStart = first.get("DTSTART");
		if (dtStart == null) {
			return null;
		}
		String uid = value(first, "UID");
		String title = unescape(value(first, "SUMMARY")).strip();
		String description = unescape(value(first, "DESCRIPTION"));
		boolean recurring = first.containsKey("RRULE") || first.containsKey("RECURRENCE-ID")
				|| first.containsKey("RDATE");
		Property dtEnd = first.get("DTEND");
		Property duration = first.get("DURATION");
		if (isDate(dtStart)) {
			LocalDate start = LocalDate.parse(dtStart.value().strip(), DATE);
			LocalDate end = dtEnd != null ? LocalDate.parse(dtEnd.value().strip(), DATE)
					: duration != null ? start.plus(period(duration.value())) : start.plusDays(1);
			if (!end.isAfter(start)) {
				end = start.plusDays(1);
			}
			return new CalendarEntry(uid, href, etag, title, description, true, start, end, null, null, recurring);
		}
		Instant start = instant(dtStart, zone);
		Instant end = dtEnd != null ? instant(dtEnd, zone)
				: duration != null ? start.plus(duration(duration.value())) : start;
		return new CalendarEntry(uid, href, etag, title, description, false, null, null, start, end, recurring);
	}

	private static boolean isDate(Property p) {
		return "DATE".equalsIgnoreCase(p.params().get("VALUE")) || p.value().strip().length() == 8;
	}

	static Instant instant(Property p, ZoneId zone) {
		String v = p.value().strip();
		if (v.endsWith("Z")) {
			return LocalDateTime.parse(v.substring(0, v.length() - 1), DATE_TIME).toInstant(ZoneOffset.UTC);
		}
		ZoneId z = zone;
		String tzid = p.params().get("TZID");
		if (tzid != null) {
			try {
				z = ZoneId.of(tzid.replace("\"", ""));
			}
			catch (RuntimeException e) {
				// unknown name, e.g. a Windows zone: the housekeeper's zone
			}
		}
		return LocalDateTime.parse(v, DATE_TIME).atZone(z).toInstant();
	}

	/** A duration like {@code PT1H30M}, {@code P1D} or {@code P1W}. */
	static Duration duration(String value) {
		String v = value.strip().toUpperCase(Locale.ROOT);
		boolean negative = v.startsWith("-");
		v = v.replaceFirst("^[+-]", "");
		Duration d = v.endsWith("W") ? Duration.ofDays(7L * Long.parseLong(v.substring(1, v.length() - 1)))
				: Duration.parse(v);
		return negative ? d.negated() : d;
	}

	private static Period period(String value) {
		return Period.ofDays((int) duration(value).toDays());
	}

	private static String value(Map<String, Property> props, String name) {
		Property p = props.get(name);
		return p == null ? "" : p.value();
	}

	/** Joins continuation lines (starting with a space or tab) to their line. */
	static List<String> unfold(String text) {
		List<String> lines = new ArrayList<>();
		for (String raw : text.split("\r?\n")) {
			if ((raw.startsWith(" ") || raw.startsWith("\t")) && !lines.isEmpty()) {
				lines.set(lines.size() - 1, lines.getLast() + raw.substring(1));
			}
			else if (!raw.isEmpty()) {
				lines.add(raw);
			}
		}
		return lines;
	}

	/** Splits {@code NAME;PARAM=x;PARAM2="y:z":value}; {@code null} for a line without a colon. */
	static Property property(String line) {
		int colon = -1;
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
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
		String[] head = line.substring(0, colon).split(";");
		Map<String, String> params = new HashMap<>();
		for (int i = 1; i < head.length; i++) {
			int eq = head[i].indexOf('=');
			if (eq > 0) {
				params.put(head[i].substring(0, eq).toUpperCase(Locale.ROOT), head[i].substring(eq + 1));
			}
		}
		return new Property(head[0].toUpperCase(Locale.ROOT), params, line.substring(colon + 1));
	}

	static String unescape(String s) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\' && i + 1 < s.length()) {
				char n = s.charAt(++i);
				sb.append(n == 'n' || n == 'N' ? '\n' : n);
			}
			else {
				sb.append(c);
			}
		}
		return sb.toString();
	}

	static String escape(String s) {
		return s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\\n")
			.replace("\n", "\\n");
	}

	/** A calendar object with one event. Timed entries are written in UTC. */
	static String write(CalendarEntry e, Instant now) {
		StringBuilder sb = new StringBuilder();
		sb.append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//virtual-housekeeper//calendar//EN\r\n");
		sb.append("BEGIN:VEVENT\r\n");
		line(sb, "UID:" + e.uid());
		line(sb, "DTSTAMP:" + utc(now));
		if (e.allDay()) {
			line(sb, "DTSTART;VALUE=DATE:" + DATE.format(e.firstDay()));
			line(sb, "DTEND;VALUE=DATE:" + DATE.format(e.endDay()));
		}
		else {
			line(sb, "DTSTART:" + utc(e.start()));
			line(sb, "DTEND:" + utc(e.end()));
		}
		line(sb, "SUMMARY:" + escape(e.title()));
		if (!e.description().isEmpty()) {
			line(sb, "DESCRIPTION:" + escape(e.description()));
		}
		sb.append("END:VEVENT\r\nEND:VCALENDAR\r\n");
		return sb.toString();
	}

	private static String utc(Instant i) {
		return DATE_TIME.format(LocalDateTime.ofInstant(i, ZoneOffset.UTC)) + "Z";
	}

	/** Folds a line at 74 characters (code points, so no character is cut). */
	private static void line(StringBuilder sb, String line) {
		int count = 0;
		for (int i = 0; i < line.length();) {
			int cp = line.codePointAt(i);
			if (count == 74) {
				sb.append("\r\n ");
				count = 1;
			}
			sb.appendCodePoint(cp);
			count++;
			i += Character.charCount(cp);
		}
		sb.append("\r\n");
	}

}
