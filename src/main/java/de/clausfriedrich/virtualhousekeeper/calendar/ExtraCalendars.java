package de.clausfriedrich.virtualhousekeeper.calendar;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendarConfig.Access;

/**
 * The further calendars (see {@link ExtraCalendarConfig}): read on request for days from
 * {@link #DAYS_BACK} days ago to {@link #DAYS_AHEAD} days ahead, written where the configuration
 * allows it. They are kept apart from the {@link CalendarService} and switch nothing.
 */
public final class ExtraCalendars {

	private static final Logger log = LoggerFactory.getLogger(ExtraCalendars.class);

	/** Readable days before today. */
	public static final int DAYS_BACK = 28;

	/** Readable days after today. */
	public static final int DAYS_AHEAD = 28;

	/** A further calendar. */
	public record Calendar(String name, Access access, ExtraCalendarClient client) {
	}

	/** The entries of one calendar, or why it could not be read. */
	public record Read(String calendar, Access access, List<CalendarEntry> entries, String error) {
	}

	/** What {@link #read} found. */
	public record Result(LocalDate from, LocalDate to, boolean limited, List<Read> calendars) {
	}

	private final Map<String, Calendar> calendars = new LinkedHashMap<>();

	private final Clock clock;

	private final ZoneId zone;

	public ExtraCalendars(ExtraCalendarConfig config, Function<String, ExtraCalendarClient> clients, Clock clock,
			ZoneId zone) {
		config.calendars().forEach((name, access) -> calendars.put(name, new Calendar(name, access, clients.apply(name))));
		this.clock = clock;
		this.zone = zone;
	}

	/** With a CalDAV client per calendar that uses the login of {@code base}. */
	public static ExtraCalendars connect(ExtraCalendarConfig config, CalendarConfig base, ZoneId zone) {
		return new ExtraCalendars(config,
				name -> new HttpCalDavClient(new CalendarConfig(base.url(), base.user(), base.password(), name), zone),
				Clock.systemUTC(), zone);
	}

	public boolean enabled() {
		return !calendars.isEmpty();
	}

	public List<Calendar> calendars() {
		return List.copyOf(calendars.values());
	}

	public boolean anyMayWrite() {
		return calendars.values().stream().anyMatch(c -> c.access().mayWrite());
	}

	public boolean anyMayDelete() {
		return calendars.values().stream().anyMatch(c -> c.access().mayDelete());
	}

	public ZoneId zone() {
		return zone;
	}

	public LocalDate today() {
		return LocalDate.ofInstant(clock.instant(), zone);
	}

	public LocalDate firstReadableDay() {
		return today().minusDays(DAYS_BACK);
	}

	public LocalDate lastReadableDay() {
		return today().plusDays(DAYS_AHEAD);
	}

	/**
	 * The entries of the days {@code from} to {@code to} (both inclusive), limited to the readable
	 * days, sorted by start. A calendar that cannot be read is reported with its error.
	 *
	 * @param names the calendars to read, {@code null} or empty for all
	 * @throws IllegalArgumentException if a name is unknown, {@code to} is before {@code from} or
	 *                                  the days lie outside the readable days
	 */
	public Result read(List<String> names, LocalDate from, LocalDate to) {
		if (to.isBefore(from)) {
			throw new IllegalArgumentException("'to' is before 'from'.");
		}
		LocalDate first = firstReadableDay();
		LocalDate last = lastReadableDay();
		if (to.isBefore(first) || from.isAfter(last)) {
			throw new IllegalArgumentException("Only the days from " + first + " to " + last + " can be read.");
		}
		LocalDate f = from.isBefore(first) ? first : from;
		LocalDate t = to.isAfter(last) ? last : to;
		List<Calendar> selected = names == null || names.isEmpty() ? calendars()
				: names.stream().map(this::calendar).toList();
		Instant start = f.atStartOfDay(zone).toInstant();
		Instant end = t.plusDays(1).atStartOfDay(zone).toInstant();
		List<Read> reads = new ArrayList<>();
		for (Calendar c : selected) {
			try {
				List<CalendarEntry> entries = new ArrayList<>(c.client().entries(start, end));
				entries.removeIf(e -> !overlaps(e, start, end, f, t));
				entries.sort(Comparator.comparing(this::sortKey));
				reads.add(new Read(c.name(), c.access(), List.copyOf(entries), null));
			}
			catch (RuntimeException e) {
				String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
				log.warn("Calendar '{}' not readable: {}", c.name(), message);
				reads.add(new Read(c.name(), c.access(), List.of(), message));
			}
		}
		return new Result(f, t, !f.equals(from) || !t.equals(to), List.copyOf(reads));
	}

	private static boolean overlaps(CalendarEntry e, Instant start, Instant end, LocalDate first, LocalDate last) {
		if (e.allDay()) {
			return !e.lastDay().isBefore(first) && !e.firstDay().isAfter(last);
		}
		return e.start().isBefore(end) && e.end().isAfter(start) || e.start().equals(start);
	}

	private String sortKey(CalendarEntry e) {
		Instant at = e.allDay() ? e.firstDay().atStartOfDay(zone).toInstant() : e.start();
		return at + (e.allDay() ? "0" : "1") + e.uid();
	}

	/**
	 * Creates an entry: timed with {@code start} and {@code end}, or all-day with {@code firstDay}
	 * and {@code lastDay} (inclusive).
	 *
	 * @throws IllegalArgumentException if the calendar is unknown, may not be written or the times
	 *                                  are missing or wrong
	 * @throws CalendarException        if the calendar cannot be written
	 */
	public CalendarEntry create(String calendarName, String title, LocalDateTime start, LocalDateTime end,
			LocalDate firstDay, LocalDate lastDay, String description) {
		Calendar c = writable(calendarName);
		if (title == null || title.isBlank()) {
			throw new IllegalArgumentException("'title' is required.");
		}
		String uid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
		CalendarEntry entry = times(uid, title.strip(), description == null ? "" : description, start, end, firstDay,
				lastDay);
		if (entry == null) {
			throw new IllegalArgumentException("Give 'start' and 'end' for a timed entry or 'firstDay' and 'lastDay' for an "
					+ "all-day entry.");
		}
		CalendarEntry saved = c.client().create(entry);
		log.info("Calendar '{}': entry '{}' created by the AI.", c.name(), saved.title());
		return saved;
	}

	/**
	 * Changes title, description or times of an entry that does not repeat; everything else of it
	 * stays as it is. {@code null} keeps a value. Timed entries take {@code start}/{@code end},
	 * all-day entries {@code firstDay}/{@code lastDay}; a timed entry whose start moves keeps its
	 * length unless {@code end} is given too.
	 */
	public CalendarEntry update(String calendarName, String uid, String title, String description,
			LocalDateTime start, LocalDateTime end, LocalDate firstDay, LocalDate lastDay) {
		Calendar c = writable(calendarName);
		CalendarEntry old = find(c, uid);
		CalendarEntry times = null;
		if (old.allDay()) {
			if (start != null || end != null) {
				throw new IllegalArgumentException("The entry is all-day: change it with 'firstDay' and 'lastDay'.");
			}
			if (firstDay != null || lastDay != null) {
				LocalDate first = firstDay == null ? old.firstDay() : firstDay;
				LocalDate last = lastDay == null ? (firstDay == null ? old.lastDay()
						: first.plusDays(old.lastDay().toEpochDay() - old.firstDay().toEpochDay())) : lastDay;
				if (last.isBefore(first)) {
					throw new IllegalArgumentException("'lastDay' is before 'firstDay'.");
				}
				times = CalendarEntry.allDay(old.uid(), old.title(), old.description(), first, last);
			}
		}
		else {
			if (firstDay != null || lastDay != null) {
				throw new IllegalArgumentException("The entry has times: change it with 'start' and 'end'.");
			}
			if (start != null || end != null) {
				Instant s = start == null ? old.start() : start.atZone(zone).toInstant();
				Instant e = end != null ? end.atZone(zone).toInstant()
						: start == null ? old.end() : s.plus(Duration.between(old.start(), old.end()));
				if (!e.isAfter(s)) {
					throw new IllegalArgumentException("'end' must be after 'start'.");
				}
				times = CalendarEntry.timed(old.uid(), old.title(), old.description(), s, e);
			}
		}
		if (title != null && title.isBlank()) {
			throw new IllegalArgumentException("'title' must not be empty.");
		}
		if (times == null && title == null && description == null) {
			throw new IllegalArgumentException("Nothing to change: give a new title, description or times.");
		}
		ExtraCalendarClient.Raw raw = c.client().get(old.href());
		String text = ICal.patch(raw.text(), title == null ? null : title.strip(), description, times, clock.instant(),
				zone);
		c.client().replace(old.href(), text, raw.etag() != null ? raw.etag() : old.etag());
		log.info("Calendar '{}': entry '{}' changed by the AI.", c.name(), old.title());
		CalendarEntry base = times != null ? times : old;
		return new CalendarEntry(old.uid(), old.href(), null, title == null ? old.title() : title.strip(),
				description == null ? old.description() : description, base.allDay(), base.firstDay(), base.endDay(),
				base.start(), base.end(), false);
	}

	/** Deletes an entry that does not repeat. */
	public CalendarEntry delete(String calendarName, String uid) {
		Calendar c = calendar(calendarName);
		if (!c.access().mayDelete()) {
			throw new IllegalArgumentException("Entries of calendar '" + c.name() + "' may not be deleted.");
		}
		CalendarEntry old = find(c, uid);
		c.client().delete(old);
		log.info("Calendar '{}': entry '{}' deleted by the AI.", c.name(), old.title());
		return old;
	}

	private Calendar calendar(String name) {
		if (name == null) {
			throw new IllegalArgumentException("'calendar' is required.");
		}
		Calendar c = calendars.get(name);
		if (c != null) {
			return c;
		}
		for (Calendar other : calendars.values()) {
			if (other.name().equalsIgnoreCase(name)) {
				return other;
			}
		}
		throw new IllegalArgumentException("No further calendar named '" + name + "'; there are: " + calendars.keySet()
				+ ".");
	}

	private Calendar writable(String name) {
		Calendar c = calendar(name);
		if (!c.access().mayWrite()) {
			throw new IllegalArgumentException("Calendar '" + c.name() + "' may only be read.");
		}
		return c;
	}

	/** The entry by its UID among the readable days. */
	private CalendarEntry find(Calendar c, String uid) {
		if (uid == null) {
			throw new IllegalArgumentException("'uid' is required.");
		}
		Instant start = firstReadableDay().atStartOfDay(zone).toInstant();
		Instant end = lastReadableDay().plusDays(1).atStartOfDay(zone).toInstant();
		List<CalendarEntry> matches = c.client().entries(start, end).stream().filter(e -> uid.equals(e.uid())).toList();
		if (matches.isEmpty()) {
			throw new IllegalArgumentException("No entry with uid '" + uid + "' in calendar '" + c.name()
					+ "' between " + firstReadableDay() + " and " + lastReadableDay() + ".");
		}
		CalendarEntry e = matches.getFirst();
		if (matches.size() > 1 || e.recurring()) {
			throw new IllegalArgumentException("The entry is part of a repeating event; change it in the calendar app.");
		}
		if (e.href() == null) {
			throw new IllegalArgumentException("The entry has no address on the server and cannot be changed.");
		}
		return e;
	}

	/** An entry with the times given, {@code null} if neither times nor days are given. */
	private CalendarEntry times(String uid, String title, String description, LocalDateTime start, LocalDateTime end,
			LocalDate firstDay, LocalDate lastDay) {
		boolean timed = start != null || end != null;
		boolean allDay = firstDay != null || lastDay != null;
		if (timed && allDay) {
			throw new IllegalArgumentException("Give either 'start' and 'end' or 'firstDay' and 'lastDay', not both.");
		}
		if (timed) {
			if (start == null || end == null) {
				throw new IllegalArgumentException("A timed entry needs 'start' and 'end'.");
			}
			Instant s = start.atZone(zone).toInstant();
			Instant e = end.atZone(zone).toInstant();
			if (!e.isAfter(s)) {
				throw new IllegalArgumentException("'end' must be after 'start'.");
			}
			return CalendarEntry.timed(uid, title, description, s, e);
		}
		if (allDay) {
			LocalDate first = firstDay == null ? lastDay : firstDay;
			LocalDate last = lastDay == null ? firstDay : lastDay;
			if (last.isBefore(first)) {
				throw new IllegalArgumentException("'lastDay' is before 'firstDay'.");
			}
			return CalendarEntry.allDay(uid, title, description, first, last);
		}
		return null;
	}

}
