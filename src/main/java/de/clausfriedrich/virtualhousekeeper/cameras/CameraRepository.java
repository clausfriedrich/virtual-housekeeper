package de.clausfriedrich.virtualhousekeeper.cameras;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;

/**
 * The camera settings, stored in {@value CameraStore#FILE}. Checks every assignment against its
 * variable before saving and tells listeners (the pipeline) about every change. Thread-safe.
 * <p>
 * The housekeeper creates no variables and no CCU system variables: the admin creates them and only
 * chooses them here.
 */
public final class CameraRepository {

	private static final Logger log = LoggerFactory.getLogger(CameraRepository.class);

	private final CameraStore store;

	private final VariableRegistry registry;

	private volatile CameraSettings settings;

	private final List<Consumer<CameraSettings>> listeners = new CopyOnWriteArrayList<>();

	private CameraRepository(CameraStore store, VariableRegistry registry) {
		this.store = store;
		this.registry = registry;
		CameraSettings loaded = store.load();
		CameraSettings withKeys = loaded.withMissingKeys();
		if (withKeys != loaded) {
			store.save(withKeys);
			log.info("Webhook keys created for cameras without one; enter them in the cameras (see /cameras).");
		}
		this.settings = withKeys;
	}

	/**
	 * Loads the settings from the data directory.
	 *
	 * @throws IllegalStateException if the file exists but cannot be read
	 */
	public static CameraRepository open(Path dataDir, VariableRegistry registry) {
		return new CameraRepository(new CameraStore(dataDir), registry);
	}

	public CameraSettings settings() {
		return settings;
	}

	/** Called with the new settings after every save. */
	public void addListener(Consumer<CameraSettings> listener) {
		listeners.add(listener);
	}

	/**
	 * Checks and saves new settings.
	 *
	 * @throws IllegalArgumentException with a message for the admin if something does not fit
	 */
	public CameraSettings save(CameraSettings newSettings) {
		CameraSettings checked = newSettings.withMissingKeys().validate();
		for (CameraSettings.Assignment a : checked.assignments()) {
			String blocked = Variables.blockedTarget(a.variable());
			if (blocked != null) {
				throw new IllegalArgumentException(blocked);
			}
			checkVariable(a.variable(), VariableType.BOOLEAN);
			if (a.counterVariable() != null) {
				checkVariable(a.counterVariable(), VariableType.NUMBER);
			}
		}
		synchronized (this) {
			store.save(checked);
			settings = checked;
		}
		log.info("Camera settings saved: {} camera(s), {} assignment(s).", checked.cameras().size(),
				checked.assignments().size());
		for (Consumer<CameraSettings> listener : listeners) {
			try {
				listener.accept(checked);
			}
			catch (RuntimeException e) {
				log.error("Error while applying the camera settings", e);
			}
		}
		return checked;
	}

	/**
	 * Checks a variable that shows the state of a camera (gone, covered) instead of a detection.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	void checkStateVariable(String key) {
		String blocked = Variables.blockedTarget(key);
		if (blocked != null) {
			throw new IllegalArgumentException(blocked);
		}
		checkVariable(key, VariableType.BOOLEAN);
		if (settings().assignments().stream().anyMatch(a -> a.variable().equals(key))) {
			throw new IllegalArgumentException("Variable '" + key + "' is already set by detections of a camera.");
		}
	}

	/**
	 * Checks a variable that takes a value measured in the pictures of a camera.
	 *
	 * @throws IllegalArgumentException with a message for the admin
	 */
	void checkValueVariable(String key) {
		String blocked = Variables.blockedTarget(key);
		if (blocked != null) {
			throw new IllegalArgumentException(blocked);
		}
		checkVariable(key, VariableType.NUMBER);
		if (settings().assignments().stream().anyMatch(a -> key.equals(a.counterVariable()))) {
			throw new IllegalArgumentException("Variable '" + key + "' already counts the detections of a camera.");
		}
	}

	/** The variable must exist, be writable and of the given type. */
	private void checkVariable(String key, VariableType type) {
		Variable variable = registry.get(key)
			.orElseThrow(() -> new IllegalArgumentException("Unknown variable '" + key + "'."));
		VariableDefinition d = variable.definition();
		if (!d.writable()) {
			throw new IllegalArgumentException("Variable '" + key + "' is read-only.");
		}
		if (d.type() != type) {
			throw new IllegalArgumentException("Variable '" + key + "' must be of type "
					+ type.name().toLowerCase(java.util.Locale.ROOT) + ".");
		}
	}

}
