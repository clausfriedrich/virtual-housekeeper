package de.clausfriedrich.virtualhousekeeper;

import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.variables.ConfigStore;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * The time zone of the housekeeper: trigger times, pages and log files. In this order:
 * the setting from the admin interface ({@code global.timeZone} in {@value ConfigStore#CONFIG_FILE}),
 * otherwise the environment variable {@code TZ}, otherwise {@value #DEFAULT}.
 * <p>
 * It must be known before Logback starts, because the daily log files change at midnight of this
 * time zone. So this class does not log; it returns its warnings for later.
 */
public final class TimeZoneSetting {

	static final String DEFAULT = "Europe/Berlin";

	public static final String ENV_TZ = "TZ";

	/** System property read by {@code logback.xml}. */
	static final String PROPERTY = "housekeeper.timeZone";

	/**
	 * @param zone     the time zone in effect
	 * @param origin   where it came from: {@code admin}, {@code TZ} or {@code default}
	 * @param warnings problems found on the way, to be logged once logging runs
	 */
	public record Resolved(ZoneId zone, String origin, List<String> warnings) {
	}

	private TimeZoneSetting() {
	}

	/** Reads the admin setting from the data directory and resolves the time zone. */
	static Resolved resolve(Path dataDir, Map<String, String> env) {
		List<String> warnings = new ArrayList<>();
		String admin = null;
		try {
			admin = adminSetting(dataDir);
		}
		catch (RuntimeException e) {
			warnings.add("Cannot read the time zone from the configuration: " + e.getMessage());
		}
		return resolve(admin, env.get(ENV_TZ), warnings);
	}

	/**
	 * Resolves the time zone from the admin setting and {@code TZ}, either may be {@code null}.
	 *
	 * @param warnings earlier warnings, copied into the result
	 */
	public static Resolved resolve(String adminSetting, String tz, List<String> warnings) {
		List<String> all = new ArrayList<>(warnings);
		if (adminSetting != null && !adminSetting.isBlank()) {
			try {
				return new Resolved(ZoneId.of(adminSetting.strip()), "admin", all);
			}
			catch (DateTimeException e) {
				all.add("Ignoring the time zone '" + adminSetting + "' from the admin interface: " + e.getMessage());
			}
		}
		if (tz != null && !tz.isBlank()) {
			// glibc allows a leading colon, e.g. TZ=:Europe/Berlin
			String id = tz.strip().startsWith(":") ? tz.strip().substring(1) : tz.strip();
			try {
				return new Resolved(ZoneId.of(id), ENV_TZ, all);
			}
			catch (DateTimeException e) {
				all.add("Ignoring " + ENV_TZ + "='" + tz + "', it is not a time zone ID such as Europe/Berlin: "
						+ e.getMessage());
			}
		}
		return new Resolved(ZoneId.of(DEFAULT), "default", all);
	}

	/** The time zone set in the admin interface, or {@code null} if none is set. */
	static String adminSetting(Path dataDir) {
		Path file = dataDir.resolve(ConfigStore.CONFIG_FILE);
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return null;
		}
		return JsonFiles.string(JsonFiles.object(root, "global", file), "timeZone", file);
	}

}
