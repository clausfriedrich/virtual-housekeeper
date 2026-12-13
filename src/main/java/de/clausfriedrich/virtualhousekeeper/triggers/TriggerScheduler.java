package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
 * becomes false, they are set to their end value at once.
 */
public final class TriggerScheduler implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(TriggerScheduler.class);

	static final int TICK_SECONDS = 10;

	/** How many executed actions the status keeps. */
	static final int HISTORY_SIZE = 50;

	/** A planned switching action of a window. */
	public record PlannedAction(Instant time, String triggerId, String triggerName, String variable, String value,
			String kind, boolean done) {
	}

	/** An action that was carried out or skipped. */
	public record ExecutedAction(Instant time, String triggerId, String triggerName, String variable, String value,
			String kind, String result) {
	}

	/** A trigger that could not be planned for a day, with the reason. */
	public record Problem(String triggerId, String triggerName, LocalDate date, String message) {
	}

	/** Snapshot for the admin page and the MCP tools. */
	public record Status(boolean simulationRunning, List<PlannedAction> plan, List<ExecutedAction> history,
			List<Problem> problems) {
	}

	/** A planned window with the index of its next action still to come. */
	private static final class PlannedWindow {

		final DayPlanner.Window window;

		int next;

		/** Why the window switches nothing any more (a condition failed), {@code null} while it may. */
		String aborted;

		/** The calendar entry of a calendar trigger's window, {@code null} for a normal window. */
		final String slotKey;

		PlannedWindow(DayPlanner.Window window, String slotKey) {
			this.window = window;
			this.slotKey = slotKey;
		}

		/** How the window appears in the hold rule. */
		String holder() {
			return "trigger " + trigger().id() + (slotKey == null ? "" : " (" + slotKey + ")");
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

	/** Windows of the planned days, key: start date. */
	private final Map<LocalDate, List<PlannedWindow>> windows = new LinkedHashMap<>();

	private final Map<LocalDate, List<Problem>> problems = new LinkedHashMap<>();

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

	/**
	 * Connects the calendar; call before {@link #start()}. Calendar triggers then switch at the
	 * times of their entries, and a change of the entries is applied at once.
	 */
	public synchronized void useCalendar(CalendarSlots slots) {
		this.calendar = slots;
		slots.addListener(this::calendarChanged);
	}

	/** Plans yesterday and today, brings running windows to their state and starts the clock tick. */
	public synchronized void start() {
		tick();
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
		for (LocalDate date : List.of(today.minusDays(1), today)) {
			if (!windows.containsKey(date)) {
				planDay(date, now);
			}
		}
		syncSimulation(now);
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
		registry.set(Variables.PRESENCE_SIMULATION, Boolean.toString(running), source);
		syncSimulation(clock.instant());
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
						plan.add(planned(w.trigger(), a, i < w.next));
					}
				}
			}
		}
		plan.sort(Comparator.comparing(PlannedAction::time));
		List<Problem> allProblems = new ArrayList<>();
		problems.values().forEach(allProblems::addAll);
		return new Status(simulationRunning, plan, List.copyOf(history), allProblems);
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
					set(w, false, "end (trigger changed)", now);
				}
			}
			problems.get(entry.getKey()).removeIf(p -> p.triggerId().equals(id));
			if (changed.isPresent()) {
				plan(changed.get(), entry.getKey(), now);
			}
		}
	}

	private void planDay(LocalDate date, Instant now) {
		windows.put(date, new ArrayList<>());
		problems.put(date, new ArrayList<>());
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
		for (CalendarSlots.Slot slot : calendar.slots(date)) {
			if (slot.triggerId().equals(trigger.id())) {
				planSlot(trigger, slot, date, now);
			}
		}
	}

	/**
	 * The entry's times replace start and end of the trigger; its offset, random scatter, pauses
	 * and conditions stay. The weekdays do not count for an entry.
	 */
	private void planSlot(Trigger trigger, CalendarSlots.Slot slot, LocalDate date, Instant now) {
		TimePoint start = new TimePoint(TimePoint.Kind.TIME, slot.start().atZone(zone).toLocalTime(),
				trigger.start().offsetMinutes(), trigger.start().randomMinutes());
		TimePoint end = new TimePoint(TimePoint.Kind.TIME, slot.end().atZone(zone).toLocalTime(),
				trigger.end().offsetMinutes(), trigger.end().randomMinutes());
		planWindow(trigger.withTimes(start, end, EnumSet.allOf(DayOfWeek.class)), date, slot.key(), now);
	}

	/** After the calendar entries changed: windows of removed entries end, new entries are planned. */
	private synchronized void calendarChanged() {
		Instant now = clock.instant();
		for (Map.Entry<LocalDate, List<PlannedWindow>> entry : windows.entrySet()) {
			LocalDate date = entry.getKey();
			List<CalendarSlots.Slot> slots = calendar.slots(date);
			Set<String> keys = new HashSet<>();
			slots.forEach(slot -> keys.add(slot.triggerId() + "|" + slot.key()));
			List<PlannedWindow> list = entry.getValue();
			Set<String> existing = new HashSet<>();
			for (PlannedWindow w : List.copyOf(list)) {
				if (w.slotKey == null) {
					continue;
				}
				String key = w.trigger().id() + "|" + w.slotKey;
				if (keys.contains(key)) {
					existing.add(key);
					continue;
				}
				list.remove(w);
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (w.running(now) && current.isPresent() && current.get().kind().on() && w.aborted == null
						&& allowed(w.trigger())) {
					set(w, false, "end (calendar entry removed)", now);
				}
			}
			for (CalendarSlots.Slot slot : slots) {
				if (existing.contains(slot.triggerId() + "|" + slot.key())) {
					continue;
				}
				triggers.get(slot.triggerId())
					.filter(Trigger::calendar)
					.ifPresent(t -> planSlot(t, slot, date, now));
			}
		}
	}

	/** Plans the window of a trigger on a day and brings it to its current state. */
	private void planWindow(Trigger trigger, LocalDate date, String slotKey, Instant now) {
		String blocked = Variables.blockedTarget(trigger.variable());
		if (blocked != null && trigger.active()) {
			problems.get(date).add(new Problem(trigger.id(), trigger.name(), date, blocked));
			log.warn("Trigger '{}' is not carried out: {}", trigger.id(), blocked);
			return;
		}
		Optional<DayPlanner.Result> result = planner.plan(trigger, date, random);
		if (result.isEmpty()) {
			return;
		}
		if (result.get().window().isEmpty()) {
			String message = result.get().problem();
			problems.get(date).add(new Problem(trigger.id(), trigger.name(), date, message));
			log.warn("Trigger '{}' cannot be planned for {}: {}", trigger.id(), date, message);
			return;
		}
		PlannedWindow w = new PlannedWindow(result.get().window().get(), slotKey);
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
	private void syncSimulation(Instant now) {
		boolean running = readSimulation();
		if (running == simulationRunning) {
			return;
		}
		simulationRunning = running;
		log.info("Presence simulation {}.", running ? "started" : "stopped");
		for (List<PlannedWindow> list : windows.values()) {
			for (PlannedWindow w : list) {
				if (!w.trigger().onlyDuringSimulation() || !w.running(now)) {
					continue;
				}
				Optional<DayPlanner.Action> current = w.currentAction(now);
				if (current.isEmpty()) {
					continue;
				}
				if (running) {
					execute(w, current.get(), now);
				}
				else if (current.get().kind().on()) {
					set(w, false, "end (simulation stopped)", now);
				}
			}
		}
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
			return;
		}
		if (action.kind().on()) {
			String failed = failedCondition(trigger);
			if (failed != null) {
				// Checked before switching on, so the trigger does not start and stop again at once.
				w.aborted = "condition not met (" + failed + ")";
				log.info("Trigger '{}' does not switch on: condition not met ({})", trigger.id(), failed);
				record(trigger, value, kind, "skipped: " + w.aborted, now);
				return;
			}
		}
		set(w, action.kind().on(), kind, now);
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
					set(w, false, "end (" + w.aborted + ")", now);
				}
			}
		}
	}

	/**
	 * The first condition that is known not to be fulfilled, or {@code null}. A value that is not
	 * known (no value, unreadable, the CCU-Historian not reachable) counts as fulfilled, so that the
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
	 * Sets the value ({@code on}) or the end value. The shared hold rule applies: setting the value
	 * holds the variable, the end value is set only when no other trigger or camera still holds it.
	 */
	private void set(PlannedWindow w, boolean on, String kind, Instant now) {
		Trigger trigger = w.trigger();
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
			record(trigger, value, kind, "skipped: still held by " + String.join(", ", others), now);
			return;
		}
		try {
			registry.set(trigger.variable(), value, ChangeSource.TRIGGER, trigger.name());
			log.info("Trigger '{}' ({}) set '{}' to {}", trigger.id(), kind, trigger.variable(), value);
			record(trigger, value, kind, "ok", now);
		}
		catch (RuntimeException e) {
			log.warn("Trigger '{}' ({}) could not set '{}': {}", trigger.id(), kind, trigger.variable(),
					e.getMessage());
			record(trigger, value, kind, "error: " + e.getMessage(), now);
		}
	}

	private boolean allowed(Trigger trigger) {
		return !trigger.onlyDuringSimulation() || simulationRunning;
	}

	private void record(Trigger trigger, String value, String kind, String result, Instant now) {
		history.addFirst(new ExecutedAction(now, trigger.id(), trigger.name(), trigger.variable(), value, kind, result));
		while (history.size() > HISTORY_SIZE) {
			history.removeLast();
		}
	}

	private boolean readSimulation() {
		return registry.get(Variables.PRESENCE_SIMULATION)
			.map(v -> "true".equals(v.value().value()))
			.orElse(false);
	}

	private static PlannedAction planned(Trigger trigger, DayPlanner.Action action, boolean done) {
		return new PlannedAction(action.time(), trigger.id(), trigger.name(), trigger.variable(),
				action.kind().on() ? trigger.value() : trigger.endValue(), action.kind().name().toLowerCase(), done);
	}

}
