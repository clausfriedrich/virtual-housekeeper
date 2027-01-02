package de.clausfriedrich.virtualhousekeeper.variables;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;

/**
 * Central registry of all variables. The admin interface and the MCP tools both work on it, so
 * a variable defined in code appears in both without further programming.
 * <p>
 * Settings go to {@value ConfigStore#CONFIG_FILE}, values to {@value ConfigStore#VALUES_FILE},
 * every change of a value to the {@link EventLog}. All methods are thread-safe.
 */
public final class VariableRegistry {

	private static final Logger log = LoggerFactory.getLogger(VariableRegistry.class);

	static final String MASKED = "***";

	private final ConfigStore store;

	private final EventLog events;

	private final Clock clock;

	private final Map<String, VariableDefinition> definitions = new LinkedHashMap<>();

	/** Keys of the variables the admin created; they follow the built-in ones in {@link #definitions}. */
	private final Set<String> customKeys = new LinkedHashSet<>();

	/** Definitions of the custom variables, in the order they were created. */
	private final List<VariableDefinition> custom = new ArrayList<>();

	/** Settings as stored, including those of variables no longer defined in code. */
	private final Map<String, VariableSettings> settings;

	/** Values as stored, including those of variables no longer defined in code. */
	private final Map<String, VariableValue> values;

	private GlobalSettings global;

	private final List<BiConsumer<Variable, ChangeSource>> changeListeners = new CopyOnWriteArrayList<>();

	private final List<Consumer<Variable>> refreshListeners = new CopyOnWriteArrayList<>();

	private final VariableHolds holds = new VariableHolds();

	/** Who holds which variable right now (triggers, cameras); see {@link VariableHolds}. */
	public VariableHolds holds() {
		return holds;
	}

	private VariableRegistry(ConfigStore store, EventLog events, Clock clock, List<VariableDefinition> defs) {
		this.store = store;
		this.events = events;
		this.clock = clock;
		for (VariableDefinition definition : defs) {
			if (definitions.putIfAbsent(definition.key(), definition) != null) {
				throw new IllegalArgumentException("Variable '" + definition.key() + "' is defined twice.");
			}
		}
		ConfigStore.Config config = store.loadConfig();
		this.global = config.global();
		this.settings = config.variables();
		for (VariableDefinition definition : config.custom()) {
			if (definitions.containsKey(definition.key())) {
				log.warn("Ignoring the custom variable '{}': a built-in variable has the same key.", definition.key());
				continue;
			}
			definitions.put(definition.key(), definition);
			customKeys.add(definition.key());
			custom.add(definition);
		}
		this.values = store.loadValues();
		checkStoredData();
	}

	/**
	 * Loads settings and values from the data directory.
	 *
	 * @param dataDir     directory with {@value ConfigStore#CONFIG_FILE} and {@value ConfigStore#VALUES_FILE}
	 * @param definitions the variables defined in code
	 * @param events      receives every change of a value
	 * @throws IllegalStateException if a file exists but cannot be read
	 */
	public static VariableRegistry open(Path dataDir, List<VariableDefinition> definitions, Clock clock,
			EventLog events) {
		return new VariableRegistry(new ConfigStore(dataDir), events, clock, definitions);
	}

	/** Like {@link #open(Path, List, Clock, EventLog)}, without event log (for tests). */
	public static VariableRegistry open(Path dataDir, List<VariableDefinition> definitions, Clock clock) {
		return open(dataDir, definitions, clock, EventLog.discarding());
	}

	/**
	 * Stored settings or values that no longer fit the definition in code (e.g. after a type change)
	 * are reset with a warning instead of stopping the start.
	 */
	private void checkStoredData() {
		definitions.forEach((key, definition) -> {
			VariableSettings s = settings.get(key);
			if (s != null) {
				try {
					settings.put(key, s.validate(definition));
				}
				catch (IllegalArgumentException e) {
					log.warn("Resetting the settings of '{}' to the defaults: {}", key, e.getMessage());
					settings.remove(key);
				}
			}
			VariableValue v = values.get(key);
			if (v != null && v.value() != null) {
				try {
					values.put(key, new VariableValue(definition.type().normalize(v.value()), v.changedAt(), v.source()));
				}
				catch (IllegalArgumentException e) {
					log.warn("Ignoring the stored value of '{}': {}", key, e.getMessage());
					values.remove(key);
				}
			}
		});
	}

	/** All variables defined in code, in the order of definition. */
	public synchronized List<Variable> list() {
		List<Variable> result = new ArrayList<>(definitions.size());
		for (VariableDefinition definition : definitions.values()) {
			result.add(snapshot(definition));
		}
		return result;
	}

	public synchronized Optional<Variable> get(String key) {
		VariableDefinition definition = definitions.get(key);
		return definition == null ? Optional.empty() : Optional.of(snapshot(definition));
	}

	public synchronized GlobalSettings global() {
		return global;
	}

	/** Whether the variable was created by the admin (and can be deleted again). */
	public synchronized boolean isCustom(String key) {
		return customKeys.contains(key);
	}

	/**
	 * Adds a variable created by the admin, with the default settings.
	 *
	 * @throws IllegalArgumentException with a message for the admin if the key is taken
	 */
	public void addCustom(VariableDefinition definition) {
		addCustom(definition, VariableSettings.DEFAULT);
	}

	/**
	 * Adds a variable created by the admin together with its settings.
	 *
	 * @throws IllegalArgumentException with a message for the admin if the key is taken or the
	 *                                  settings do not fit
	 */
	public synchronized void addCustom(VariableDefinition definition, VariableSettings initial) {
		Objects.requireNonNull(definition, "definition");
		if (!definition.writable()) {
			throw new IllegalArgumentException("A custom variable must be writable.");
		}
		if (definitions.containsKey(definition.key())) {
			throw new IllegalArgumentException("A variable with the key '" + definition.key() + "' already exists.");
		}
		VariableSettings checked = initial.validate(definition);
		definitions.put(definition.key(), definition);
		customKeys.add(definition.key());
		custom.add(definition);
		if (!checked.equals(VariableSettings.DEFAULT)) {
			settings.put(definition.key(), checked);
		}
		try {
			saveConfig();
		}
		catch (RuntimeException e) {
			settings.remove(definition.key());
			definitions.remove(definition.key());
			customKeys.remove(definition.key());
			custom.remove(definition);
			throw e;
		}
		log.info("Custom variable '{}' created.", definition.key());
	}

	/**
	 * Deletes a variable created by the admin, together with its settings. Its last value stays in
	 * {@value ConfigStore#VALUES_FILE}, like that of a variable removed from code.
	 *
	 * @throws IllegalArgumentException if it is not a custom variable
	 */
	public synchronized void removeCustom(String key) {
		if (!customKeys.contains(key)) {
			throw new IllegalArgumentException("'" + key + "' is not a custom variable.");
		}
		VariableDefinition definition = definitions.remove(key);
		VariableSettings oldSettings = settings.remove(key);
		customKeys.remove(key);
		int index = custom.indexOf(definition);
		custom.remove(index);
		try {
			saveConfig();
		}
		catch (RuntimeException e) {
			definitions.put(key, definition);
			customKeys.add(key);
			custom.add(index, definition);
			if (oldSettings != null) {
				settings.put(key, oldSettings);
			}
			throw e;
		}
		log.info("Custom variable '{}' deleted.", key);
	}

	/** Whether the AI may change anything over MCP right now (MCP on and write access not expired). */
	public boolean aiMayWrite() {
		return global().aiMayWriteAt(clock.instant());
	}

	/** End of the write access of the AI, {@code null} if it may only read right now. */
	public Instant aiWriteUntil() {
		GlobalSettings g = global();
		return g.aiMayWriteAt(clock.instant()) ? g.aiWriteUntil() : null;
	}

	/**
	 * Switches on write access of the AI for {@link GlobalSettings#AI_WRITE_DURATION} from now; if
	 * it is already on, the time starts again. Recorded in the event log.
	 *
	 * @param by who switched it on
	 * @return the end of the write access
	 */
	public synchronized Instant grantAiWrite(String by) {
		Instant until = clock.instant().plus(GlobalSettings.AI_WRITE_DURATION);
		updateGlobal(global.withAiWriteUntil(until));
		events.write(Event.of(EventGroup.ADMIN, "ai_write_granted").withBy(by).withNote("until " + until));
		return until;
	}

	/** Switches off write access of the AI at once. Recorded in the event log. */
	public synchronized void revokeAiWrite(String by) {
		updateGlobal(global.withAiWriteUntil(null));
		events.write(Event.of(EventGroup.ADMIN, "ai_write_revoked").withBy(by));
	}

	/** Saves new global settings. */
	public synchronized void updateGlobal(GlobalSettings newGlobal) {
		Objects.requireNonNull(newGlobal, "newGlobal");
		GlobalSettings old = global;
		global = newGlobal;
		try {
			saveConfig();
		}
		catch (RuntimeException e) {
			global = old;
			throw e;
		}
		log.info("Global settings changed: {}", newGlobal);
	}

	/**
	 * Saves the settings of several variables at once. All are checked first; if one is invalid,
	 * nothing is changed.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	public synchronized void updateSettings(Map<String, VariableSettings> changes) {
		Map<String, VariableSettings> checked = new LinkedHashMap<>();
		changes.forEach((key, s) -> {
			VariableDefinition definition = definitions.get(key);
			if (definition == null) {
				throw new IllegalArgumentException("Unknown variable '" + key + "'.");
			}
			checked.put(key, s.validate(definition));
		});
		Map<String, VariableSettings> old = new LinkedHashMap<>(settings);
		settings.putAll(checked);
		try {
			saveConfig();
		}
		catch (RuntimeException e) {
			settings.clear();
			settings.putAll(old);
			throw e;
		}
		log.info("Settings of {} variable(s) saved.", checked.size());
	}

	/**
	 * Sets a value. Checks that the variable exists and is writable; for {@link ChangeSource#AI}
	 * also that the admin allowed it. Setting the same value again changes nothing and is not logged
	 * (except that a simulation that started by itself then belongs to the new source).
	 *
	 * @return the variable after the change
	 * @throws IllegalArgumentException with a message for the caller if the change is not allowed
	 *                                  or the value does not fit
	 */
	public Variable set(String key, String rawValue, ChangeSource source) {
		return set(key, rawValue, source, null);
	}

	/**
	 * Like {@link #set(String, String, ChangeSource)}, with the name of the trigger that caused the
	 * change (for {@link ChangeSource#TRIGGER}), written to the event log.
	 */
	public Variable set(String key, String rawValue, ChangeSource source, String triggerName) {
		return set(key, rawValue, source, triggerName, null);
	}

	/** Like {@link #set(String, String, ChangeSource)}, with the reason of the change for the event log. */
	public Variable setWithNote(String key, String rawValue, ChangeSource source, String note) {
		return set(key, rawValue, source, null, note);
	}

	private synchronized Variable set(String key, String rawValue, ChangeSource source, String triggerName,
			String note) {
		Objects.requireNonNull(source, "source");
		VariableDefinition definition = definitions.get(key);
		if (definition == null) {
			throw new IllegalArgumentException("Unknown variable '" + key + "'.");
		}
		if (!definition.writable()) {
			throw new IllegalArgumentException("Variable '" + key + "' is read-only.");
		}
		if (source == ChangeSource.AI
				&& !(definition.aiMaySetAllowed() && settingsOf(key).aiMaySet())) {
			throw new IllegalArgumentException(
					"The AI is not allowed to set '" + key + "'. The admin can allow it in the admin interface.");
		}
		String newValue = definition.type().normalize(rawValue);
		VariableValue oldValue = valueOf(definition);
		if (newValue.equals(oldValue.value())) {
			if (takesOver(key, oldValue, source)) {
				putValue(key, new VariableValue(newValue, clock.instant(), source));
				log.info("{} takes over '{}' = {}", source, key, newValue);
			}
			return snapshot(definition);
		}
		putValue(key, new VariableValue(newValue, clock.instant(), source));
		if (source == ChangeSource.MEASUREMENT) {
			log.debug("{} set '{}'", source, key);
			Variable result = snapshot(definition);
			notifyListeners(result, source);
			return result;
		}
		boolean secret = definition.visibility() == Visibility.SECRET;
		// Never throws: a failing event log must not keep the change from reaching the listeners (CCU).
		events.write(Event.of(EventGroup.VARIABLE, "changed")
			.withBy(source.id())
			.withTrigger(triggerName)
			.withVariable(key)
			.withValues(secret && oldValue.value() != null ? MASKED : oldValue.value(), secret ? MASKED : newValue)
			.withNote(note));
		log.info("{} set '{}' to {}", triggerName == null ? source : source + " '" + triggerName + "'", key,
				secret ? MASKED : newValue);
		Variable result = snapshot(definition);
		notifyListeners(result, source);
		return result;
	}

	/**
	 * Whether a simulation that started by itself now belongs to somebody else: whoever switches it on
	 * once more wants it to go on, even if somebody comes home.
	 */
	private static boolean takesOver(String key, VariableValue old, ChangeSource source) {
		return key.equals(Variables.PRESENCE_SIMULATION) && "true".equals(old.value())
				&& old.source() == ChangeSource.PRESENCE && source != ChangeSource.PRESENCE
				&& source != ChangeSource.CCU;
	}

	/** Stores a value; if that fails, the old one stays. */
	private void putValue(String key, VariableValue value) {
		VariableValue previous = values.put(key, value);
		try {
			store.saveValues(values);
		}
		catch (RuntimeException e) {
			if (previous == null) {
				values.remove(key);
			}
			else {
				values.put(key, previous);
			}
			throw e;
		}
	}

	/**
	 * Like {@link #set(String, String, ChangeSource)}, but if the value does not change, the listeners
	 * are told anyway (nothing is saved or logged). The CCU sync then writes the value again. Used at
	 * the start to bring back values that may hang in the CCU, e.g. after a crash.
	 */
	public Variable setAndResend(String key, String rawValue, ChangeSource source) {
		return setAndResend(key, rawValue, source, null);
	}

	/**
	 * Like {@link #setAndResend(String, String, ChangeSource)}, with the name of the trigger that
	 * caused the change (for {@link ChangeSource#TRIGGER}), written to the event log. A trigger uses it
	 * at its start, so that the CCU gets the value even if it is already set here.
	 */
	public synchronized Variable setAndResend(String key, String rawValue, ChangeSource source, String triggerName) {
		VariableDefinition definition = definitions.get(key);
		if (definition != null && definition.writable()) {
			String newValue = definition.type().normalize(rawValue);
			if (newValue.equals(valueOf(definition).value())) {
				Variable result = snapshot(definition);
				notifyListeners(result, source);
				return result;
			}
		}
		return set(key, rawValue, source, triggerName);
	}

	/**
	 * Hands the current value of the variable to the refresh listeners again, without changing,
	 * saving or logging anything. The CCU sync then writes it again quietly (keeping a value alive in
	 * the CCU while a trigger runs).
	 *
	 * @return whether the variable exists
	 */
	public synchronized boolean refresh(String key) {
		VariableDefinition definition = definitions.get(key);
		if (definition == null) {
			return false;
		}
		Variable variable = snapshot(definition);
		for (Consumer<Variable> listener : refreshListeners) {
			try {
				listener.accept(variable);
			}
			catch (RuntimeException e) {
				log.warn("Refresh listener failed for '{}': {}", key, e.toString());
			}
		}
		return true;
	}

	/**
	 * Registers a listener for {@link #refresh(String)}. Like a change listener it runs while the
	 * registry is locked and must be quick.
	 */
	public void addRefreshListener(Consumer<Variable> listener) {
		refreshListeners.add(Objects.requireNonNull(listener, "listener"));
	}

	private void notifyListeners(Variable variable, ChangeSource source) {
		for (BiConsumer<Variable, ChangeSource> listener : changeListeners) {
			try {
				listener.accept(variable, source);
			}
			catch (RuntimeException e) {
				log.warn("Change listener failed for '{}': {}", variable.definition().key(), e.toString());
			}
		}
	}

	/**
	 * Registers a listener that is called after every change of a value, with the variable after
	 * the change and who made it. It runs while the registry is locked, so it must be quick and
	 * must not call the registry from another thread and wait for it.
	 */
	public void addChangeListener(BiConsumer<Variable, ChangeSource> listener) {
		changeListeners.add(Objects.requireNonNull(listener, "listener"));
	}

	/** The event log the changes go to. */
	public EventLog events() {
		return events;
	}

	private Variable snapshot(VariableDefinition definition) {
		return new Variable(definition, settingsOf(definition.key()), valueOf(definition));
	}

	private VariableSettings settingsOf(String key) {
		return settings.getOrDefault(key, VariableSettings.DEFAULT);
	}

	private VariableValue valueOf(VariableDefinition definition) {
		VariableValue value = values.get(definition.key());
		return value != null ? value : new VariableValue(definition.defaultValue(), null, null);
	}

	private void saveConfig() {
		store.saveConfig(new ConfigStore.Config(global, settings, custom));
	}

}
