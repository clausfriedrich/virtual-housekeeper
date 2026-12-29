package de.clausfriedrich.virtualhousekeeper.calendar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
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
		for (List<Property> event : events(text)) {
			CalendarEntry e = entry(event, href, etag, zone);
			if (e != null) {
				result.add(e);
			}
		}
		return result;
	}

	/** The properties of each VEVENT, without those of its alarms. */
	static List<List<Property>> events(String text) {
		List<List<Property>> result = new ArrayList<>();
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
					result.add(event);
					event = null;
				}
			}
			else if (event != null && nested == 0) {
				event.add(p);
			}
		}
		return result;
	}

	/** @return {@code null} for an event without a start */
	static CalendarEntry entry(List<Property> props, String href, String etag, ZoneId zone) {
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

	static boolean isDate(Property p) {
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

	/**
	 * A calendar object with one event. Timed entries are written in {@code zone} with a TZID and a
	 * VTIMEZONE that covers the event, so calendar apps show that zone; a zone that is only an offset
	 * (such as {@code +01:00}) has no name for a TZID, so those entries are written in UTC.
	 */
	static String write(CalendarEntry e, Instant now, ZoneId zone) {
		boolean named = !e.allDay() && !(zone instanceof ZoneOffset);
		StringBuilder sb = new StringBuilder();
		sb.append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//virtual-housekeeper//calendar//EN\r\n");
		if (named) {
			timeZone(sb, zone, e.start(), e.end());
		}
		sb.append("BEGIN:VEVENT\r\n");
		line(sb, "UID:" + e.uid());
		line(sb, "DTSTAMP:" + utc(now));
		if (e.allDay()) {
			line(sb, "DTSTART;VALUE=DATE:" + DATE.format(e.firstDay()));
			line(sb, "DTEND;VALUE=DATE:" + DATE.format(e.endDay()));
		}
		else if (named) {
			line(sb, "DTSTART;TZID=" + zone.getId() + ":" + local(e.start(), zone));
			line(sb, "DTEND;TZID=" + zone.getId() + ":" + local(e.end(), zone));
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

	/**
	 * Changes an event that someone else may have written and keeps everything else of it (place,
	 * alarms, attendees, other properties): only the lines that change are replaced, plus DTSTAMP,
	 * LAST-MODIFIED and SEQUENCE. {@code null} keeps a value. New times are written like
	 * {@link #write}; a VTIMEZONE for {@code zone} is added if the object has none.
	 *
	 * @param times the entry with the new times (all-day or timed), {@code null} to keep them
	 * @throws CalendarException if the object is not exactly one event that does not repeat
	 */
	static String patch(String text, String title, String description, CalendarEntry times, Instant now,
			ZoneId zone) {
		List<String> lines = unfold(text);
		boolean named = times != null && !times.allDay() && !(zone instanceof ZoneOffset);
		int events = 0;
		boolean hasZone = false;
		boolean inZone = false;
		for (String l : lines) {
			Property p = property(l);
			if (p == null) {
				continue;
			}
			if (p.name().equals("BEGIN") && p.value().strip().equalsIgnoreCase("VEVENT")) {
				events++;
			}
			else if (p.name().equals("BEGIN") && p.value().strip().equalsIgnoreCase("VTIMEZONE")) {
				inZone = true;
			}
			else if (p.name().equals("END") && p.value().strip().equalsIgnoreCase("VTIMEZONE")) {
				inZone = false;
			}
			else if (inZone && p.name().equals("TZID") && p.value().strip().replace("\"", "").equals(zone.getId())) {
				hasZone = true;
			}
		}
		if (events != 1) {
			throw new CalendarException("The entry is part of a repeating event; it cannot be changed.");
		}
		StringBuilder sb = new StringBuilder();
		boolean inEvent = false;
		int nested = 0;
		int sequence = 0;
		for (String l : lines) {
			Property p = property(l);
			if (p == null) {
				line(sb, l);
				continue;
			}
			String value = p.value().strip();
			if (p.name().equals("BEGIN")) {
				if (!inEvent && value.equalsIgnoreCase("VEVENT")) {
					if (named && !hasZone) {
						timeZone(sb, zone, times.start(), times.end());
					}
					inEvent = true;
				}
				else if (inEvent) {
					nested++;
				}
				line(sb, l);
				continue;
			}
			if (p.name().equals("END")) {
				if (inEvent && nested > 0) {
					nested--;
				}
				else if (inEvent && value.equalsIgnoreCase("VEVENT")) {
					changedLines(sb, title, description, times, now, zone, named, sequence + 1);
					inEvent = false;
				}
				line(sb, l);
				continue;
			}
			if (!inEvent || nested > 0) {
				line(sb, l);
				continue;
			}
			switch (p.name()) {
				case "RRULE", "RDATE", "RECURRENCE-ID" ->
					throw new CalendarException("The entry is part of a repeating event; it cannot be changed.");
				case "DTSTAMP", "LAST-MODIFIED" -> {
					// written anew
				}
				case "SEQUENCE" -> {
					try {
						sequence = Integer.parseInt(value);
					}
					catch (NumberFormatException e) {
						sequence = 0;
					}
				}
				case "DTSTART", "DTEND", "DURATION" -> {
					if (times == null) {
						line(sb, l);
					}
				}
				case "SUMMARY" -> {
					if (title == null) {
						line(sb, l);
					}
				}
				case "DESCRIPTION" -> {
					if (description == null) {
						line(sb, l);
					}
				}
				default -> line(sb, l);
			}
		}
		return sb.toString();
	}

	private static void changedLines(StringBuilder sb, String title, String description, CalendarEntry times,
			Instant now, ZoneId zone, boolean named, int sequence) {
		line(sb, "DTSTAMP:" + utc(now));
		line(sb, "LAST-MODIFIED:" + utc(now));
		line(sb, "SEQUENCE:" + sequence);
		if (times != null && times.allDay()) {
			line(sb, "DTSTART;VALUE=DATE:" + DATE.format(times.firstDay()));
			line(sb, "DTEND;VALUE=DATE:" + DATE.format(times.endDay()));
		}
		else if (times != null && named) {
			line(sb, "DTSTART;TZID=" + zone.getId() + ":" + local(times.start(), zone));
			line(sb, "DTEND;TZID=" + zone.getId() + ":" + local(times.end(), zone));
		}
		else if (times != null) {
			line(sb, "DTSTART:" + utc(times.start()));
			line(sb, "DTEND:" + utc(times.end()));
		}
		if (title != null) {
			line(sb, "SUMMARY:" + escape(title));
		}
		if (description != null && !description.isEmpty()) {
			line(sb, "DESCRIPTION:" + escape(description));
		}
	}

	/**
	 * A VTIMEZONE with one observance per offset change from the last change before {@code start}
	 * up to {@code end}, each without a repeat rule; a zone without changes gets one observance.
	 */
	private static void timeZone(StringBuilder sb, ZoneId zone, Instant start, Instant end) {
		ZoneRules rules = zone.getRules();
		sb.append("BEGIN:VTIMEZONE\r\n");
		line(sb, "TZID:" + zone.getId());
		ZoneOffsetTransition t = rules.previousTransition(start.plusNanos(1));
		if (t == null) {
			ZoneOffset offset = rules.getOffset(start);
			observance(sb, rules.isDaylightSavings(start), "19700101T000000", offset, offset);
		}
		while (t != null && !t.getInstant().isAfter(end)) {
			observance(sb, rules.isDaylightSavings(t.getInstant()), DATE_TIME.format(t.getDateTimeBefore()),
					t.getOffsetBefore(), t.getOffsetAfter());
			t = rules.nextTransition(t.getInstant());
		}
		sb.append("END:VTIMEZONE\r\n");
	}

	private static void observance(StringBuilder sb, boolean daylight, String start, ZoneOffset from,
			ZoneOffset to) {
		String kind = daylight ? "DAYLIGHT" : "STANDARD";
		sb.append("BEGIN:").append(kind).append("\r\n");
		line(sb, "DTSTART:" + start);
		line(sb, "TZOFFSETFROM:" + offset(from));
		line(sb, "TZOFFSETTO:" + offset(to));
		sb.append("END:").append(kind).append("\r\n");
	}

	/** An offset as iCalendar writes it: {@code +0100}, with seconds only if it has some. */
	static String offset(ZoneOffset o) {
		int total = o.getTotalSeconds();
		int abs = Math.abs(total);
		String s = String.format(Locale.ROOT, "%s%02d%02d", total < 0 ? "-" : "+", abs / 3600, abs / 60 % 60);
		return abs % 60 == 0 ? s : s + String.format(Locale.ROOT, "%02d", abs % 60);
	}

	private static String local(Instant i, ZoneId zone) {
		return DATE_TIME.format(LocalDateTime.ofInstant(i, zone));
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
