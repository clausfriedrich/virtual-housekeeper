package de.clausfriedrich.virtualhousekeeper.triggers;

import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A time window in which a variable gets a value: at the start it is set to {@code value}, at the
 * end to {@code endValue}. With {@link Pauses} the window is broken up into on phases and pauses.
 *
 * @param id                   stable identifier, lower case letters, digits and {@code -}
 * @param name                 name shown to the admin and the AI, also in the change log
 * @param active               inactive triggers are kept but never fire
 * @param aiMayEdit            the AI may later change times and values over MCP (stored only for now)
 * @param onlyDuringSimulation fires only while the presence simulation is running
 * @param weekdays             days on which the window starts; not empty
 * @param variable             key of the target variable, {@code null} if the trigger switches only an
 *                             air conditioner; with both, the variable follows the device
 * @param value                value at the start of the window and of every on phase
 * @param endValue             value at the end of the window and during pauses
 * @param start                start of the window
 * @param end                  end of the window; if it lies before the start, it is on the next day;
 *                             or a duration after the start
 * @param pauses               random pauses within the window, {@code null} for none
 * @param conditions           all must be fulfilled for the trigger to switch on; checked at every
 *                             start and while the window runs; empty for none
 * @param calendar             a calendar trigger: it switches only at the times of its calendar
 *                             entries (see {@link #calendarTitle()}); its own times and weekdays are the
 *                             standard from which the housekeeper plans the next day at 18:00
 * @param onOverview           a logged-in user may switch the trigger active and inactive on the
 *                             overview, while the admin allows that in the settings
 * @param symbol               stands before the name in the calendar instead of {@code TR:},
 *                             {@code null} for {@code TR:}
 * @param temperatureDuration  adjusts the length of the entries planned at 18:00 to the temperature,
 *                             only for calendar triggers; {@code null} for the normal duration
 * @param notifyPhone          reports to the phone when the trigger starts, does not start or stops early
 * @param climate              the air conditioner it switches, {@code null} for none
 * @param radio                the radio it plays, {@code null} for none
 * @param group                heading under which the admin page lists it, empty for none
 */
public record Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
		Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
		Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview,
		CalendarSymbol symbol, TemperatureDuration temperatureDuration, boolean notifyPhone,
		ClimateTarget climate, RadioTarget radio, String group) {

	private static final Pattern ID = Pattern.compile("[a-z0-9]+(-[a-z0-9]+)*");

	/** Before the name in the calendar, for triggers without a symbol; always understood. */
	public static final String TITLE_PREFIX = "TR:";

	/** Longest name. */
	public static final int MAX_NAME_LENGTH = 100;

	/** Longest group. */
	public static final int MAX_GROUP_LENGTH = 40;

	public Trigger {
		Objects.requireNonNull(id, "id");
		if (!ID.matcher(id).matches()) {
			throw new IllegalArgumentException("Invalid trigger id '" + id + "'.");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("A name is required.");
		}
		name = name.strip();
		if (name.length() > MAX_NAME_LENGTH) {
			throw new IllegalArgumentException("The name must not be longer than " + MAX_NAME_LENGTH + " characters.");
		}
		if (weekdays == null || weekdays.isEmpty()) {
			throw new IllegalArgumentException("At least one weekday is required.");
		}
		weekdays = Set.copyOf(EnumSet.copyOf(weekdays));
		if (variable == null || variable.isBlank()) {
			if (climate == null && radio == null) {
				throw new IllegalArgumentException("A target variable is required.");
			}
			variable = null;
			value = null;
			endValue = null;
		}
		else {
			Objects.requireNonNull(value, "value");
			Objects.requireNonNull(endValue, "endValue");
		}
		if (climate != null && pauses != null) {
			throw new IllegalArgumentException("Random pauses are not possible with an air conditioner.");
		}
		if (radio != null) {
			if (climate != null) {
				throw new IllegalArgumentException("One trigger cannot switch an air conditioner and play radio.");
			}
			if (pauses != null) {
				throw new IllegalArgumentException("Random pauses are not possible with radio.");
			}
		}
		Objects.requireNonNull(start, "start");
		Objects.requireNonNull(end, "end");
		if (start.duration()) {
			throw new IllegalArgumentException("Only the end can be a duration.");
		}
		conditions = conditions == null ? List.of() : List.copyOf(conditions);
		group = group == null ? "" : group.strip();
		if (group.length() > MAX_GROUP_LENGTH) {
			throw new IllegalArgumentException("The group must not be longer than " + MAX_GROUP_LENGTH + " characters.");
		}
	}

	/** A trigger without a group. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview, CalendarSymbol symbol,
			TemperatureDuration temperatureDuration, boolean notifyPhone, ClimateTarget climate, RadioTarget radio) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, onOverview, symbol, temperatureDuration, notifyPhone, climate, radio, "");
	}

	/** A trigger that plays no radio. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview, CalendarSymbol symbol,
			TemperatureDuration temperatureDuration, boolean notifyPhone, ClimateTarget climate) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, onOverview, symbol, temperatureDuration, notifyPhone, climate, null);
	}

	/** A trigger that switches no air conditioner. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview, CalendarSymbol symbol,
			TemperatureDuration temperatureDuration, boolean notifyPhone) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, onOverview, symbol, temperatureDuration, notifyPhone, null);
	}

	/** A trigger without messages to the phone. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview, CalendarSymbol symbol,
			TemperatureDuration temperatureDuration) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, onOverview, symbol, temperatureDuration, false);
	}

	/** A trigger whose duration does not depend on the temperature. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar, boolean onOverview, CalendarSymbol symbol) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, onOverview, symbol, null);
	}

	/** A trigger that cannot be switched on the overview. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions, boolean calendar) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, calendar, false, null);
	}

	/** A trigger without conditions. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				List.of(), false);
	}

	/** A trigger that is not a calendar trigger. */
	public Trigger(String id, String name, boolean active, boolean aiMayEdit, boolean onlyDuringSimulation,
			Set<DayOfWeek> weekdays, String variable, String value, String endValue, TimePoint start, TimePoint end,
			Pauses pauses, List<Condition> conditions) {
		this(id, name, active, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue, start, end, pauses,
				conditions, false);
	}

	/** The same trigger with other start and end, e.g. the times of a calendar entry. */
	public Trigger withTimes(TimePoint newStart, TimePoint newEnd, Set<DayOfWeek> newWeekdays) {
		return new Trigger(id, name, active, aiMayEdit, onlyDuringSimulation, newWeekdays, variable, value, endValue,
				newStart, newEnd, pauses, conditions, calendar, onOverview, symbol, temperatureDuration, notifyPhone,
				climate, radio, group);
	}

	/** The same trigger switched active or inactive. */
	public Trigger withActive(boolean newActive) {
		return new Trigger(id, name, newActive, aiMayEdit, onlyDuringSimulation, weekdays, variable, value, endValue,
				start, end, pauses, conditions, calendar, onOverview, symbol, temperatureDuration, notifyPhone, climate,
				radio, group);
	}

	/** The title of its calendar entries, e.g. {@code 💧 BEW Kreis 1} or {@code TR: BEW Kreis 1}. */
	public String calendarTitle() {
		return (symbol == null ? TITLE_PREFIX : symbol.emoji()) + " " + name;
	}

	/** Whether the window depends on sunrise or sunset. */
	public boolean astro() {
		return start.astro() || end.astro();
	}

	/** Weekdays in order as short English names, e.g. {@code Mon, Tue}. */
	public String describeWeekdays() {
		if (weekdays.size() == 7) {
			return "daily";
		}
		return EnumSet.copyOf(weekdays).stream()
			.map(d -> d.name().charAt(0) + d.name().substring(1, 3).toLowerCase())
			.collect(Collectors.joining(", "));
	}

	/**
	 * An id derived from the name, e.g. {@code Light living room} becomes {@code light-living-room}.
	 * Characters outside a–z and 0–9 are dropped; umlauts are written out.
	 */
	public static String idFromName(String name) {
		String s = name.toLowerCase().replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss");
		String id = s.replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
		return id.isEmpty() ? "trigger" : id.length() > 50 ? id.substring(0, 50).replaceAll("-+$", "") : id;
	}

}
