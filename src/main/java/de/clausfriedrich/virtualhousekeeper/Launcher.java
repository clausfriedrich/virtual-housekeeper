package de.clausfriedrich.virtualhousekeeper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

import de.clausfriedrich.virtualhousekeeper.admin.AdminConfig;

/**
 * Entry point of the JAR. Sets time zone and log level before anything starts Logback, then hands
 * over to {@link VirtualHousekeeperServer}.
 * <p>
 * This class must not use SLF4J, neither directly nor through a static field: the first call of
 * {@code LoggerFactory} configures Logback, and the daily log files need the time zone by then.
 */
public final class Launcher {

	static final String ENV_LOG_LEVEL = "LOG_LEVEL";

	/** System property read by {@code logback.xml}. */
	static final String PROPERTY_LOG_LEVEL = "housekeeper.logLevel";

	/** System property read by {@code logback.xml}: level of Jetty's loggers. */
	static final String PROPERTY_JETTY_LOG_LEVEL = "housekeeper.jettyLogLevel";

	static final String DEFAULT_LOG_LEVEL = "INFO";

	private static final Set<String> LOG_LEVELS = Set.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR", "OFF");

	private Launcher() {
	}

	public static void main(String[] args) {
		Map<String, String> env = System.getenv();
		List<String> warnings = new ArrayList<>();

		TimeZoneSetting.Resolved zone = TimeZoneSetting.resolve(dataDir(env), env);
		warnings.addAll(zone.warnings());
		TimeZone.setDefault(TimeZone.getTimeZone(zone.zone()));
		System.setProperty("user.timezone", zone.zone().getId());
		System.setProperty(TimeZoneSetting.PROPERTY, zone.zone().getId());

		String logLevel = logLevel(env.get(ENV_LOG_LEVEL), warnings);
		System.setProperty(PROPERTY_LOG_LEVEL, logLevel);
		System.setProperty(PROPERTY_JETTY_LOG_LEVEL, jettyLogLevel(logLevel));

		VirtualHousekeeperServer.run(zone, warnings);
	}

	/** {@code DATA_DIR} as the admin configuration reads it. */
	static Path dataDir(Map<String, String> env) {
		String value = env.get(AdminConfig.ENV_DATA_DIR);
		return Path.of(value == null || value.isBlank() ? AdminConfig.DEFAULT_DATA_DIR : value.strip());
	}

	/** The log level from {@code LOG_LEVEL}; an unknown value falls back to {@value #DEFAULT_LOG_LEVEL}. */
	static String logLevel(String value, List<String> warnings) {
		if (value == null || value.isBlank()) {
			return DEFAULT_LOG_LEVEL;
		}
		String level = value.strip().toUpperCase(Locale.ROOT);
		if (!LOG_LEVELS.contains(level)) {
			warnings.add("Ignoring " + ENV_LOG_LEVEL + "='" + value + "', expected one of " + LOG_LEVELS
					+ "; using " + DEFAULT_LOG_LEVEL + ".");
			return DEFAULT_LOG_LEVEL;
		}
		return level;
	}

	/**
	 * Jetty's level: at most {@code INFO}. At {@code DEBUG} and {@code TRACE} Jetty writes every
	 * request header and URL to the log, including the MCP token and the camera keys.
	 */
	static String jettyLogLevel(String logLevel) {
		return "TRACE".equals(logLevel) || "DEBUG".equals(logLevel) ? "INFO" : logLevel;
	}

}
