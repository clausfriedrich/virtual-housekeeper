package de.clausfriedrich.virtualhousekeeper.calendar;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeSet;

import org.dmfs.rfc5545.DateTime;
import org.dmfs.rfc5545.recur.InvalidRecurrenceRuleException;
import org.dmfs.rfc5545.recur.RecurrenceRule;
import org.dmfs.rfc5545.recur.RecurrenceRuleIterator;

/**
 * Reads a whole calendar file (ICS) and gives its entries in a range of days. Unlike a CalDAV server,
 * which expands repeating events itself, a file holds their rule: RRULE, RDATE, EXDATE and changed
 * single dates (RECURRENCE-ID) are evaluated here. Cancelled events are left out.
 */
final class FeedCalendar {

	/** Dates looked at per repeating event, against rules that repeat every second. */
	private static final int MAX_STEPS = 200_000;

	/** Entries of one feed in the range. */
	static final int MAX_ENTRIES = 5_000;

	private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

	/** @param skipped events that could not be read */
	record Result(List<CalendarEntry> entries, int skipped) {
	}

	private FeedCalendar() {
	}

	/** The text of the file: UTF-8, or Windows-1252 if it is not valid UTF-8. */
	static String decode(byte[] body) {
		String text;
		try {
			text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
		}
		catch (CharacterCodingException e) {
			text = new String(body, Charset.forName("windows-1252"));
		}
		return text.startsWith("\uFEFF") ? text.substring(1) : text;
	}

	/**
	 * The entries that touch the days {@code from} to {@code to} (both inclusive), sorted by start.
	 *
	 * @throws CalendarException if the text is not a calendar
	 */
	static Result read(String text, LocalDate from, LocalDate to, ZoneId zone) {
		if (!text.stripLeading().regionMatches(true, 0, "BEGIN:VCALENDAR", 0, 15)) {
			throw new CalendarException("the address does not give a calendar file (ICS)");
		}
		List<List<ICal.Property>> events = ICal.events(text);
		Set<String> changed = new HashSet<>();
		for (List<ICal.Property> event : events) {
			ICal.Property id = first(event, "RECURRENCE-ID");
			if (id != null) {
				try {
					changed.add(key(uid(event), id, zone));
				}
				catch (RuntimeException e) {
					// counted as skipped below if the event itself cannot be read either
				}
			}
		}
		List<CalendarEntry> result = new ArrayList<>();
		int skipped = 0;
		for (List<ICal.Property> event : events) {
			ICal.Property status = first(event, "STATUS");
			if (status != null && "CANCELLED".equalsIgnoreCase(status.value().strip())) {
				continue;
			}
			try {
				CalendarEntry e = ICal.entry(event, null, null, zone);
				if (e == null) {
					skipped++;
					continue;
				}
				for (CalendarEntry one : occurrences(event, e, from, to, zone, changed)) {
					if (touches(one, from, to, zone)) {
						result.add(one);
					}
				}
			}
			catch (RuntimeException | InvalidRecurrenceRuleException e) {
				skipped++;
			}
			if (result.size() > MAX_ENTRIES) {
				throw new CalendarException("more than " + MAX_ENTRIES + " entries");
			}
		}
		result.sort(order(zone));
		return new Result(List.copyOf(result), skipped);
	}

	/** By start; on the same day all-day entries first. */
	static Comparator<CalendarEntry> order(ZoneId zone) {
		return Comparator.comparing((CalendarEntry e) -> start(e, zone))
			.thenComparing(e -> !e.allDay())
			.thenComparing(CalendarEntry::title);
	}

	private static Instant start(CalendarEntry e, ZoneId zone) {
		return e.allDay() ? e.firstDay().atStartOfDay(zone).toInstant() : e.start();
	}

	private static boolean touches(CalendarEntry e, LocalDate from, LocalDate to, ZoneId zone) {
		if (e.allDay()) {
			return !e.firstDay().isAfter(to) && e.endDay().isAfter(from);
		}
		Instant first = from.atStartOfDay(zone).toInstant();
		return e.start().isBefore(to.plusDays(1).atStartOfDay(zone).toInstant())
				&& (e.end().isAfter(first) || !e.start().isBefore(first));
	}

	private static List<CalendarEntry> occurrences(List<ICal.Property> event, CalendarEntry e, LocalDate from,
			LocalDate to, ZoneId zone, Set<String> changed) throws InvalidRecurrenceRuleException {
		ICal.Property rule = first(event, "RRULE");
		boolean moved = first(event, "RECURRENCE-ID") != null;
		if (moved || rule == null && first(event, "RDATE") == null) {
			return List.of(e);
		}
		// Repeats keep their local time across the change to summer time, in the zone of the event.
		ZoneId own = zoneOf(first(event, "DTSTART"), zone);
		LocalDateTime start = e.allDay() ? e.firstDay().atStartOfDay() : LocalDateTime.ofInstant(e.start(), own);
		Set<String> without = new HashSet<>();
		for (ICal.Property p : event) {
			if (p.name().equals("EXDATE")) {
				for (ICal.Property single : split(p)) {
					without.add(point(single, zone));
				}
			}
		}
		Set<LocalDateTime> starts = new TreeSet<>();
		starts.add(start);
		for (ICal.Property p : event) {
			if (p.name().equals("RDATE")) {
				for (ICal.Property single : split(p)) {
					starts.add(ICal.isDate(single) ? LocalDate.parse(single.value(), DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay()
							: LocalDateTime.ofInstant(ICal.instant(single, zone), own));
				}
			}
		}
		if (rule != null) {
			repeat(rule.value(), start, length(e), from, to, own, zone, starts);
		}
		List<CalendarEntry> result = new ArrayList<>();
		for (LocalDateTime s : starts) {
			String point = e.allDay() ? s.toLocalDate().toString() : s.atZone(own).toInstant().toString();
			if (without.contains(point) || changed.contains(e.uid() + "\n" + point)) {
				continue;
			}
			if (e.allDay()) {
				LocalDate day = s.toLocalDate();
				result.add(new CalendarEntry(e.uid(), null, null, e.title(), e.description(), true, day,
						day.plusDays(ChronoUnit.DAYS.between(e.firstDay(), e.endDay())), null, null, true));
			}
			else {
				Instant at = s.atZone(own).toInstant();
				result.add(new CalendarEntry(e.uid(), null, null, e.title(), e.description(), false, null, null, at,
						at.plus(Duration.between(e.start(), e.end())), true));
			}
		}
		return result;
	}

	private static Duration length(CalendarEntry e) {
		return e.allDay() ? Duration.ofDays(ChronoUnit.DAYS.between(e.firstDay(), e.endDay()))
				: Duration.between(e.start(), e.end());
	}

	/** Adds the starts of the rule that can touch the range. Calculated on local times, written as UTC. */
	private static void repeat(String text, LocalDateTime start, Duration length, LocalDate from, LocalDate to,
			ZoneId own, ZoneId zone, Set<LocalDateTime> starts) throws InvalidRecurrenceRuleException {
		// The library insists that UNTIL has the same type as the start, which many files get wrong.
		LocalDateTime until = null;
		StringBuilder rule = new StringBuilder();
		for (String part : text.strip().split(";")) {
			if (part.toUpperCase(Locale.ROOT).startsWith("UNTIL=")) {
				ICal.Property p = new ICal.Property("UNTIL", Map.of(), part.substring(6).strip());
				until = ICal.isDate(p)
						? LocalDate.parse(p.value(), DateTimeFormatter.BASIC_ISO_DATE).atTime(LocalTime.MAX)
						: LocalDateTime.ofInstant(ICal.instant(p, own), own);
			}
			else if (!part.isBlank()) {
				rule.append(rule.isEmpty() ? "" : ";").append(part.strip());
			}
		}
		// A day of margin on both sides: the zone of the event may differ from the one of the range.
		LocalDateTime earliest = from.minusDays(1).atStartOfDay().minus(length);
		LocalDateTime latest = to.plusDays(2).atStartOfDay();
		RecurrenceRule recurrence = new RecurrenceRule(rule.toString(), RecurrenceRule.RfcMode.RFC5545_LAX);
		RecurrenceRuleIterator dates = recurrence
			.iterator(new DateTime(UTC, start.toInstant(ZoneOffset.UTC).toEpochMilli()));
		if (recurrence.getCount() == null && earliest.isAfter(start)) {
			dates.fastForward(earliest.toInstant(ZoneOffset.UTC).toEpochMilli());
		}
		for (int i = 0; dates.hasNext(); i++) {
			if (i > MAX_STEPS || starts.size() > MAX_ENTRIES) {
				throw new CalendarException("repeats too often");
			}
			LocalDateTime next = LocalDateTime.ofInstant(Instant.ofEpochMilli(dates.nextMillis()), ZoneOffset.UTC);
			if (next.isAfter(latest) || until != null && next.isAfter(until)) {
				return;
			}
			if (!next.isBefore(earliest)) {
				starts.add(next);
			}
		}
	}

	private static ZoneId zoneOf(ICal.Property start, ZoneId zone) {
		if (start.value().strip().endsWith("Z")) {
			return ZoneOffset.UTC;
		}
		String tzid = start.params().get("TZID");
		try {
			return tzid == null ? zone : ZoneId.of(tzid.replace("\"", ""));
		}
		catch (RuntimeException e) {
			return zone; // as ICal.instant
		}
	}

	/** One property per value of a list such as {@code EXDATE:20270101,20270201}; of a period its start. */
	private static List<ICal.Property> split(ICal.Property p) {
		List<ICal.Property> result = new ArrayList<>();
		for (String value : p.value().split(",")) {
			if (!value.isBlank()) {
				result.add(new ICal.Property(p.name(), p.params(), value.strip().split("/")[0]));
			}
		}
		return result;
	}

	private static String key(String uid, ICal.Property id, ZoneId zone) {
		return uid + "\n" + point(id, zone);
	}

	private static String point(ICal.Property p, ZoneId zone) {
		return ICal.isDate(p) ? LocalDate.parse(p.value().strip(), DateTimeFormatter.BASIC_ISO_DATE).toString()
				: ICal.instant(p, zone).toString();
	}

	private static String uid(List<ICal.Property> event) {
		ICal.Property uid = first(event, "UID");
		return uid == null ? "" : uid.value();
	}

	private static ICal.Property first(List<ICal.Property> event, String name) {
		return event.stream().filter(p -> p.name().equals(name)).findFirst().orElse(null);
	}

}
