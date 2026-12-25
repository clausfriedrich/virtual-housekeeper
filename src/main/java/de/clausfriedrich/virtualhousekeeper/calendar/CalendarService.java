package de.clausfriedrich.virtualhousekeeper.calendar;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.astro.SunTimes;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarMark;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarSlots;
import de.clausfriedrich.virtualhousekeeper.triggers.CalendarSymbol;
import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.SunTimesSource;
import de.clausfriedrich.virtualhousekeeper.triggers.TemperatureDuration;
import de.clausfriedrich.virtualhousekeeper.triggers.TimePoint;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * The calendar that controls the housekeeper. Every entry is one of:
 * <ul>
 * <li><b>Day status</b>: an all-day entry whose title is a name of the settings, e.g.
 * {@code Urlaub}. Its variable is switched on at 00:00 of each of its days and off at 00:00 after
 * its last day. A manual switch-off (e.g. at the CCU) holds until the next midnight.</li>
 * <li><b>Trigger entry</b>: {@code TR: <trigger name>} or a {@link CalendarSymbol} and the name, e.g.
 * {@code 💧 BEW Kreis 1} (upper or lower case), a timed entry that plays the calendar trigger of that
 * name at its times. All-day trigger entries and unknown names are ignored with a warning; an
 * unknown name after a symbol that no calendar trigger uses is information only. A trigger's name
 * alone never plays it.</li>
 * <li><b>Planned marker</b>: an all-day entry with the planned name ({@code Geplant}): the day
 * was planned, by the AI or the housekeeper.</li>
 * <li>Everything else is information only.</li>
 * </ul>
 * The calendar is read every {@link #POLL}. At 18:00 the housekeeper plans the next day: unless it
 * has a planned marker, it creates trigger entries from the own times of the calendar triggers
 * and then the marker. If the calendar cannot be read, the entries last read stay in use.
 * <p>
 * What a calendar trigger actually did (started with which condition values, did not start, ended
 * early) is added to the description of its entry ({@link #note}). A {@link CalendarMark} at the end
 * of the title shows whether it ran, and an entry that stopped early is shortened to its actual end.
 */
public final class CalendarService implements CalendarSlots, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(CalendarService.class);

	static final Duration POLL = Duration.ofMinutes(15);

	static final Duration TICK = Duration.ofMinutes(1);

	/** After a failed planning, the next try. */
	static final Duration PLAN_RETRY = Duration.ofMinutes(15);

	static final LocalTime PLANNING_TIME = LocalTime.of(18, 0);

	static final String TRIGGER_PREFIX = Trigger.TITLE_PREFIX;

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	/** What an entry is. */
	public enum Kind {
		DAY_STATUS, TRIGGER, PLANNED, INFO, IGNORED
	}

	/** An entry with what it means; {@code target} is the variable or the trigger id. */
	public record Classified(CalendarEntry entry, Kind kind, String target, String problem) {
	}

	/** State for the admin pages and /status. */
	public record Status(boolean enabled, String calendarName, Instant lastSuccess, Instant lastError, String error,
			List<String> warnings) {
	}

	private final CalDavClient client;

	private final String calendarName;

	private final CalendarStore store;

	private final TriggerRepository triggers;

	private final VariableRegistry registry;

	private final SunTimesSource sun;

	private final Clock clock;

	private final ZoneId zone;

	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

	private volatile Function<LocalDate, Optional<BigDecimal>> maxTemperature = date -> Optional.empty();

	private volatile CalendarSettings settings;

	private CalendarStore.State state;

	private List<CalendarEntry> entries = List.of();

	private boolean loaded;

	private Instant lastFetch;

	private Instant lastPlanTry;

	private volatile Instant lastSuccess;

	private volatile Instant lastError;

	private volatile String error;

	private volatile ScheduledExecutorService executor;

	/** What is still to be written into an entry; {@code outcome} is {@code null} if only lines are. */
	private record PendingNote(List<String> lines, PendingOutcome outcome) {
	}

	/** The outcome of an entry that was played with the times of {@code slot}. */
	private record PendingOutcome(Slot slot, Outcome outcome) {

		/** The actual end in whole minutes, at least a minute after the start. */
		Instant end() {
			Instant stopped = outcome.stopped().truncatedTo(ChronoUnit.MINUTES);
			Instant first = slot.start().plus(Duration.ofMinutes(1));
			return stopped.isBefore(first) ? first : stopped;
		}

		/** Whether the entry gets a new end; not if someone changed its times meanwhile. */
		boolean shortens(CalendarEntry e) {
			return outcome.stopped() != null && slot.start().equals(e.start()) && slot.end().equals(e.end())
					&& end().isBefore(e.end());
		}

		/** Whether it is too early to shorten the entry. */
		boolean waiting(CalendarEntry e, Instant now) {
			return shortens(e) && now.isBefore(outcome.settled() ? end() : e.end());
		}

	}

	/** What is still to be written into entries, key: UID; guarded by itself. */
	private final Map<String, PendingNote> pendingNotes = new LinkedHashMap<>();

	/**
	 * @param client {@code null} if no calendar is configured; then nothing happens
	 */
	public CalendarService(CalDavClient client, String calendarName, Path dataDir, TriggerRepository triggers,
			VariableRegistry registry, SunTimesSource sun, Clock clock, ZoneId zone) {
		this.client = client;
		this.calendarName = calendarName;
		this.store = new CalendarStore(dataDir);
		this.triggers = triggers;
		this.registry = registry;
		this.sun = sun;
		this.clock = clock;
		this.zone = zone;
		this.settings = store.loadSettings();
		this.state = store.loadState();
	}

	/**
	 * Connects the highest temperature forecast for a day (°C, empty if not known), which can adjust
	 * the duration of planned entries; without, every entry gets its normal duration.
	 */
	public void useTemperatures(Function<LocalDate, Optional<BigDecimal>> maxTemperature) {
		this.maxTemperature = maxTemperature;
	}

	public boolean enabled() {
		return client != null;
	}

	/** Reads the calendar at once and then works every {@link #TICK} on an own thread. */
	public synchronized void start() {
		if (client == null) {
			return;
		}
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "calendar");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(() -> {
			try {
				tick();
			}
			catch (RuntimeException e) {
				log.error("Error in the calendar", e);
			}
		}, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	/** Reads the calendar when due, applies the day status and plans the next day at 18:00. */
	void tick() {
		Instant now = clock.instant();
		boolean due;
		synchronized (this) {
			due = lastFetch == null || !now.isBefore(lastFetch.plus(POLL));
		}
		if (due) {
			refresh();
		}
		applyDayStatus();
		planNextDay();
		writeNotes();
	}

	/** Days before today that are read. */
	static final int READ_DAYS_BACK = 7;

	/** Days after today that are read. */
	static final int READ_DAYS_AHEAD = 28;

	/**
	 * Reads the entries from {@link #READ_DAYS_BACK} days ago to {@link #READ_DAYS_AHEAD} days ahead;
	 * tells the listeners of a change.
	 */
	public void refresh() {
		if (client == null) {
			return;
		}
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, zone);
		List<CalendarEntry> read;
		try {
			read = client.entries(today.minusDays(READ_DAYS_BACK).atStartOfDay(zone).toInstant(),
					today.plusDays(READ_DAYS_AHEAD + 1).atStartOfDay(zone).toInstant());
		}
		catch (RuntimeException e) {
			String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
			synchronized (this) {
				lastFetch = now;
				if (!message.equals(error)) {
					log.warn("Calendar not readable, the entries read last stay in use: {}", message);
				}
				error = message;
				lastError = now;
			}
			return;
		}
		boolean changed;
		synchronized (this) {
			lastFetch = now;
			if (error != null) {
				log.info("Calendar readable again.");
			}
			error = null;
			lastSuccess = now;
			List<CalendarEntry> sorted = new ArrayList<>(read);
			sorted.sort(Comparator.comparing(CalendarService::sortKey));
			changed = !sorted.equals(entries);
			if (changed && loaded) {
				log.info("Calendar changed: {} entries.", sorted.size());
			}
			entries = List.copyOf(sorted);
			loaded = true;
		}
		if (changed) {
			listeners.forEach(Runnable::run);
		}
	}

	private static String sortKey(CalendarEntry e) {
		return (e.allDay() ? e.firstDay().toString() : e.start().toString()) + e.uid();
	}

	// --- classification ----------------------------------------------------------------------------

	public synchronized List<CalendarEntry> entries() {
		return entries;
	}

	public CalendarSettings settings() {
		return settings;
	}

	/** What the entry means. */
	public Classified classify(CalendarEntry e) {
		String title = e.title();
		if (title.toUpperCase(Locale.ROOT).startsWith(TRIGGER_PREFIX)) {
			return classifyTrigger(e, named(title.substring(TRIGGER_PREFIX.length())));
		}
		if (e.allDay()) {
			String variable = settings.variableOf(title);
			if (variable != null) {
				return new Classified(e, Kind.DAY_STATUS, variable, null);
			}
			if (title.equalsIgnoreCase(settings.plannedName())) {
				return new Classified(e, Kind.PLANNED, null, null);
			}
		}
		Optional<CalendarSymbol> symbol = CalendarSymbol.at(title);
		if (symbol.isPresent()) {
			Optional<Trigger> trigger = named(symbol.get().after(title)).filter(Trigger::calendar);
			// A symbol that a calendar trigger uses points to a misspelled name; others are private entries.
			if (trigger.isPresent()
					|| triggers.list().stream().anyMatch(t -> t.calendar() && t.symbol() == symbol.get())) {
				return classifyTrigger(e, trigger);
			}
		}
		return new Classified(e, Kind.INFO, null, null);
	}

	/** The trigger with this name; a {@link CalendarMark} after the name does not count. */
	private Optional<Trigger> named(String text) {
		return triggers.byName(text).or(() -> triggers.byName(CalendarMark.strip(text)));
	}

	/** An entry marked as trigger entry; {@code trigger} is the trigger it names. */
	private static Classified classifyTrigger(CalendarEntry e, Optional<Trigger> trigger) {
		String title = e.title();
		if (e.allDay()) {
			return new Classified(e, Kind.IGNORED, null,
					"'" + title + "' is an all-day entry; trigger entries need a start and an end time.");
		}
		if (trigger.isEmpty()) {
			return new Classified(e, Kind.IGNORED, null, "'" + title + "' names no trigger.");
		}
		if (!trigger.get().calendar()) {
			return new Classified(e, Kind.IGNORED, null,
					"'" + title + "': the trigger is not marked as calendar trigger.");
		}
		return new Classified(e, Kind.TRIGGER, trigger.get().id(), null);
	}

	@Override
	public List<Slot> slots(LocalDate date) {
		List<Slot> result = new ArrayList<>();
		for (CalendarEntry e : entries()) {
			if (e.allDay() || !LocalDate.ofInstant(e.start(), zone).equals(date) || !e.end().isAfter(e.start())) {
				continue;
			}
			Classified c = classify(e);
			if (c.kind() == Kind.TRIGGER) {
				result.add(new Slot(c.target(), e.uid(), e.uid() + "@" + e.start() + "-" + e.end(), e.start(), e.end(),
						CalendarMark.RAN.marks(e.title())));
			}
		}
		return result;
	}

	@Override
	public void addListener(Runnable listener) {
		listeners.add(listener);
	}

	// --- notes on what happened ------------------------------------------------------------------

	/**
	 * Adds the line to the description of the entry, below what is there, and shows the outcome: its
	 * sign at the end of the title and, if the trigger stopped early, the actual end. Returns at once;
	 * the calendar thread writes it. If writing fails, it is tried again every {@link #TICK} as long as
	 * the entry is among the entries read.
	 */
	@Override
	public void note(Slot slot, String line, Outcome outcome) {
		if (client == null) {
			return;
		}
		synchronized (pendingNotes) {
			PendingNote old = pendingNotes.get(slot.uid());
			List<String> lines = new ArrayList<>(old == null ? List.of() : old.lines());
			lines.add(line);
			PendingOutcome next = old == null ? null : old.outcome();
			if (outcome != null) {
				// Still waiting to be shortened, and not started again since: the stop stays valid.
				boolean keepStop = next != null && next.outcome().stopped() != null && outcome.stopped() == null
						&& outcome.mark() == CalendarMark.RAN;
				if (!keepStop) {
					next = new PendingOutcome(slot, outcome);
				}
			}
			pendingNotes.put(slot.uid(), new PendingNote(List.copyOf(lines), next));
		}
		ScheduledExecutorService ex = executor;
		if (ex != null) {
			try {
				ex.execute(this::writeNotes);
			}
			catch (RuntimeException e) {
				// shut down: the line stays pending
			}
		}
	}

	/** Writes what is pending; what cannot be written, or not yet, stays for the next try. */
	void writeNotes() {
		Map<String, PendingNote> todo;
		synchronized (pendingNotes) {
			if (pendingNotes.isEmpty()) {
				return;
			}
			todo = new LinkedHashMap<>(pendingNotes);
		}
		boolean written = false;
		for (Map.Entry<String, PendingNote> e : todo.entrySet()) {
			String uid = e.getKey();
			PendingNote note = e.getValue();
			Optional<CalendarEntry> entry = entries().stream()
				.filter(x -> x.uid().equals(uid) && !x.recurring() && x.href() != null)
				.findFirst();
			if (entry.isEmpty()) {
				log.warn("Calendar entry {} not found any more; not noted: {}", uid, note.lines());
				removeNote(uid, note, false);
				continue;
			}
			try {
				boolean waiting = note.outcome() != null && note.outcome().waiting(entry.get(), clock.instant());
				if (!note.lines().isEmpty() || !waiting) {
					writeNote(entry.get(), note);
					written = true;
				}
				removeNote(uid, note, waiting);
			}
			catch (RuntimeException ex) {
				log.warn("Note on calendar entry '{}' not written, next try in {} minute(s): {}", entry.get().title(),
						TICK.toMinutes(), ex.getMessage());
			}
		}
		if (written) {
			refresh();
		}
	}

	/** Removes what was written; {@code waiting} keeps the outcome. What was added meanwhile stays. */
	private void removeNote(String uid, PendingNote done, boolean waiting) {
		synchronized (pendingNotes) {
			PendingNote pending = pendingNotes.get(uid);
			if (pending == null) {
				return;
			}
			List<String> lines = pending.lines().subList(done.lines().size(), pending.lines().size());
			PendingOutcome outcome = waiting || pending.outcome() != done.outcome() ? pending.outcome() : null;
			if (lines.isEmpty() && outcome == null) {
				pendingNotes.remove(uid);
			}
			else {
				pendingNotes.put(uid, new PendingNote(List.copyOf(lines), outcome));
			}
		}
	}

	/**
	 * Writes lines, sign and actual end into the entry. On the server the entry is read as it is and
	 * only what changes is replaced, so alarms, place and a description changed meanwhile are kept.
	 */
	private void writeNote(CalendarEntry entry, PendingNote note) {
		if (client instanceof ExtraCalendarClient raw) {
			ExtraCalendarClient.Raw current = raw.get(entry.href());
			CalendarEntry old = ICal.parse(current.text(), entry.href(), current.etag(), zone)
				.stream()
				.filter(x -> x.uid().equals(entry.uid()))
				.findFirst()
				.orElse(entry);
			CalendarEntry changed = noted(old, note);
			String text = ICal.patch(current.text(), changed.title().equals(old.title()) ? null : changed.title(),
					note.lines().isEmpty() ? null : changed.description(),
					changed.end().equals(old.end()) ? null : changed, clock.instant(), zone);
			raw.replace(entry.href(), text, current.etag() != null ? current.etag() : entry.etag());
		}
		else {
			client.update(noted(entry, note));
		}
		log.info("Calendar entry '{}' noted: {}", entry.title(),
				note.lines().isEmpty() ? "shortened to the actual end" : String.join(";", note.lines()));
	}

	/** The entry with the lines, the sign and, once it is due, the actual end. */
	private CalendarEntry noted(CalendarEntry e, PendingNote note) {
		String title = e.title();
		Instant end = e.end();
		PendingOutcome outcome = note.outcome();
		if (outcome != null) {
			CalendarMark mark = outcome.outcome().mark();
			if (mark == CalendarMark.NONE ? !CalendarMark.strip(title).equals(title) : !mark.marks(title)) {
				title = mark.on(title);
			}
			if (outcome.shortens(e) && !outcome.waiting(e, clock.instant())) {
				end = outcome.end();
			}
		}
		String description = note.lines().isEmpty() ? e.description()
				: append(e.description(), String.join("\n", note.lines()));
		return new CalendarEntry(e.uid(), e.href(), e.etag(), title, description, e.allDay(), e.firstDay(), e.endDay(),
				e.start(), end, false);
	}

	static String append(String description, String added) {
		String old = description == null ? "" : description.stripTrailing();
		return old.isEmpty() ? added : old + "\n" + added;
	}

	// --- day status ----------------------------------------------------------------------------------

	/** The day status names (as in the settings) that have an all-day entry on the date. */
	public synchronized List<String> activeDayStatus(LocalDate date) {
		return settings.dayStatus()
			.keySet()
			.stream()
			.filter(name -> entries.stream().anyMatch(e -> e.covers(date) && e.title().equalsIgnoreCase(name)))
			.toList();
	}

	/**
	 * Switches the variable of a day status on on each of its days (once a day, so that a manual
	 * switch-off holds until midnight) and off on the first day after it. Needs the calendar read
	 * at least once since the start.
	 */
	synchronized void applyDayStatus() {
		if (!loaded) {
			return;
		}
		LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
		Map<String, LocalDate> on = new LinkedHashMap<>(state.dayStatusOn());
		boolean changed = false;
		for (Map.Entry<String, String> status : settings.dayStatus().entrySet()) {
			String name = status.getKey();
			String variable = status.getValue();
			boolean activeToday = entries.stream()
				.anyMatch(e -> e.covers(today) && e.title().equalsIgnoreCase(name));
			LocalDate last = on.get(name);
			if (activeToday && !today.equals(last)) {
				if (setVariable(variable, true, name)) {
					on.put(name, today);
					changed = true;
				}
			}
			else if (!activeToday && last != null && last.isBefore(today)) {
				if (setVariable(variable, false, name)) {
					on.remove(name);
					changed = true;
				}
			}
		}
		if (changed) {
			state = new CalendarStore.State(on, state.plannedFor());
			store.saveState(state);
		}
	}

	private boolean setVariable(String variable, boolean value, String name) {
		try {
			registry.set(variable, Boolean.toString(value), ChangeSource.CALENDAR);
			log.info("Day status '{}': '{}' set to {}.", name, variable, value);
			return true;
		}
		catch (RuntimeException e) {
			log.warn("Day status '{}': '{}' cannot be set: {}", name, variable, e.getMessage());
			return false;
		}
	}

	// --- planning at 18:00 -----------------------------------------------------------------------------

	/**
	 * From 18:00 on, plans the next day once: unless it has a planned marker, creates a trigger entry
	 * for every active calendar trigger whose weekdays include that day, at its own times (sunrise
	 * and sunset of that day, with the offset; the random scatter applies when the entry is played),
	 * then the marker. A trigger with a {@link TemperatureDuration} gets a longer or shorter entry by
	 * the highest temperature forecast for that day; the reason goes into the entry's description.
	 */
	void planNextDay() {
		Instant now = clock.instant();
		ZonedDateTime local = now.atZone(zone);
		LocalDate tomorrow = local.toLocalDate().plusDays(1);
		List<CalendarEntry> current;
		synchronized (this) {
			if (!loaded || error != null || local.toLocalTime().isBefore(PLANNING_TIME)
					|| tomorrow.equals(state.plannedFor())
					|| lastPlanTry != null && now.isBefore(lastPlanTry.plus(PLAN_RETRY))) {
				return;
			}
			lastPlanTry = now;
			current = entries;
		}
		List<Trigger> calendarTriggers = triggers.list()
			.stream()
			.filter(t -> t.calendar() && t.active() && t.weekdays().contains(tomorrow.getDayOfWeek()))
			.toList();
		boolean marked = current.stream()
			.anyMatch(e -> e.covers(tomorrow) && e.title().equalsIgnoreCase(settings.plannedName()));
		if (marked) {
			log.info("{} is already planned (entry '{}').", tomorrow, settings.plannedName());
		}
		else {
			try {
				String note = "Planned by the housekeeper on " + STAMP.format(local) + ".";
				int created = 0;
				for (Trigger t : calendarTriggers) {
					boolean exists = current.stream()
						.anyMatch(e -> !e.allDay() && LocalDate.ofInstant(e.start(), zone).equals(tomorrow)
								&& t.id().equals(classify(e).target()));
					if (exists) {
						continue;
					}
					Optional<Instant[]> times = standardTimes(t, tomorrow);
					if (times.isEmpty()) {
						log.warn("Calendar trigger '{}' cannot be planned for {}: no sunrise or sunset.", t.name(),
								tomorrow);
						continue;
					}
					Instant start = times.get()[0];
					Instant end = times.get()[1];
					String description = note;
					if (t.temperatureDuration() != null) {
						long normal = Duration.between(start, end).toMinutes();
						Optional<BigDecimal> temperature = maxTemperature.apply(tomorrow);
						if (temperature.isPresent()) {
							end = start.plus(Duration.ofMinutes(t.temperatureDuration().minutes(normal, temperature.get())));
							description = append(note, t.temperatureDuration().explain(normal, temperature.get()));
						}
						else {
							description = append(note, "Normal duration of " + normal + " min: no temperature forecast.");
							log.warn("Calendar trigger '{}' is planned for {} with its normal duration: no temperature "
									+ "forecast.", t.name(), tomorrow);
						}
					}
					client.create(CalendarEntry.timed(newUid(), t.calendarTitle(), description, start, end));
					created++;
				}
				client.create(CalendarEntry.allDay(newUid(), settings.plannedName(), note, tomorrow, tomorrow));
				log.info("{} planned: {} trigger entr{} created.", tomorrow, created, created == 1 ? "y" : "ies");
			}
			catch (RuntimeException e) {
				log.warn("Planning of {} failed, next try in {} minutes: {}", tomorrow, PLAN_RETRY.toMinutes(),
						e.getMessage());
				return;
			}
			refresh();
		}
		synchronized (this) {
			state = new CalendarStore.State(state.dayStatusOn(), tomorrow);
			store.saveState(state);
		}
	}

	/**
	 * Start and end of a trigger on a day by its own times, with the offset and without random
	 * scatter. An entry is played at its times plus scatter only, so the offset goes into the entry.
	 */
	Optional<Instant[]> standardTimes(Trigger t, LocalDate date) {
		Optional<ZonedDateTime> start = base(t.start(), date);
		if (start.isEmpty()) {
			return Optional.empty();
		}
		if (t.end().duration()) {
			return Optional.of(new Instant[] { start.get().toInstant(),
					start.get().plusMinutes(t.end().offsetMinutes()).toInstant() });
		}
		Optional<ZonedDateTime> end = base(t.end(), date);
		if (end.isEmpty()) {
			return Optional.empty();
		}
		ZonedDateTime e = end.get();
		if (!e.isAfter(start.get())) {
			e = base(t.end(), date.plusDays(1)).orElse(e.plusDays(1));
		}
		return Optional.of(new Instant[] { start.get().toInstant(), e.toInstant() });
	}

	private Optional<ZonedDateTime> base(TimePoint p, LocalDate date) {
		Optional<ZonedDateTime> base = switch (p.kind()) {
			case TIME -> Optional.of(LocalDateTime.of(date, p.time()).atZone(zone));
			case SUNRISE -> sun.sunTimes(date).flatMap(SunTimes::sunrise);
			case SUNSET -> sun.sunTimes(date).flatMap(SunTimes::sunset);
			case DURATION -> Optional.<ZonedDateTime>empty();
		};
		return base.map(t -> t.plusMinutes(p.offsetMinutes()));
	}

	private static String newUid() {
		return UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
	}

	// --- writing (admin page, MCP tools) ---------------------------------------------------------------

	/**
	 * Creates an entry. The title is written here: {@link Trigger#calendarTitle()} for a calendar trigger, the
	 * name itself for a day status or the planned marker.
	 *
	 * @param name        a calendar trigger, a day status or the planned name
	 * @param start       timed: start; all-day: first day at any time
	 * @param end         timed: end; all-day: last day at any time
	 * @param description shown in the calendar
	 * @throws IllegalArgumentException if the name or the times do not fit
	 */
	public CalendarEntry create(String name, LocalDateTime start, LocalDateTime end, LocalDate firstDay,
			LocalDate lastDay, String description) {
		CalendarClient c = writable();
		String n = name.strip();
		CalendarEntry entry;
		Optional<Trigger> trigger = named(n.toUpperCase(Locale.ROOT).startsWith(TRIGGER_PREFIX)
				? n.substring(TRIGGER_PREFIX.length()) : n);
		if (trigger.isEmpty() && settings.variableOf(n) == null && !n.equalsIgnoreCase(settings.plannedName())) {
			trigger = CalendarSymbol.at(n).flatMap(symbol -> named(symbol.after(n)));
		}
		if (trigger.isPresent() && trigger.get().calendar()) {
			if (start == null || end == null) {
				throw new IllegalArgumentException("A trigger entry needs a start and an end time.");
			}
			Instant s = start.atZone(zone).toInstant();
			Instant e = end.atZone(zone).toInstant();
			if (!e.isAfter(s)) {
				throw new IllegalArgumentException("The end must lie after the start.");
			}
			entry = CalendarEntry.timed(newUid(), trigger.get().calendarTitle(), description, s, e);
		}
		else {
			String title = settings.dayStatus()
				.keySet()
				.stream()
				.filter(k -> k.equalsIgnoreCase(n))
				.findFirst()
				.orElse(n.equalsIgnoreCase(settings.plannedName()) ? settings.plannedName() : null);
			if (title == null) {
				throw new IllegalArgumentException("'" + n + "' is neither a calendar trigger nor a day status "
						+ "nor the planned marker '" + settings.plannedName() + "'.");
			}
			if (firstDay == null || lastDay == null || lastDay.isBefore(firstDay)) {
				throw new IllegalArgumentException("An all-day entry needs a first and a last day.");
			}
			entry = CalendarEntry.allDay(newUid(), title, description, firstDay, lastDay);
		}
		CalendarEntry saved = c.client.create(entry);
		log.info("Calendar entry '{}' created.", saved.title());
		refresh();
		return saved;
	}

	/** Changes the times of a non-repeating entry; the title stays. */
	public CalendarEntry move(String uid, LocalDateTime start, LocalDateTime end, LocalDate firstDay,
			LocalDate lastDay, String description) {
		CalendarClient c = writable();
		CalendarEntry old = find(uid);
		CalendarEntry changed;
		if (old.allDay()) {
			LocalDate first = firstDay == null ? old.firstDay() : firstDay;
			LocalDate last = lastDay == null ? old.lastDay() : lastDay;
			if (last.isBefore(first)) {
				throw new IllegalArgumentException("The last day must not lie before the first.");
			}
			changed = new CalendarEntry(old.uid(), old.href(), old.etag(), old.title(),
					description == null ? old.description() : description, true, first, last.plusDays(1), null, null,
					false);
		}
		else {
			Instant s = start == null ? old.start() : start.atZone(zone).toInstant();
			Instant e = end == null ? old.end() : end.atZone(zone).toInstant();
			if (!e.isAfter(s)) {
				throw new IllegalArgumentException("The end must lie after the start.");
			}
			changed = new CalendarEntry(old.uid(), old.href(), old.etag(), old.title(),
					description == null ? old.description() : description, false, null, null, s, e, false);
		}
		CalendarEntry saved = c.client.update(changed);
		log.info("Calendar entry '{}' changed.", saved.title());
		refresh();
		return saved;
	}

	public void delete(String uid) {
		CalendarClient c = writable();
		CalendarEntry old = find(uid);
		c.client.delete(old);
		log.info("Calendar entry '{}' deleted.", old.title());
		refresh();
	}

	private CalendarEntry find(String uid) {
		List<CalendarEntry> matches = entries().stream().filter(e -> e.uid().equals(uid)).toList();
		if (matches.isEmpty()) {
			throw new IllegalArgumentException("No entry with uid '" + uid + "' between yesterday and in two days.");
		}
		if (matches.size() > 1 || matches.getFirst().recurring()) {
			throw new IllegalArgumentException("'" + uid + "' repeats; change it in the calendar app.");
		}
		return matches.getFirst();
	}

	private record CalendarClient(CalDavClient client) {
	}

	private CalendarClient writable() {
		if (client == null) {
			throw new IllegalStateException("No calendar is configured.");
		}
		return new CalendarClient(client);
	}

	/**
	 * Saves new settings.
	 *
	 * @throws IllegalArgumentException if a variable of a day status is unknown or not boolean
	 */
	public void saveSettings(CalendarSettings newSettings) {
		for (Map.Entry<String, String> e : newSettings.dayStatus().entrySet()) {
			var d = registry.get(e.getValue())
				.orElseThrow(() -> new IllegalArgumentException(
						"Day status '" + e.getKey() + "': unknown variable '" + e.getValue() + "'."))
				.definition();
			if (d.type() != VariableType.BOOLEAN || !d.writable()) {
				throw new IllegalArgumentException(
						"Day status '" + e.getKey() + "': '" + e.getValue() + "' must be a writable boolean variable.");
			}
		}
		store.saveSettings(newSettings);
		settings = newSettings;
		log.info("Calendar settings saved: {} day status name(s).", newSettings.dayStatus().size());
		listeners.forEach(Runnable::run);
	}

	// --- status --------------------------------------------------------------------------------------

	/**
	 * Warnings: calendar not readable, ignored entries of today and tomorrow, and trigger entries of
	 * today whose status variable is off.
	 */
	public Status status() {
		List<String> warnings = new ArrayList<>();
		if (client != null) {
			if (error != null) {
				warnings.add("Calendar not readable: " + error);
			}
			LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
			for (CalendarEntry e : entries()) {
				if (!e.touches(today, zone) && !e.touches(today.plusDays(1), zone)) {
					continue;
				}
				Classified c = classify(e);
				if (c.problem() != null) {
					warnings.add(c.problem());
				}
				if (c.kind() == Kind.TRIGGER && e.touches(today, zone) && e.end().isAfter(clock.instant())) {
					triggers.get(c.target()).ifPresent(t -> offStatus(t).ifPresent(v -> warnings
						.add("Today '" + e.title() + "', but its status variable '" + v + "' is off.")));
				}
			}
		}
		return new Status(client != null, calendarName, lastSuccess, lastError, error, List.copyOf(warnings));
	}

	/** The first {@code on} condition of the trigger whose variable is off right now. */
	private Optional<String> offStatus(Trigger t) {
		for (Condition c : t.conditions()) {
			if (c.variable() != null && c.operator() == Condition.Operator.ON) {
				String value = registry.get(c.variable()).map(v -> v.value().value()).orElse(null);
				if ("false".equals(value)) {
					return Optional.of(c.variable());
				}
			}
		}
		return Optional.empty();
	}

}
