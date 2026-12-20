package de.clausfriedrich.virtualhousekeeper.variables;

import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Persistence in the data directory:
 * <ul>
 * <li>{@value #CONFIG_FILE}: what the admin set (global settings, settings per variable)</li>
 * <li>{@value #VALUES_FILE}: current values with their last change</li>
 * </ul>
 * Missing files mean "nothing set yet". A file that cannot be read stops the start instead of
 * being overwritten, so a typo never silently loses the configuration.
 */
public final class ConfigStore {

	public static final String CONFIG_FILE = "config.json";

	public static final String VALUES_FILE = "values.json";

	static final int FORMAT_VERSION = 1;

	/**
	 * Everything in {@value #CONFIG_FILE}. Settings of variables no longer defined in code are kept.
	 *
	 * @param custom variables the admin created in the admin interface
	 */
	record Config(GlobalSettings global, Map<String, VariableSettings> variables, List<VariableDefinition> custom) {
	}

	private final Path configFile;

	private final Path valuesFile;

	public ConfigStore(Path dataDir) {
		this.configFile = dataDir.resolve(CONFIG_FILE);
		this.valuesFile = dataDir.resolve(VALUES_FILE);
	}

	Config loadConfig() {
		Map<String, Object> root = JsonFiles.read(configFile);
		if (root == null) {
			return new Config(GlobalSettings.DEFAULT, new LinkedHashMap<>(), new ArrayList<>());
		}
		checkVersion(root, configFile);
		Map<String, Object> global = JsonFiles.object(root, "global", configFile);
		GlobalSettings globalSettings = new GlobalSettings(
				JsonFiles.bool(global, "mcpEnabled", GlobalSettings.DEFAULT.mcpEnabled(), configFile),
				JsonFiles.bool(global, "mcpMayChangeConfiguration",
						GlobalSettings.DEFAULT.mcpMayChangeConfiguration(), configFile),
				JsonFiles.string(global, "timeZone", configFile),
				JsonFiles.bool(global, "mcpMayReadLogs", GlobalSettings.DEFAULT.mcpMayReadLogs(), configFile),
				instant(JsonFiles.string(global, "aiWriteUntil", configFile)),
				JsonFiles.bool(global, "overviewTriggerSwitches", GlobalSettings.DEFAULT.overviewTriggerSwitches(),
						configFile));
		Map<String, VariableSettings> variables = new LinkedHashMap<>();
		Map<String, Object> vars = JsonFiles.object(root, "variables", configFile);
		for (String key : vars.keySet()) {
			Map<String, Object> v = JsonFiles.object(vars, key, configFile);
			variables.put(key, new VariableSettings(
					JsonFiles.bool(v, "aiMaySet", false, configFile),
					JsonFiles.bool(v, "sendToCcu", false, configFile),
					JsonFiles.string(v, "ccuName", configFile),
					JsonFiles.integer(v, "fallbackMinutes", configFile),
					JsonFiles.string(v, "fallbackValue", configFile),
					JsonFiles.integer(v, "pendingExpiryMinutes", configFile)));
		}
		List<VariableDefinition> custom = new ArrayList<>();
		Object customList = root.get("customVariables");
		if (customList != null) {
			if (!(customList instanceof List<?> list)) {
				throw new IllegalStateException(configFile + ": 'customVariables' must be a JSON array.");
			}
			for (Object entry : list) {
				if (!(entry instanceof Map<?, ?>)) {
					throw new IllegalStateException(configFile + ": every entry of 'customVariables' must be an object.");
				}
				@SuppressWarnings("unchecked")
				Map<String, Object> v = (Map<String, Object>) entry;
				try {
					custom.add(VariableDefinition.custom(JsonFiles.string(v, "key", configFile),
							JsonFiles.string(v, "group", configFile),
							VariableType.valueOf(upper(JsonFiles.string(v, "type", configFile))),
							Visibility.valueOf(upper(JsonFiles.string(v, "visibility", configFile))),
							JsonFiles.string(v, "description", configFile)));
				}
				catch (IllegalArgumentException | NullPointerException e) {
					throw new IllegalStateException(configFile + ": invalid entry in 'customVariables': " + e.getMessage(), e);
				}
			}
		}
		return new Config(globalSettings, variables, custom);
	}

	private Instant instant(String value) {
		if (value == null) {
			return null;
		}
		try {
			return Instant.parse(value);
		}
		catch (DateTimeParseException e) {
			throw new IllegalStateException(configFile + ": 'aiWriteUntil' must be a time such as 2026-12-24T18:30:00Z.", e);
		}
	}

	private static String upper(String value) {
		return value == null ? null : value.toUpperCase(Locale.ROOT);
	}

	void saveConfig(Config config) {
		Map<String, Object> global = new LinkedHashMap<>();
		global.put("mcpEnabled", config.global().mcpEnabled());
		global.put("mcpMayChangeConfiguration", config.global().mcpMayChangeConfiguration());
		putIfNotNull(global, "timeZone", config.global().timeZone());
		global.put("mcpMayReadLogs", config.global().mcpMayReadLogs());
		global.put("overviewTriggerSwitches", config.global().overviewTriggerSwitches());
		if (config.global().aiWriteUntil() != null) {
			global.put("aiWriteUntil", config.global().aiWriteUntil().toString());
		}
		Map<String, Object> variables = new LinkedHashMap<>();
		config.variables().forEach((key, s) -> {
			Map<String, Object> v = new LinkedHashMap<>();
			v.put("aiMaySet", s.aiMaySet());
			v.put("sendToCcu", s.sendToCcu());
			putIfNotNull(v, "ccuName", s.ccuName());
			putIfNotNull(v, "fallbackMinutes", s.fallbackMinutes());
			putIfNotNull(v, "fallbackValue", s.fallbackValue());
			putIfNotNull(v, "pendingExpiryMinutes", s.pendingExpiryMinutes());
			variables.put(key, v);
		});
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("global", global);
		root.put("variables", variables);
		List<Map<String, Object>> custom = new ArrayList<>();
		for (VariableDefinition d : config.custom()) {
			Map<String, Object> v = new LinkedHashMap<>();
			v.put("key", d.key());
			v.put("group", d.group());
			v.put("type", d.type().name().toLowerCase(Locale.ROOT));
			v.put("visibility", d.visibility().name().toLowerCase(Locale.ROOT));
			v.put("description", d.description());
			custom.add(v);
		}
		root.put("customVariables", custom);
		JsonFiles.write(configFile, root);
	}

	Map<String, VariableValue> loadValues() {
		Map<String, VariableValue> values = new LinkedHashMap<>();
		Map<String, Object> root = JsonFiles.read(valuesFile);
		if (root == null) {
			return values;
		}
		checkVersion(root, valuesFile);
		Map<String, Object> vars = JsonFiles.object(root, "values", valuesFile);
		for (String key : vars.keySet()) {
			Map<String, Object> v = JsonFiles.object(vars, key, valuesFile);
			String changedAt = JsonFiles.string(v, "changedAt", valuesFile);
			String source = JsonFiles.string(v, "source", valuesFile);
			try {
				values.put(key, new VariableValue(JsonFiles.string(v, "value", valuesFile),
						changedAt == null ? null : Instant.parse(changedAt),
						source == null ? null : ChangeSource.valueOf(source)));
			}
			catch (DateTimeParseException | IllegalArgumentException e) {
				throw new IllegalStateException(valuesFile + ": invalid entry for '" + key + "': " + e.getMessage(), e);
			}
		}
		return values;
	}

	void saveValues(Map<String, VariableValue> values) {
		Map<String, Object> vars = new LinkedHashMap<>();
		values.forEach((key, value) -> {
			Map<String, Object> v = new LinkedHashMap<>();
			v.put("value", value.value());
			putIfNotNull(v, "changedAt", value.changedAt() == null ? null : value.changedAt().toString());
			putIfNotNull(v, "source", value.source() == null ? null : value.source().name());
			vars.put(key, v);
		});
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("values", vars);
		JsonFiles.write(valuesFile, root);
	}

	private static void checkVersion(Map<String, Object> root, Path file) {
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
	}

	private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
		if (value != null) {
			map.put(key, value);
		}
	}

}
