package de.clausfriedrich.virtualhousekeeper.triggers;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;

/**
 * All triggers, stored in {@value TriggerStore#FILE}. Checks every trigger against its target
 * variable before saving and tells listeners (the scheduler) which trigger changed. Thread-safe.
 */
public final class TriggerRepository {

	private static final Logger log = LoggerFactory.getLogger(TriggerRepository.class);

	private final TriggerStore store;

	private final VariableRegistry registry;

	private final List<Trigger> triggers;

	private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

	private TriggerRepository(TriggerStore store, VariableRegistry registry) {
		this.store = store;
		this.registry = registry;
		this.triggers = store.load();
	}

	/**
	 * Loads the triggers from the data directory.
	 *
	 * @throws IllegalStateException if the file exists but cannot be read
	 */
	public static TriggerRepository open(Path dataDir, VariableRegistry registry) {
		return new TriggerRepository(new TriggerStore(dataDir), registry);
	}

	/** Called with the id of a trigger after it was created, changed or deleted. */
	public void addListener(Consumer<String> listener) {
		listeners.add(listener);
	}

	/** The trigger with this name, ignoring upper and lower case, as calendar entries name it. */
	public synchronized Optional<Trigger> byName(String name) {
		return triggers.stream().filter(t -> t.name().equalsIgnoreCase(name.strip())).findFirst();
	}

	public synchronized List<Trigger> list() {
		return List.copyOf(triggers);
	}

	public synchronized Optional<Trigger> get(String id) {
		return triggers.stream().filter(t -> t.id().equals(id)).findFirst();
	}

	/**
	 * Checks a trigger against its target variable and returns it with normalized values. An empty
	 * end value of a boolean variable becomes the opposite of the value.
	 *
	 * @throws IllegalArgumentException with a message for the admin if the trigger does not fit
	 */
	public Trigger check(Trigger trigger) {
		// Without a variable the trigger switches only an air conditioner
		VariableDefinition d = trigger.variable() == null ? null : target(trigger.variable());
		if (trigger.calendar() && trigger.conditions()
			.stream()
			.noneMatch(c -> c.variable() != null && c.operator() == Condition.Operator.ON)) {
			throw new IllegalArgumentException("A calendar trigger needs a status variable that must be on, "
					+ "as a condition like 'presence.simulation on'.");
		}
		if (trigger.temperatureDuration() != null && !trigger.calendar()) {
			throw new IllegalArgumentException("Only a calendar trigger can adjust its duration to the temperature.");
		}
		String value = d == null ? null : normalize(d, "value", trigger.value());
		String endValue;
		if (d == null) {
			endValue = null;
		}
		else if (trigger.endValue().isBlank() && d.type() == VariableType.BOOLEAN) {
			endValue = Boolean.toString(!Boolean.parseBoolean(value));
		}
		else {
			endValue = normalize(d, "end value", trigger.endValue());
		}
		return new Trigger(trigger.id(), trigger.name(), trigger.active(), trigger.aiMayEdit(),
				trigger.onlyDuringSimulation(), trigger.weekdays(), d == null ? null : d.key(), value, endValue, trigger.start(),
				trigger.end(), trigger.pauses(), checkConditions(trigger.conditions()), trigger.calendar(),
				trigger.onOverview(), trigger.symbol(), trigger.temperatureDuration(), trigger.notifyPhone(),
				trigger.climate(), trigger.radio(), trigger.group());
	}

	private VariableDefinition target(String key) {
		Variable variable = registry.get(key)
			.orElseThrow(() -> new IllegalArgumentException("Unknown variable '" + key + "'."));
		VariableDefinition d = variable.definition();
		if (!d.writable()) {
			throw new IllegalArgumentException("Variable '" + d.key() + "' is read-only.");
		}
		String blocked = Variables.blockedTarget(d.key());
		if (blocked != null) {
			throw new IllegalArgumentException(blocked);
		}
		return d;
	}

	/**
	 * Variable conditions need an existing variable of the right type: {@code on}/{@code off} a
	 * boolean, {@code <}/{@code >} a number. Historian, weather and climate conditions are checked when they are
	 * evaluated.
	 */
	private List<Condition> checkConditions(List<Condition> conditions) {
		for (Condition c : conditions) {
			if (c.variable() == null) {
				continue;
			}
			VariableDefinition d = registry.get(c.variable())
				.orElseThrow(() -> new IllegalArgumentException(
						"Condition '" + c + "': unknown variable '" + c.variable() + "'."))
				.definition();
			VariableType needed = c.operator().numeric() ? VariableType.NUMBER : VariableType.BOOLEAN;
			if (d.type() != needed) {
				throw new IllegalArgumentException("Condition '" + c + "': '" + c.variable() + "' is of type "
						+ d.type().name().toLowerCase(java.util.Locale.ROOT) + "; use "
						+ (needed == VariableType.BOOLEAN ? "on or off" : "< or >") + ".");
			}
		}
		return conditions;
	}

	/**
	 * Creates a trigger, or replaces the one with the same id.
	 *
	 * @param trigger the trigger; for a new one, {@link #newId(String)} gives a free id
	 * @return the trigger as saved
	 * @throws IllegalArgumentException with a message for the admin if the trigger does not fit
	 */
	public Trigger save(Trigger trigger) {
		Trigger checked = check(trigger);
		synchronized (this) {
			if (checked.calendar()) {
				for (Trigger other : triggers) {
					if (!other.id().equals(checked.id()) && other.name().equalsIgnoreCase(checked.name())) {
						throw new IllegalArgumentException("Another trigger is called '" + other.name()
								+ "'; a calendar trigger needs a name of its own, as the calendar entries name it.");
					}
				}
			}
			List<Trigger> old = new ArrayList<>(triggers);
			int index = indexOf(checked.id());
			if (index >= 0) {
				triggers.set(index, checked);
			}
			else {
				triggers.add(checked);
			}
			try {
				store.save(triggers);
			}
			catch (RuntimeException e) {
				triggers.clear();
				triggers.addAll(old);
				throw e;
			}
		}
		log.info("Trigger '{}' saved.", checked.id());
		notifyListeners(checked.id());
		return checked;
	}

	/** Deletes a trigger; unknown ids are ignored. */
	public void delete(String id) {
		synchronized (this) {
			int index = indexOf(id);
			if (index < 0) {
				return;
			}
			Trigger removed = triggers.remove(index);
			try {
				store.save(triggers);
			}
			catch (RuntimeException e) {
				triggers.add(index, removed);
				throw e;
			}
		}
		log.info("Trigger '{}' deleted.", id);
		notifyListeners(id);
	}

	/** A free id derived from the name. */
	public synchronized String newId(String name) {
		String base = Trigger.idFromName(Objects.requireNonNullElse(name, ""));
		String id = base;
		for (int i = 2; indexOf(id) >= 0; i++) {
			id = base + "-" + i;
		}
		return id;
	}

	private int indexOf(String id) {
		for (int i = 0; i < triggers.size(); i++) {
			if (triggers.get(i).id().equals(id)) {
				return i;
			}
		}
		return -1;
	}

	private void notifyListeners(String id) {
		for (Consumer<String> listener : listeners) {
			try {
				listener.accept(id);
			}
			catch (RuntimeException e) {
				log.error("Error while handling the change of trigger '{}'", id, e);
			}
		}
	}

	private static String normalize(VariableDefinition d, String what, String raw) {
		try {
			return d.type().normalize(raw);
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("The " + what + " does not fit variable '" + d.key() + "': "
					+ e.getMessage());
		}
	}

}
