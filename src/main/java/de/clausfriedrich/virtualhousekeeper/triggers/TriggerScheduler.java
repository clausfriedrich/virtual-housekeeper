package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.time.DayOfWeek;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableHolds;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;

/**
 * Carries out the triggers: plans the windows of yesterday and today with fresh random values every
 * day and sets the target variables at the planned times (source {@link ChangeSource#TRIGGER} with the trigger's name).
 * <p>
 * A clock tick every {@value #TICK_SECONDS} seconds does the work, so a changed system clock or a
 * long pause of the machine is caught up at the next tick. After a start or a change of a trigger,
 * a window that is already running is brought to its current state: the value of its last action
 * so far is set, earlier actions are not repeated.
 * <p>
 * Several triggers and cameras may switch the same variable: the shared hold rule
 * ({@link VariableHolds}) sets the end value only when none of them holds it any more.
 * Triggers whose target is blocked ({@link Variables#blockedTarget}) are not carried out.
 * <p>
 * Triggers marked "only during simulation" switch only while {@value Variables#PRESENCE_SIMULATION}
 * is true. When it becomes true, their running windows are brought to the current state; when it
 * becomes false, they are set to their end value at once. Only if it ended by itself because somebody
 * came home ({@link #endSimulationOnReturn}), lights stay as they are.
 */
public final class TriggerScheduler implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(TriggerScheduler.class);

	static final int TICK_SECONDS = 10;

	/** Result of a command that was handed over and whose outcome is not known yet. */
	private static final String PENDING = "pending";

	/** Begins the problem of a calendar trigger whose own times give no entry. */
	private static final String NO_ENTRY = "No calendar entry. ";

	private static final DateTimeFormatter NOTE_TIME = DateTimeFormatter.ofPattern("HH:mm");

	/**
	 * How often a window that is switched on writes its value to the CCU again, so that a CCU
	 * program that switches the variable off after a while does not end it early.
	 */
	static final Duration KEEP_ALIVE = Duration.ofMinutes(10);

	/** How many executed actions the status keeps. */
	static final int HISTORY_SIZE = 50;

	/**
	 * A planned switching action of a window.
	 *
	 * @param variable {@code null} if the trigger switches only a device
	 * @param device   what happens to the air conditioner or the speaker, {@code null} without one
	 * @param radio    whether the device is a speaker
	 */
	public record PlannedAction(Instant time, String triggerId, String triggerName, String variable, String value,
			String kind, boolean done, String device, boolean radio) {
	}

	/** An action that was carried out or skipped. */
	public record ExecutedAction(Instant time, String triggerId, String triggerName, String variable, String value,
			String kind, String result, String device, boolean radio) {
	}

	/** A trigger that could not be planned for a day, with the reason. */
	public record Problem(String triggerId, String triggerName, LocalDate date, String message) {
	}

	/**
	 * Snapshot for the admin page and the MCP tools.
	 *
	 * @param resting names of the triggers with radio that do not play today, by their probability
	 */
	public record Status(boolean simulationRunning, List<PlannedAction> plan, List<ExecutedAction> history,
			List<Problem> problems, List<String> resting) {
	}

	/** A planned window with the index of its next action still to come. */
	private static final class PlannedWindow {

		final DayPlanner.Window window;

		int next;

		/** Why the window switches nothing any more (a condition failed), {@code null} while it may. */
		String aborted;

		/** The calendar entry of a calendar trigger's window, {@code null} for a normal window. */
		CalendarSlots.Slot slot;

		/** When the value was last written (switched on or kept alive), {@code null} if not yet. */
		Instant lastWrite;

		/** Whether the window was switched on at least once. */
		boolean started;

		/** Whether the start (or that it did not start) is noted in the calendar entry. */
		boolean startNoted;

		/** Whether the end is noted in the calendar entry. */
		boolean endNoted;

		/** Speakers and stations in the order drawn for this window, {@code null} without radio. */
		final RadioTarget radio;

		PlannedWindow(DayPlanner.Window window, CalendarSlots.Slot slot, RadioTarget radio) {
			this.window = window;
			this.slot = slot;
			this.radio = radio;
		}

		/** How the window appears in the hold rule; the same after a change of the entry's times. */
		String holder() {
			return TriggerScheduler.holder(trigger(), slot);
		}

		Trigger trigger() {
			return window.trigger();
		}

		/** The last action at or before the instant, if the window has started. */
		Optional<DayPlanner.Action> currentAction(Instant now) {
			DayPlanner.Action current = null;
			for (DayPlanner.Action action : window.actions()) {
				if (action.time().isAfter(now)) {
					break;
				}
				current = action;
			}
			return Optional.ofNullable(current);
		}

		/** Whether the window has started and not yet ended. */
		boolean running(Instant now) {
			return !window.start().isAfter(now) && window.end().isAfter(now);
		}

	}

	private final VariableRegistry registry;

	private final TriggerRepository triggers;

	private final DayPlanner planner;

	private final Clock clock;

	private final ZoneId zone;

	private final RandomGenerator random;

	private final ConditionValues conditionValues;

	private CalendarSlots calendar = CalendarSlots.NONE;

	private PhoneMessages phone = PhoneMessages.NONE;

	/** {@code null} if Sensibo is not configured. */
	private ClimateSwitch climateSwitch;

	/** {@code null} if the radio is not available. */
	private RadioSwitch radioSwitch;

	/** The first tick after the start, which brings windows that are already running to their state. */
	private boolean resuming;

	private volatile ConditionValues.Weather weatherValues = ConditionValues.Weather.NONE;

	private volatile ConditionValues.Climate climateValues = ConditionValues.Climate.NONE;

	/** Windows of the planned days, key: start date. */
	private final Map<LocalDate, List<PlannedWindow>> windows = new LinkedHashMap<>();

	private final Map<LocalDate, List<Problem>> problems = new LinkedHashMap<>();

	/** Triggers with radio whose draw says that they do not play that day. */
	private final Map<LocalDate, List<Trigger>> resting = new LinkedHashMap<>();

	/**
	 * The keys of the calendar entries that were switched on, with the day of their window: a window
	 * planned anew after a change of its trigger still knows that its entry ran.
	 */
	private final Map<String, LocalDate> ranSlots = new LinkedHashMap<>();

	private final Deque<ExecutedAction> history = new ArrayDeque<>();

	private boolean simulationRunning;

	private ScheduledExecutorService executor;

	/** End of the last tick that ran through without an error; {@code null} before the first one. */
	private volatile Instant lastTick;

	/**
	 * @param registry the variables to set
	 * @param triggers the triggers; changes are picked up at once
	 * @param sun      sunrise and sunset
	 * @param clock    current time; its zone is ignored
	 * @param zone     time zone of the clock times and weekdays
	 * @param random   source of the random scatter and pauses
	 */
	public TriggerScheduler(VariableRegistry registry, TriggerRepository triggers, SunTimesSource sun, Clock clock,
			ZoneId zone, RandomGenerator random) {
		this(registry, triggers, sun, clock, zone, random, ConditionValues.NONE);
	}

	/**
	 * @param conditionValues values of historian conditions; unknown values count as fulfilled
	 */
	public TriggerScheduler(VariableRegistry registry, TriggerRepository triggers, SunTimesSource sun, Clock clock,
			ZoneId zone, RandomGenerator random, ConditionValues conditionValues) {
		this.conditionValues = conditionValues;
		this.registry = registry;
		this.triggers = triggers;
		this.planner = new DayPlanner(zone, sun);
		this.clock = clock;
		this.zone = zone;
		this.random = random;
		this.simulationRunning = readSimulation();
		triggers.addListener(this::triggerChanged);
	}

	/** Connects the values of weather conditions; without, every weather condition counts as fulfilled. */
	public void useWeather(ConditionValues.Weather values) {
		this.weatherValues = values;
	}

	/** Connects the values of climate conditions; without, every climate condition counts as fulfilled. */
	public void useClimate(ConditionValues.Climate values) {
		this.climateValues = values;
	}

	/**
	 * Connects the calendar; call before {@link #start()}. Calendar triggers then switch at the
	 * times of their entries, and a change of the entries is applied at once.
	 */
	public synchronized void useCalendar(CalendarSlots slots) {
		this.calendar = slots;
		slots.addListener(this::calendarChanged);
	}

	/** Connects the messages to the phone, for the triggers that have them switched on. */
	public synchronized void usePhone(PhoneMessages messages) {
		this.phone = messages;
	}

	/** Connects the air conditioners; call before {@link #start()}. Without, triggers cannot switch them. */
	public synchronized void useClimateSwitch(ClimateSwitch climate) {
		this.climateSwitch = climate;
		climate.addListener(this::climateEvent);
	}

	/** Connects the radio; call before {@link #start()}. Without, triggers cannot play it. */
	public synchronized void useRadio(RadioSwitch radio) {
		this.radioSwitch = radio;
		radio.addListener(this::radioEvent);
	}

	/** Plans yesterday and today, brings running windows to their state and starts the clock tick. */
	public synchronized void start() {
		resuming = true;
		try {
			tick();
		}
		finally {
			resuming = false;
		}
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "trigger-scheduler");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::safeTick, TICK_SECONDS, TICK_SECONDS, TimeUnit.SECONDS);
		log.info("Trigger scheduler started with {} trigger(s), time zone {}.", triggers.list().size(), zone);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	private void safeTick() {
		try {
			tick();
		}
		catch (RuntimeException e) {
			log.error("Error in the trigger scheduler", e);
		}
	}

	/** Plans new days and carries out the actions that are due. Called by the clock tick and the tests. */
	public synchronized void tick() {
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, zone);
		windows.keySet().removeIf(date -> date.isBefore(today.minusDays(1)));
		problems.keySet().removeIf(date -> date.isBefore(today.minusDays(1)));
		resting.keySet().removeIf(date -> date.isBefore(today.minusDays(1)));
		ranSlots.values().removeIf(date -> date.isBefore(today.minusDays(1)));
		for (LocalDate date : List.of(today.minusDays(1), today)) {
			if (!windows.containsKey(date)) {
				planDay(date, now);
			}
		}
		syncSimulation(now, false);
		List<PlannedWindow> due = new ArrayList<>();
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (w.next < w.window.actions().size() && !w.window.actions().get(w.next).time().isAfter(now)) {
					due.add(w);
				}
			}
		}
		due.sort(Comparator.comparing(w -> w.window.actions().get(w.next).time()));
		for (PlannedWindow w : due) {
			// Several due actions of one window (e.g. after a pause of the machine): only the last counts
			DayPlanner.Action last = null;
			while (w.next < w.window.actions().size() && !w.window.actions().get(w.next).time().isAfter(now)) {
				last = w.window.actions().get(w.next++);
			}
			execute(w, last, now);
		}
		checkRunningConditions(now);
		keepAlive(now);
		lastTick = clock.instant();
	}

	/**
	 * When the last tick ran through without an error, {@code null} before the first one. The status
	 * endpoint uses it to see whether the scheduler still runs. Not synchronized, so that it answers
	 * even while a tick hangs.
	 */
	public Instant lastTick() {
		return lastTick;
	}

	/** Sets {@value Variables#PRESENCE_SIMULATION} and applies the change at once. */
	public synchronized void setSimulation(boolean running, ChangeSource source) {
		setSimulation(running, source, null);
	}

	/** The same with the reason for the event log. */
	public synchronized void setSimulation(boolean running, ChangeSource source, String note) {
		registry.setWithNote(Variables.PRESENCE_SIMULATION, Boolean.toString(running), source, note);
		syncSimulation(clock.instant(), false);
	}

	/**
	 * Ends the simulation because somebody came home. Variables that running windows have switched on
	 * keep their value, so that nobody stands in the dark; the windows let them go and do not switch
	 * them off later either. Radio and air conditioners of these windows end as usual.
	 */
	public synchronized void endSimulationOnReturn(String note) {
		registry.setWithNote(Variables.PRESENCE_SIMULATION, "false", ChangeSource.PRESENCE, note);
		syncSimulation(clock.instant(), true);
	}

	public synchronized Status status() {
		Instant now = clock.instant();
		LocalDate today = LocalDate.ofInstant(now, zone);
		List<PlannedAction> plan = new ArrayList<>();
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				List<DayPlanner.Action> actions = w.window.actions();
				for (int i = 0; i < actions.size(); i++) {
					DayPlanner.Action a = actions.get(i);
					// Today's actions, and those of yesterday's windows that reach into today
					if (!LocalDate.ofInstant(a.time(), zone).isBefore(today)) {
						plan.add(planned(w, a, i < w.next));
						runOnEnd(w.trigger(), a, now).ifPresent(plan::add);
					}
				}
			}
		}
		plan.sort(Comparator.comparing(PlannedAction::time));
		List<Problem> allProblems = new ArrayList<>();
		problems.values().forEach(allProblems::addAll);
		return new Status(simulationRunning, plan, List.copyOf(history), allProblems,
				resting.getOrDefault(today, List.of()).stream().map(Trigger::name).toList());
	}

	/** Plans one trigger anew after it was created, changed or deleted. */
	private synchronized void triggerChanged(String id) {
		Instant now = clock.instant();
		Optional<Trigger> changed = triggers.get(id);
		for (Map.Entry<LocalDate, List<PlannedWindow>> entry : windows.entrySet()) {
			List<PlannedWindow> list = entry.getValue();
			for (PlannedWindow w : List.copyOf(list)) {
				if (!w.trigger().id().equals(id)) {
					continue;
				}
				list.remove(w);
				// A window that is switched on right now is switched off; the new plan may switch it on again.
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (w.running(now) && current.isPresent() && current.get().kind().on() && allowed(w.trigger())) {
					String result = set(w, false, "end (trigger changed)", now);
					noteEndedEarly(w, now, "trigger changed", "Trigger geändert", result, false);
				}
			}
			problems.get(entry.getKey()).removeIf(p -> p.triggerId().equals(id));
			resting.get(entry.getKey()).removeIf(t -> t.id().equals(id));
			if (changed.isPresent()) {
				plan(changed.get(), entry.getKey(), now);
			}
		}
	}

	private void planDay(LocalDate date, Instant now) {
		windows.put(date, new ArrayList<>());
		problems.put(date, new ArrayList<>());
		resting.put(date, new ArrayList<>());
		for (Trigger trigger : triggers.list()) {
			plan(trigger, date, now);
		}
	}

	/**
	 * Plans a trigger on a day: a normal trigger by its own times and weekdays, a calendar trigger
	 * once for each of its calendar entries starting that day.
	 */
	private void plan(Trigger trigger, LocalDate date, Instant now) {
		if (!trigger.calendar()) {
			planWindow(trigger, date, null, now);
			return;
		}
		boolean entry = false;
		for (CalendarSlots.Slot slot : calendar.slots(date)) {
			if (slot.triggerId().equals(trigger.id())) {
				entry = true;
				planSlot(trigger, slot, date, now);
			}
		}
		if (!entry) {
			// The planning at 18:00 creates no entry for such a day.
			planner.problem(trigger, date)
				.ifPresent(p -> problems.get(date)
					.add(new Problem(trigger.id(), trigger.name(), date, NO_ENTRY + p)));
		}
	}

	private void planSlot(Trigger trigger, CalendarSlots.Slot slot, LocalDate date, Instant now) {
		planWindow(slotTrigger(trigger, slot), date, slot, now);
	}

	/**
	 * The entry's times replace start and end of the trigger; its random scatter, pauses and
	 * conditions stay. The trigger's offset does not count for an entry (it belongs to the trigger's
	 * own times), nor do its weekdays.
	 */
	private Trigger slotTrigger(Trigger trigger, CalendarSlots.Slot slot) {
		TimePoint start = new TimePoint(TimePoint.Kind.TIME, slot.start().atZone(zone).toLocalTime(), 0,
				trigger.start().randomMinutes());
		TimePoint end = new TimePoint(TimePoint.Kind.TIME, slot.end().atZone(zone).toLocalTime(), 0,
				trigger.end().randomMinutes());
		return trigger.withTimes(start, end, EnumSet.allOf(DayOfWeek.class));
	}

	/**
	 * After the calendar entries changed: windows of removed entries end, new entries are planned.
	 * An entry whose times changed (same UID) keeps its window where it can, so that a running
	 * window is not switched off and on again.
	 */
	private synchronized void calendarChanged() {
		Instant now = clock.instant();
		for (Map.Entry<LocalDate, List<PlannedWindow>> entry : windows.entrySet()) {
			LocalDate date = entry.getKey();
			List<CalendarSlots.Slot> slots = new ArrayList<>(calendar.slots(date));
			List<PlannedWindow> list = entry.getValue();
			List<PlannedWindow> gone = new ArrayList<>();
			for (PlannedWindow w : List.copyOf(list)) {
				if (w.slot == null) {
					continue;
				}
				Optional<CalendarSlots.Slot> same = slots.stream()
					.filter(slot -> slot.triggerId().equals(w.trigger().id()) && slot.key().equals(w.slot.key()))
					.findFirst();
				if (same.isPresent()) {
					slots.remove(same.get());
				}
				else {
					gone.add(w);
				}
			}
			for (PlannedWindow w : gone) {
				list.remove(w);
				List<CalendarSlots.Slot> moved = slots.stream()
					.filter(slot -> slot.triggerId().equals(w.trigger().id()) && slot.uid().equals(w.slot.uid()))
					.toList();
				long oldWithUid = gone.stream()
					.filter(o -> o.trigger().id().equals(w.trigger().id()) && w.slot.uid().equals(o.slot.uid()))
					.count();
				Optional<Trigger> trigger = triggers.get(w.trigger().id()).filter(Trigger::calendar);
				if (moved.size() == 1 && oldWithUid == 1 && trigger.isPresent()) {
					slots.remove(moved.getFirst());
					entryChanged(w, trigger.get(), moved.getFirst(), date, now);
				}
				else {
					switchOff(w, "end (calendar entry removed)", "Kalendertermin gelöscht", now);
				}
			}
			for (CalendarSlots.Slot slot : slots) {
				triggers.get(slot.triggerId())
					.filter(Trigger::calendar)
					.ifPresent(t -> {
						problems.get(date)
							.removeIf(p -> p.triggerId().equals(t.id()) && p.message().startsWith(NO_ENTRY));
						planSlot(t, slot, date, now);
					});
			}
		}
	}

	/**
	 * The times of the entry of a window changed. A running window only gets its new end; it is
	 * switched off only if the entry now starts later or has already ended. A window that has stopped
	 * stays as it is when its entry was shortened to the actual end.
	 */
	private void entryChanged(PlannedWindow old, Trigger trigger, CalendarSlots.Slot slot, LocalDate date,
			Instant now) {
		if (done(slot, now) && (old.aborted != null || old.endNoted)) {
			old.slot = slot;
			windows.get(date).add(old);
			return;
		}
		Trigger changed = slotTrigger(trigger, slot);
		if (!old.running(now)) {
			planWindow(changed, date, slot, now);
			return;
		}
		Optional<DayPlanner.Window> fresh = draw(changed, slot, date);
		if (fresh.isEmpty() || fresh.get().start().isAfter(now) || !fresh.get().end().isAfter(now)) {
			switchOff(old, "end (calendar entry changed)", "Kalendertermin geändert", now);
			if (!slot.end().isAfter(now)) {
				old.slot = slot;
				noteEnd(old, now, "ended: calendar entry changed", "ok", null, false);
			}
			fresh.ifPresent(window -> add(window, slot, now));
			return;
		}
		Instant end = fresh.get().end();
		List<DayPlanner.Action> actions = new ArrayList<>();
		for (DayPlanner.Action action : old.window.actions()) {
			if (action.kind() != DayPlanner.Kind.END && action.time().isBefore(end)) {
				actions.add(action);
			}
		}
		actions.add(new DayPlanner.Action(end, DayPlanner.Kind.END));
		PlannedWindow w = new PlannedWindow(
				new DayPlanner.Window(changed, date, old.window.start(), end, List.copyOf(actions)), slot, old.radio);
		w.next = Math.min(old.next, actions.size() - 1);
		w.aborted = old.aborted;
		w.lastWrite = old.lastWrite;
		w.started = old.started;
		if (w.started) {
			ranSlots.put(slot.key(), date);
		}
		w.startNoted = old.startNoted;
		w.endNoted = old.endNoted;
		windows.get(date).add(w);
		if (w.radio != null && w.started && w.aborted == null && !w.endNoted && allowed(changed) && radioSwitch != null) {
			radioSwitch.start(radioRun(w));
		}
		log.info("Calendar entry of trigger '{}' changed: the running window now ends at {}", trigger.id(), end);
	}

	/** Sets the end value if the window is running and switched on right now. */
	private void switchOff(PlannedWindow w, String kind, String phoneReason, Instant now) {
		Optional<DayPlanner.Action> current = w.currentAction(now);
		if (w.running(now) && current.isPresent() && current.get().kind().on() && w.aborted == null
				&& allowed(w.trigger())) {
			String result = set(w, false, kind, now);
			if (w.started && !w.endNoted) {
				reportEndedEarly(w, now, phoneReason, result);
			}
		}
	}

	/** Plans the window of a trigger on a day and brings it to its current state. */
	private void planWindow(Trigger trigger, LocalDate date, CalendarSlots.Slot slot, Instant now) {
		draw(trigger, slot, date)
			// Drawn anew (e.g. after a restart), the random scatter must not play a finished entry again.
			.filter(window -> slot == null || !done(slot, now) || !window.end().isAfter(now))
			.ifPresent(window -> add(window, slot, now));
	}

	/** Whether the entry ran and is over. */
	private static boolean done(CalendarSlots.Slot slot, Instant now) {
		return slot.ran() && !slot.end().isAfter(now);
	}

	/** The window of a trigger on a day; a reason why there is none is noted as a problem. */
	private Optional<DayPlanner.Window> draw(Trigger trigger, CalendarSlots.Slot slot, LocalDate date) {
		String blocked = Variables.blockedTarget(trigger.variable());
		if (blocked != null && trigger.active()) {
			problems.get(date).add(new Problem(trigger.id(), trigger.name(), date, blocked));
			log.warn("Trigger '{}' is not carried out: {}", trigger.id(), blocked);
			return Optional.empty();
		}
		RandomGenerator numbers = random;
		boolean rests = false;
		if (trigger.radio() != null) {
			numbers = radioRandom(trigger, slot, date, "times");
			rests = numbers.nextInt(100) >= trigger.radio().percent() && !trigger.calendar();
		}
		Optional<DayPlanner.Result> result = planner.plan(trigger, date, numbers);
		if (result.isEmpty()) {
			return Optional.empty();
		}
		if (result.get().window().isEmpty()) {
			String message = result.get().problem();
			problems.get(date).add(new Problem(trigger.id(), trigger.name(), date, message));
			log.warn("Trigger '{}' cannot be planned for {}: {}", trigger.id(), date, message);
			return Optional.empty();
		}
		if (rests) {
			resting.get(date).add(trigger);
			log.info("Trigger '{}' does not play on {}: by its probability", trigger.id(), date);
			return Optional.empty();
		}
		return result.get().window();
	}

	private static String holder(Trigger trigger, CalendarSlots.Slot slot) {
		return "trigger " + trigger.id() + (slot == null ? "" : " (" + slot.uid() + ")");
	}

	/**
	 * The random numbers of a window with radio. They stay the same after a restart, otherwise a radio that
	 * is already playing could change, or play a second time that day.
	 */
	private RandomGenerator radioRandom(Trigger trigger, CalendarSlots.Slot slot, LocalDate date, String use) {
		return radioSwitch == null ? random : radioSwitch.random(holder(trigger, slot) + " " + date + " " + use);
	}

	/** Adds a planned window and brings it to its current state. */
	private void add(DayPlanner.Window window, CalendarSlots.Slot slot, Instant now) {
		LocalDate date = window.date();
		PlannedWindow w = new PlannedWindow(window, slot, window.trigger().radio() == null ? null
				: window.trigger().radio().shuffled(radioRandom(window.trigger(), slot, date, "choice")));
		List<DayPlanner.Action> actions = w.window.actions();
		while (w.next < actions.size() && !actions.get(w.next).time().isAfter(now)) {
			w.next++;
		}
		windows.get(date).add(w);
		// Catch up only inside a running window; an ended window is not touched again.
		if (w.running(now)) {
			execute(w, actions.get(w.next - 1), now);
		}
	}

	/** Follows changes of the simulation switch, also those made by the admin or over set_variable. */
	private void syncSimulation(Instant now, boolean onReturn) {
		boolean running = readSimulation();
		if (running == simulationRunning) {
			return;
		}
		simulationRunning = running;
		log.info("Presence simulation {}.", running ? "started" : "stopped");
		if (!running && radioSwitch != null) {
			radioSwitch.simulationStopped();
		}
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (!w.running(now)) {
					continue;
				}
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (current.isEmpty()) {
					continue;
				}
				if (onReturn && switchesOnlyVariable(w)) {
					if (current.get().kind().on() && w.aborted == null && needsSimulation(w.trigger())) {
						leaveOn(w, now);
					}
				}
				else if (!w.trigger().onlyDuringSimulation()) {
					continue;
				}
				else if (running) {
					execute(w, current.get(), now);
				}
				else if (current.get().kind().on()) {
					String result = set(w, false, "end (simulation stopped)", now);
					noteEndedEarly(w, now, "simulation stopped", "Simulation gestoppt", result, false);
				}
			}
		}
	}

	private static boolean switchesOnlyVariable(PlannedWindow w) {
		return w.trigger().climate() == null && w.trigger().radio() == null;
	}

	/** Also a trigger that runs without the mark but has the simulation as a condition. */
	private static boolean needsSimulation(Trigger trigger) {
		return trigger.onlyDuringSimulation() || trigger.conditions()
			.stream()
			.anyMatch(c -> Variables.PRESENCE_SIMULATION.equals(c.variable()) && !c.operator().numeric() && c.test(true));
	}

	/** Lets the variable of a window go without switching it off. */
	private void leaveOn(PlannedWindow w, Instant now) {
		Trigger trigger = w.trigger();
		registry.holds().release(trigger.variable(), w.holder());
		if (!trigger.onlyDuringSimulation()) {
			// Otherwise its condition would end it at the next tick.
			w.aborted = "somebody came home";
		}
		log.info("Trigger '{}' leaves '{}' as it is: somebody came home", trigger.id(), trigger.variable());
		record(trigger, trigger.value(), "end (somebody came home)", "left on", now);
		noteEndedEarly(w, now, "somebody came home", "jemand ist zu Hause", "left on", false);
	}

	private void execute(PlannedWindow w, DayPlanner.Action action, Instant now) {
		Trigger trigger = w.trigger();
		String value = action.kind().on() ? trigger.value() : trigger.endValue();
		String kind = action.kind().name().toLowerCase();
		if (w.aborted != null) {
			record(trigger, value, kind, "skipped: " + w.aborted, now);
			return;
		}
		if (!allowed(trigger)) {
			record(trigger, value, kind, "skipped: simulation not running", now);
			if (action.kind().on() && !w.startNoted) {
				w.startNoted = true;
				note(w, now, "not started: simulation not running" + conditionValues(trigger), notStarted(w));
				report(w, now, "ausgefallen: Simulation läuft nicht");
			}
			return;
		}
		if (action.kind().on()) {
			String failed = failedCondition(trigger);
			if (failed != null) {
				// Checked before switching on, so the trigger does not start and stop again at once.
				w.aborted = "condition not met (" + failed + ")";
				log.info("Trigger '{}' does not switch on: condition not met ({})", trigger.id(), failed);
				record(trigger, value, kind, "skipped: " + w.aborted, now);
				if (w.started) {
					noteEndedEarly(w, now, w.aborted + conditionValues(trigger), "Bedingung nicht erfüllt (" + failed + ")",
							"ok", true);
				}
				else {
					w.startNoted = true;
					note(w, now, "not started: " + w.aborted + conditionValues(trigger), notStarted(w));
					report(w, now, "ausgefallen: Bedingung nicht erfüllt (" + failed + ")");
				}
				return;
			}
		}
		// After a restart within a window the variable still has the value: no new start to report.
		boolean device = trigger.climate() != null || trigger.radio() != null;
		boolean resumed = resuming && action.kind().on() && !device && hasValue(trigger.variable(), trigger.value());
		String result = set(w, action.kind().on(), kind, now);
		if (result.equals(PENDING)) {
			return;
		}
		if (action.kind().on()) {
			started(w, result, resumed || device, now);
		}
		else if (action.kind() == DayPlanner.Kind.END) {
			noteEnd(w, now, "ended", result, null, false);
		}
	}

	/** Notes and reports that the window was switched on, or that this failed. */
	private void started(PlannedWindow w, String result, boolean resumed, Instant now) {
		Trigger trigger = w.trigger();
		if (!result.equals("ok")) {
			if (!w.startNoted) {
				w.startNoted = true;
				note(w, now, "start failed: " + result + conditionValues(trigger), notStarted(w));
				report(w, now, "ausgefallen: Einschalten fehlgeschlagen");
			}
		}
		else if (!w.started || w.endNoted) {
			// The first start, or a new one after the simulation was stopped in between
			w.started = true;
			w.startNoted = true;
			w.endNoted = false;
			if (w.slot != null) {
				ranSlots.put(w.slot.key(), w.window.date());
			}
			note(w, now, "started" + conditionValues(trigger), CalendarSlots.Outcome.of(CalendarMark.NONE));
			if (!resumed) {
				report(w, now, "gestartet");
			}
		}
	}

	/** What became of a command to an air conditioner. */
	private synchronized void climateEvent(ClimateSwitch.Event event) {
		Instant now = clock.instant();
		ClimateSwitch.Run run = event.run();
		String value = event.kind() == ClimateSwitch.Kind.STARTED || event.kind() == ClimateSwitch.Kind.START_FAILED
				? run.value() : run.endValue();
		ClimateTarget target = run.target();
		String device = target.room() + ": " + switch (event.kind()) {
			case STARTED, START_FAILED -> target.describeSettings();
			case RUN_ON -> "fan only";
			case ENDED, END_FAILED -> "off";
		};
		String kind = switch (event.kind()) {
			case STARTED, START_FAILED -> "start";
			case RUN_ON -> "run-on";
			case ENDED, END_FAILED -> "end";
		};
		boolean failed = event.kind() == ClimateSwitch.Kind.START_FAILED
				|| event.kind() == ClimateSwitch.Kind.END_FAILED;
		record(new ExecutedAction(now, run.triggerId(), run.triggerName(), run.variable(), value, kind,
				failed ? "error: " + event.detail() : event.detail(), device, false));
		if (event.kind() == ClimateSwitch.Kind.END_FAILED && run.notifyPhone()) {
			phone.send(now, run.triggerName() + ": Klimagerät lässt sich nicht ausschalten, bitte prüfen");
		}
		if (event.kind() != ClimateSwitch.Kind.STARTED && event.kind() != ClimateSwitch.Kind.START_FAILED) {
			return;
		}
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (w.holder().equals(run.holder()) && w.running(now) && w.aborted == null) {
					started(w, failed ? "error: " + event.detail() : "ok", false, now);
				}
			}
		}
	}

	/** What became of a command to the radio. */
	private synchronized void radioEvent(RadioSwitch.Event event) {
		Instant now = clock.instant();
		RadioSwitch.Run run = event.run();
		RadioSwitch.Kind what = event.kind();
		PlannedWindow w = windows.values()
			.stream()
			.flatMap(List::stream)
			.filter(p -> p.holder().equals(run.holder()) && p.running(now) && p.aborted == null)
			.findFirst()
			.orElse(null);
		boolean on = what == RadioSwitch.Kind.STARTED;
		String result = switch (what) {
			case STARTED -> "ok";
			case SKIPPED -> "skipped: " + event.detail();
			case END_FAILED -> "error: " + event.detail();
			case ENDED, ENDED_EARLY -> event.detail();
		};
		if (run.variable() != null && what != RadioSwitch.Kind.SKIPPED) {
			String variable = follow(run, on, now);
			if (!variable.equals("ok")) {
				result += "; variable " + variable;
			}
		}
		record(new ExecutedAction(now, run.triggerId(), run.triggerName(), run.variable(),
				on || what == RadioSwitch.Kind.SKIPPED ? run.value() : run.endValue(),
				on || what == RadioSwitch.Kind.SKIPPED ? "start" : "end", result, event.device(), true));
		if (what == RadioSwitch.Kind.END_FAILED && run.notifyPhone()) {
			phone.send(now, run.triggerName() + ": Radio lässt sich nicht stoppen, bitte prüfen");
		}
		if (w == null) {
			return;
		}
		switch (what) {
			case STARTED -> {
				w.lastWrite = run.variable() == null ? null : now;
				started(w, "ok", false, now);
			}
			case SKIPPED -> {
				w.aborted = event.detail();
				if (!w.startNoted) {
					w.startNoted = true;
					note(w, now, "not started: " + event.detail(), notStarted(w));
					report(w, now, "ausgefallen: Radio nicht gestartet, Grund im Ereignislog");
				}
			}
			case ENDED_EARLY -> {
				w.aborted = event.detail();
				noteEndedEarly(w, now, event.detail(), "Radio beendet, Grund im Ereignislog", "ok", true);
			}
			case ENDED, END_FAILED -> w.lastWrite = null;
		}
	}

	/** Keeps the variable of a run in step with the radio. */
	private String follow(RadioSwitch.Run run, boolean on, Instant now) {
		VariableHolds holds = registry.holds();
		if (on) {
			holds.hold(run.variable(), run.holder());
		}
		else if (!holds.release(run.variable(), run.holder())) {
			return "still held by " + String.join(", ", holds.holders(run.variable()));
		}
		try {
			if (on) {
				registry.setAndResend(run.variable(), run.value(), ChangeSource.TRIGGER, run.triggerName());
			}
			else {
				registry.set(run.variable(), run.endValue(), ChangeSource.TRIGGER, run.triggerName());
			}
			return "ok";
		}
		catch (RuntimeException e) {
			log.warn("Trigger '{}' could not set '{}': {}", run.triggerId(), run.variable(), e.getMessage());
			return "not set: " + e.getMessage();
		}
	}

	/** The outcome of a window that does not start; its entry may have run before the trigger was changed. */
	private CalendarSlots.Outcome notStarted(PlannedWindow w) {
		boolean ran = w.slot != null && ranSlots.containsKey(w.slot.key());
		return CalendarSlots.Outcome.of(ran ? CalendarMark.RAN : CalendarMark.SKIPPED);
	}

	/**
	 * Notes an end before the planned one; the calendar entry is shortened to it, unless the
	 * variable could not be switched off.
	 *
	 * @param phoneReason the reason for the message to the phone, without the values of the conditions
	 * @param settled     whether the window certainly stays off
	 */
	private void noteEndedEarly(PlannedWindow w, Instant now, String reason, String phoneReason, String result,
			boolean settled) {
		if (w.started && !w.endNoted) {
			reportEndedEarly(w, now, phoneReason, result);
		}
		String planned = w.slot == null ? "" : " (planned until " + NOTE_TIME.format(w.slot.end().atZone(zone)) + ")";
		noteEnd(w, now, "ended early" + planned + ": " + reason, result, result.startsWith("error") ? null : now,
				settled);
	}

	private void reportEndedEarly(PlannedWindow w, Instant now, String reason, String result) {
		String off = result.startsWith("error") ? " – Ausschalten fehlgeschlagen!"
				: result.startsWith("skipped") ? " – bleibt an, weil noch etwas anderes die Variable hält"
				: result.equals("left on") ? " – bleibt an" : "";
		report(w, now, "vorzeitig gestoppt: " + reason + off);
	}

	/**
	 * Reports to the phone if the trigger has that switched on. The messages are in German and pass
	 * a foreign server, so they hold only the trigger's name, what happened and the reason.
	 */
	private void report(PlannedWindow w, Instant now, String text) {
		if (w.trigger().notifyPhone()) {
			phone.send(now, w.trigger().name() + " " + text);
		}
	}

	/** Notes the end in the calendar entry once; a result other than ok is added. */
	private void noteEnd(PlannedWindow w, Instant now, String text, String result, Instant stopped, boolean settled) {
		if (w.endNoted || !w.startNoted || !w.started && w.aborted != null) {
			return;
		}
		w.endNoted = true;
		note(w, now, result.equals("ok") ? text : text + " (" + result + ")",
				w.started ? new CalendarSlots.Outcome(CalendarMark.RAN, stopped, settled) : null);
	}

	/** Adds a line with the time to the calendar entry of a calendar trigger's window. */
	private void note(PlannedWindow w, Instant now, String text, CalendarSlots.Outcome outcome) {
		if (w.slot != null) {
			calendar.note(w.slot, NOTE_TIME.format(now.atZone(zone)) + " " + text, outcome);
		}
	}

	/** The trigger's conditions with their current values, e.g. {@code ", ga.bewaesserung on: true"}. */
	private String conditionValues(Trigger trigger) {
		if (trigger.conditions().isEmpty()) {
			return "";
		}
		List<String> parts = new ArrayList<>();
		for (Condition c : trigger.conditions()) {
			parts.add(c + ": " + currentValue(c));
		}
		return " – " + String.join(", ", parts);
	}

	/** The value a condition is tested against right now, {@code unknown} if there is none. */
	private String currentValue(Condition c) {
		if (c.historian()) {
			return conditionValues.statistic(c.historianId(), c.statistic(), c.hours())
				.map(java.math.BigDecimal::toPlainString)
				.orElse("unknown");
		}
		if (c.isWeather()) {
			return weatherValues.value(c.weather()).map(java.math.BigDecimal::toPlainString).orElse("unknown");
		}
		if (c.isClimate()) {
			return (c.operator().numeric()
					? climateValues.number(c.room(), c.climate()).map(java.math.BigDecimal::toPlainString)
					: climateValues.on(c.room()).map(on -> on ? "on" : "off")).orElse("unknown");
		}
		String value = registry.get(c.variable()).map(v -> v.value().value()).orElse(null);
		return value == null || value.isBlank() ? "unknown" : value;
	}

	/**
	 * Running windows that are switched on end as soon as one of their conditions is no longer
	 * fulfilled; they stay off for the rest of the window.
	 */
	private void checkRunningConditions(Instant now) {
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (w.trigger().conditions().isEmpty() || w.aborted != null || !w.running(now)
						|| !allowed(w.trigger())) {
					continue;
				}
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (current.isEmpty() || !current.get().kind().on()) {
					continue;
				}
				String failed = failedCondition(w.trigger());
				if (failed != null) {
					w.aborted = "condition no longer met (" + failed + ")";
					log.info("Trigger '{}' ends early: condition no longer met ({})", w.trigger().id(), failed);
					String result = set(w, false, "end (" + w.aborted + ")", now);
					noteEndedEarly(w, now, w.aborted + conditionValues(w.trigger()),
							"Bedingung nicht mehr erfüllt (" + failed + ")", result, true);
				}
			}
		}
	}

	/**
	 * Windows that are switched on write their value to the CCU again every {@link #KEEP_ALIVE}
	 * (once per variable), as long as the variable still has the trigger's value. Nothing is saved
	 * or written to the event log.
	 */
	private void keepAlive(Instant now) {
		Set<String> refreshed = new HashSet<>();
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (w.lastWrite == null || w.aborted != null || !w.running(now) || !allowed(w.trigger())
						|| Duration.between(w.lastWrite, now).compareTo(KEEP_ALIVE) < 0) {
					continue;
				}
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (current.isEmpty() || !current.get().kind().on()) {
					continue;
				}
				String variable = w.trigger().variable();
				if (refreshed.contains(variable)) {
					w.lastWrite = now;
					continue;
				}
				if (!hasValue(variable, w.trigger().value())) {
					continue;
				}
				registry.refresh(variable);
				refreshed.add(variable);
				w.lastWrite = now;
				log.debug("Trigger '{}' writes '{}' = {} again (keep-alive)", w.trigger().id(), variable,
						w.trigger().value());
			}
		}
	}

	/** Whether the variable has the value right now (a manual change in between is respected). */
	private boolean hasValue(String key, String value) {
		return registry.get(key).map(v -> {
			try {
				return v.definition().type().normalize(value).equals(v.value().value());
			}
			catch (IllegalArgumentException e) {
				return false;
			}
		}).orElse(false);
	}

	/**
	 * The first condition that is known not to be fulfilled, or {@code null}. A value that is not
	 * known (no value, unreadable, the CCU-Historian, Open-Meteo or Sensibo not reachable) counts as fulfilled, so that the
	 * trigger runs as planned.
	 */
	private String failedCondition(Trigger trigger) {
		for (Condition c : trigger.conditions()) {
			Optional<Boolean> result = evaluate(c);
			if (result.isPresent() && !result.get()) {
				return c.toString();
			}
		}
		return null;
	}

	Optional<Boolean> evaluate(Condition c) {
		if (c.historian()) {
			return conditionValues.statistic(c.historianId(), c.statistic(), c.hours()).map(c::test);
		}
		if (c.isWeather()) {
			return weatherValues.value(c.weather()).map(c::test);
		}
		if (c.isClimate()) {
			return c.operator().numeric() ? climateValues.number(c.room(), c.climate()).map(c::test)
					: climateValues.on(c.room()).map(c::test);
		}
		String value = registry.get(c.variable()).map(v -> v.value().value()).orElse(null);
		if (value == null || value.isBlank()) {
			return Optional.empty();
		}
		if (!c.operator().numeric()) {
			return switch (value) {
				case "true" -> Optional.of(c.test(true));
				case "false" -> Optional.of(c.test(false));
				default -> Optional.empty();
			};
		}
		try {
			return Optional.of(c.test(new java.math.BigDecimal(value)));
		}
		catch (NumberFormatException e) {
			return Optional.empty();
		}
	}

	/**
	 * Sets the value ({@code on}) or the end value and returns the result as recorded ({@code ok},
	 * {@code skipped: ...} or {@code error: ...}). The shared hold rule applies: setting the value
	 * holds the variable, the end value is set only when no other trigger or camera still holds it.
	 */
	private String set(PlannedWindow w, boolean on, String kind, Instant now) {
		Trigger trigger = w.trigger();
		if (trigger.climate() != null) {
			return switchClimate(w, on, kind, now);
		}
		if (trigger.radio() != null) {
			return switchRadio(w, on, kind, now);
		}
		String value = on ? trigger.value() : trigger.endValue();
		VariableHolds holds = registry.holds();
		String holder = w.holder();
		if (on) {
			holds.hold(trigger.variable(), holder);
		}
		else if (!holds.release(trigger.variable(), holder)) {
			List<String> others = holds.holders(trigger.variable());
			log.info("Trigger '{}' ({}) leaves '{}' as it is: still held by {}", trigger.id(), kind,
					trigger.variable(), others);
			String result = "skipped: still held by " + String.join(", ", others);
			record(trigger, value, kind, result, now);
			return result;
		}
		try {
			if (on) {
				// Written to the CCU even if the variable already has the value
				registry.setAndResend(trigger.variable(), value, ChangeSource.TRIGGER, trigger.name());
				w.lastWrite = now;
			}
			else {
				registry.set(trigger.variable(), value, ChangeSource.TRIGGER, trigger.name());
			}
			log.info("Trigger '{}' ({}) set '{}' to {}", trigger.id(), kind, trigger.variable(), value);
			record(trigger, value, kind, "ok", now);
			return "ok";
		}
		catch (RuntimeException e) {
			log.warn("Trigger '{}' ({}) could not set '{}': {}", trigger.id(), kind, trigger.variable(),
					e.getMessage());
			String result = "error: " + e.getMessage();
			record(trigger, value, kind, result, now);
			return result;
		}
	}

	/**
	 * Hands the window over to the air conditioner, which also keeps the variable in step. Whether
	 * switching on worked comes later as an event.
	 */
	private String switchClimate(PlannedWindow w, boolean on, String kind, Instant now) {
		Trigger t = w.trigger();
		if (climateSwitch == null) {
			String result = "error: Sensibo is not configured";
			record(t, on ? t.value() : t.endValue(), kind, result, now);
			return result;
		}
		if (!on) {
			log.info("Trigger '{}' ({}) ends the run of the air conditioner '{}'", t.id(), kind, t.climate().room());
			climateSwitch.end(w.holder());
			return "ok";
		}
		return climateSwitch.start(new ClimateSwitch.Run(w.holder(), t.id(), t.name(), t.notifyPhone(), t.climate(),
				t.variable(), t.value(), t.endValue())) ? "ok" : PENDING;
	}

	/** Hands the window over to the radio. Whether it plays comes later as an event. */
	private String switchRadio(PlannedWindow w, boolean on, String kind, Instant now) {
		Trigger t = w.trigger();
		if (radioSwitch == null) {
			String result = "error: the radio is not available";
			record(t, on ? t.value() : t.endValue(), kind, result, now);
			return result;
		}
		if (!on) {
			radioSwitch.end(w.holder(), kind);
			return "ok";
		}
		RadioSwitch.Run run = radioRun(w);
		if (!radioSwitch.start(run)) {
			return PENDING;
		}
		if (run.variable() != null) {
			follow(run, true, now);
			w.lastWrite = now;
		}
		return "ok";
	}

	private static RadioSwitch.Run radioRun(PlannedWindow w) {
		Trigger t = w.trigger();
		return new RadioSwitch.Run(w.holder(), t.id(), t.name(), t.notifyPhone(), w.radio, t.variable(), t.value(),
				t.endValue(), w.window.end());
	}

	private boolean allowed(Trigger trigger) {
		return !trigger.onlyDuringSimulation() || simulationRunning;
	}

	private void record(Trigger trigger, String value, String kind, String result, Instant now) {
		record(new ExecutedAction(now, trigger.id(), trigger.name(), trigger.variable(), value, kind, result,
				trigger.climate() == null ? null : trigger.climate().room(), trigger.radio() != null));
	}

	private void record(ExecutedAction action) {
		history.addFirst(action);
		while (history.size() > HISTORY_SIZE) {
			history.removeLast();
		}
	}

	private boolean readSimulation() {
		return registry.get(Variables.PRESENCE_SIMULATION)
			.map(v -> "true".equals(v.value().value()))
			.orElse(false);
	}

	private PlannedAction planned(PlannedWindow w, DayPlanner.Action action, boolean done) {
		Trigger trigger = w.trigger();
		return new PlannedAction(action.time(), trigger.id(), trigger.name(), trigger.variable(),
				action.kind().on() ? trigger.value() : trigger.endValue(), action.kind().name().toLowerCase(), done,
				w.radio == null ? device(trigger, action.kind().on()) : device(w.radio, action.kind().on()),
				w.radio != null);
	}

	private String device(RadioTarget radio, boolean on) {
		return radioSwitch == null ? "radio"
				: radioSwitch.room(radio) + ": " + (on ? radioSwitch.station(radio) : "off");
	}

	private static String device(Trigger trigger, boolean on) {
		ClimateTarget c = trigger.climate();
		return c == null ? null
				: c.room() + ": " + (on ? c.describeSettings() : c.runOnMinutes() > 0 ? "fan only" : "off");
	}

	/** The end of the run-on, which follows the end of the window. */
	private static Optional<PlannedAction> runOnEnd(Trigger trigger, DayPlanner.Action action, Instant now) {
		ClimateTarget c = trigger.climate();
		if (c == null || c.runOnMinutes() == 0 || action.kind() != DayPlanner.Kind.END) {
			return Optional.empty();
		}
		Instant time = action.time().plus(Duration.ofMinutes(c.runOnMinutes()));
		return Optional.of(new PlannedAction(time, trigger.id(), trigger.name(), trigger.variable(),
				trigger.endValue(), "run-on end", !time.isAfter(now), c.room() + ": off", false));
	}

}
