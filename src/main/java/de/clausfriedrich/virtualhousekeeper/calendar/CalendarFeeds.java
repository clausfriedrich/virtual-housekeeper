package de.clausfriedrich.virtualhousekeeper.calendar;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.news.FeedClient;
import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;

/**
 * Calendars read from an address (ICS), e.g. waste collection or school holidays. They switch nothing;
 * per feed the admin decides whether the next dates appear on the overview, whether a message goes to
 * the phone and whether the AI may read them. A feed is fetched every {@link #INTERVAL}, after a failure
 * every {@link #RETRY}; meanwhile the entries read last stay in use.
 */
public final class CalendarFeeds implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CalendarFeeds.class);

	static final Duration INTERVAL = Duration.ofHours(6);

	static final Duration RETRY = Duration.ofMinutes(30);

	/** A feed that fails for longer is reported as a warning. */
	static final Duration WARN_AFTER = Duration.ofHours(24);

	private static final Duration TICK = Duration.ofSeconds(20);

	public static final LocalTime DEFAULT_REMIND_TIME = LocalTime.of(18, 0);

	/** Readable days before today. */
	public static final int DAYS_BACK = 31;

	/** Readable days after today. */
	public static final int DAYS_AHEAD = 366;

	/** Entries are read a little further, so that the range still fits if a feed fails for some days. */
	private static final int MARGIN = 14;

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d. MMMM", Locale.GERMAN);

	/** An entry with the calendar it comes from. */
	public record Dated(CalendarFeed feed, CalendarEntry entry) {
	}

	/**
	 * State of a feed.
	 *
	 * @param entries     as last read, empty before the first success
	 * @param skipped     events of the file that could not be read
	 * @param lastSuccess {@code null} before the first success since the start
	 * @param error       {@code null} if the last fetch succeeded
	 * @param failingSince first failure in a row, {@code null} if the last fetch succeeded
	 */
	public record State(List<CalendarEntry> entries, int skipped, Instant lastSuccess, String error,
			Instant failingSince) {

		static final State NEW = new State(List.of(), 0, null, null, null);
	}

	private final CalendarFeedStore store;

	private final Function<String, byte[]> source;

	private final PhoneMessages phone;

	private final Clock clock;

	private final ZoneId zone;

	private FeedClient client;

	private ScheduledExecutorService executor;

	// Guarded by this
	private List<CalendarFeed> feeds;

	private final Map<String, State> states = new HashMap<>();

	private final Map<String, Instant> nextFetch = new HashMap<>();

	private final Map<String, LocalDate> reminded;

	/**
	 * @param phone {@code null} if no messages can be sent
	 * @throws IllegalStateException if a file is not valid
	 */
	public static CalendarFeeds open(Path dataDir, String version, PhoneMessages phone, Clock clock, ZoneId zone) {
		FeedClient client = new FeedClient(version);
		try {
			CalendarFeeds feeds = new CalendarFeeds(dataDir, url -> client.fetch(url, null, null).body(), phone, clock, zone);
			feeds.client = client;
			return feeds;
		}
		catch (RuntimeException e) {
			client.close();
			throw e;
		}
	}

	/** @param source gets the file behind an address; throws an exception with a short reason if it cannot */
	CalendarFeeds(Path dataDir, Function<String, byte[]> source, PhoneMessages phone, Clock clock, ZoneId zone) {
		this.store = new CalendarFeedStore(dataDir);
		this.source = source;
		this.phone = phone;
		this.clock = clock;
		this.zone = zone;
		this.feeds = List.copyOf(store.load());
		this.reminded = store.loadReminded();
	}

	public void start() {
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "calendar-feeds");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::tick, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	/** One round: fetches what is due, then sends the reminders that are due. */
	void tick() {
		try {
			fetchDue();
			remindDue();
		}
		catch (RuntimeException e) {
			log.error("Calendar feeds: unexpected error", e);
		}
	}

	// --- settings -----------------------------------------------------------------------------------

	public synchronized List<CalendarFeed> feeds() {
		return feeds;
	}

	public synchronized CalendarFeed feed(String id) {
		return feeds.stream().filter(f -> f.id().equals(id)).findFirst().orElse(null);
	}

	/** Whether messages can be sent to the phone. */
	public boolean phoneConfigured() {
		return phone != null;
	}

	/**
	 * Adds the feed or replaces the one with the same id.
	 *
	 * @throws IllegalArgumentException if another feed has the same name
	 */
	public synchronized void save(CalendarFeed feed) {
		CalendarFeed old = feed(feed.id());
		List<CalendarFeed> changed = new ArrayList<>();
		for (CalendarFeed f : feeds) {
			if (!f.id().equals(feed.id())) {
				if (f.name().equalsIgnoreCase(feed.name())) {
					throw new IllegalArgumentException("A calendar with the name '" + feed.name() + "' exists already.");
				}
				changed.add(f);
			}
			else {
				changed.add(feed);
			}
		}
		if (old == null) {
			changed.add(feed);
		}
		store.save(changed);
		feeds = List.copyOf(changed);
		if (old == null || !old.url().equals(feed.url())) {
			states.remove(feed.id());
			nextFetch.remove(feed.id());
		}
		if (old == null || old.remind() != feed.remind() || old.remindDaysBefore() != feed.remindDaysBefore()
				|| !old.remindTime().equals(feed.remindTime())) {
			// A new time that has passed today counts from tomorrow on
			ZonedDateTime now = clock.instant().atZone(zone);
			if (now.toLocalTime().isBefore(feed.remindTime())) {
				reminded.remove(feed.id());
			}
			else {
				reminded.put(feed.id(), now.toLocalDate());
			}
			store.saveReminded(reminded);
		}
	}

	public synchronized void delete(String id) {
		if (feed(id) == null) {
			throw new IllegalArgumentException("The calendar does not exist any more.");
		}
		List<CalendarFeed> changed = feeds.stream().filter(f -> !f.id().equals(id)).toList();
		store.save(changed);
		feeds = changed;
		states.remove(id);
		nextFetch.remove(id);
		if (reminded.remove(id) != null) {
			store.saveReminded(reminded);
		}
	}

	/** All feeds are fetched at the next tick. */
	public synchronized void requestFetch() {
		nextFetch.clear();
	}

	// --- fetching -----------------------------------------------------------------------------------

	private void fetchDue() {
		for (CalendarFeed feed : feeds()) {
			synchronized (this) {
				Instant next = nextFetch.get(feed.id());
				if (next != null && clock.instant().isBefore(next)) {
					continue;
				}
			}
			fetch(feed);
		}
	}

	private void fetch(CalendarFeed feed) {
		FeedCalendar.Result result = null;
		String error = null;
		try {
			LocalDate today = today();
			result = FeedCalendar.read(FeedCalendar.decode(source.apply(feed.url())), today.minusDays(DAYS_BACK),
					today.plusDays(DAYS_AHEAD + MARGIN), zone);
		}
		catch (RuntimeException e) {
			String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			error = reason.replace(feed.url(), "address");
		}
		synchronized (this) {
			CalendarFeed current = feed(feed.id());
			if (current == null || !current.url().equals(feed.url())) {
				return; // changed or deleted meanwhile
			}
			Instant now = clock.instant();
			State old = states.getOrDefault(feed.id(), State.NEW);
			if (error != null) {
				if (old.error() == null) {
					log.warn("Calendar feed '{}' not readable: {}", feed.name(), error);
				}
				states.put(feed.id(), new State(old.entries(), old.skipped(), old.lastSuccess(), error,
						old.failingSince() == null ? now : old.failingSince()));
				nextFetch.put(feed.id(), now.plus(RETRY));
				return;
			}
			if (result.skipped() > 0 && result.skipped() != old.skipped()) {
				log.warn("Calendar feed '{}': {} event(s) could not be read.", feed.name(), result.skipped());
			}
			log.debug("Calendar feed '{}': {} entries", feed.name(), result.entries().size());
			states.put(feed.id(), new State(result.entries(), result.skipped(), now, null, null));
			nextFetch.put(feed.id(), now.plus(INTERVAL));
		}
	}

	// --- reading ------------------------------------------------------------------------------------

	public ZoneId zone() {
		return zone;
	}

	public LocalDate today() {
		return LocalDate.ofInstant(clock.instant(), zone);
	}

	public synchronized State state(String id) {
		return states.getOrDefault(id, State.NEW);
	}

	/** Number of feeds that have failed for longer than {@link #WARN_AFTER}. */
	public synchronized long failingLong() {
		Instant limit = clock.instant().minus(WARN_AFTER);
		return feeds.stream().map(f -> state(f.id()).failingSince()).filter(t -> t != null && t.isBefore(limit)).count();
	}

	/** The entries that touch the days {@code from} to {@code to} (both inclusive), sorted by start. */
	public synchronized List<Dated> entries(Predicate<CalendarFeed> which, LocalDate from, LocalDate to) {
		List<Dated> result = new ArrayList<>();
		for (CalendarFeed feed : feeds) {
			if (which.test(feed)) {
				for (CalendarEntry e : state(feed.id()).entries()) {
					if (!firstDay(e).isAfter(to) && !lastDay(e).isBefore(from)) {
						result.add(new Dated(feed, e));
					}
				}
			}
		}
		result.sort((a, b) -> FeedCalendar.order(zone).compare(a.entry(), b.entry()));
		return result;
	}

	public LocalDate firstDay(CalendarEntry e) {
		return e.allDay() ? e.firstDay() : LocalDate.ofInstant(e.start(), zone);
	}

	/** The last day; a timed entry that ends at midnight does not touch the next day. */
	public LocalDate lastDay(CalendarEntry e) {
		if (e.allDay()) {
			return e.lastDay();
		}
		LocalDate first = firstDay(e);
		LocalDate last = LocalDate.ofInstant(e.end().minusMillis(1), zone);
		return last.isBefore(first) ? first : last;
	}

	// --- reminders ----------------------------------------------------------------------------------

	/**
	 * Sends one message per feed for the entries that start on the reminded day. If the housekeeper was
	 * off or the feed not read yet at that time, the message follows later on the same day.
	 */
	private synchronized void remindDue() {
		if (phone == null) {
			return;
		}
		ZonedDateTime now = clock.instant().atZone(zone);
		LocalDate today = now.toLocalDate();
		boolean changed = false;
		for (CalendarFeed feed : feeds) {
			if (!feed.remind() || now.toLocalTime().isBefore(feed.remindTime()) || today.equals(reminded.get(feed.id()))
					|| state(feed.id()).lastSuccess() == null) {
				continue;
			}
			LocalDate day = today.plusDays(feed.remindDaysBefore());
			List<CalendarEntry> entries = state(feed.id()).entries().stream().filter(e -> firstDay(e).equals(day)).toList();
			if (!entries.isEmpty()) {
				phone.send(now.toInstant(), message(feed, day, entries));
			}
			reminded.put(feed.id(), today);
			changed = true;
		}
		if (changed) {
			store.saveReminded(reminded);
		}
	}

	/** E.g. {@code Abfall morgen: Restmüll, Biotonne} or {@code Verein heute: 19:00 Training}. */
	private String message(CalendarFeed feed, LocalDate day, List<CalendarEntry> entries) {
		String when = switch (feed.remindDaysBefore()) {
			case 0 -> "heute";
			case 1 -> "morgen";
			default -> "am " + DAY.format(day);
		};
		Set<String> texts = new LinkedHashSet<>();
		for (CalendarEntry e : entries) {
			String title = e.title().isBlank() ? "Termin ohne Titel" : e.title();
			texts.add(e.allDay() ? title : TIME.format(e.start().atZone(zone)) + " " + title);
		}
		return feed.name() + " " + when + ": " + String.join(", ", texts);
	}

	@Override
	public void close() {
		if (executor != null) {
			executor.shutdownNow();
		}
		if (client != null) {
			client.close();
		}
	}

}
