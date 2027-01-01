package de.clausfriedrich.virtualhousekeeper.triggers;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * Persistence of the triggers in {@value #FILE} in the data directory. A missing file means "no
 * triggers yet"; a file that cannot be read stops the start instead of being overwritten.
 */
final class TriggerStore {

	static final String FILE = "triggers.json";

	static final int FORMAT_VERSION = 1;

	private final Path file;

	TriggerStore(Path dataDir) {
		this.file = dataDir.resolve(FILE);
	}

	List<Trigger> load() {
		List<Trigger> triggers = new ArrayList<>();
		Map<String, Object> root = JsonFiles.read(file);
		if (root == null) {
			return triggers;
		}
		Integer version = JsonFiles.integer(root, "formatVersion", file);
		if (version != null && version > FORMAT_VERSION) {
			throw new IllegalStateException(file + " has format version " + version
					+ ", this version of the housekeeper only knows " + FORMAT_VERSION + ".");
		}
		Object list = root.get("triggers");
		if (list == null) {
			return triggers;
		}
		if (!(list instanceof List<?> entries)) {
			throw new IllegalStateException(file + ": 'triggers' must be a JSON array.");
		}
		for (Object entry : entries) {
			if (!(entry instanceof Map<?, ?>)) {
				throw new IllegalStateException(file + ": every trigger must be a JSON object.");
			}
			@SuppressWarnings("unchecked")
			Map<String, Object> t = (Map<String, Object>) entry;
			try {
				triggers.add(trigger(t));
			}
			catch (IllegalArgumentException | NullPointerException | DateTimeParseException e) {
				throw new IllegalStateException(
						file + ": invalid trigger '" + t.get("id") + "': " + e.getMessage(), e);
			}
		}
		return triggers;
	}

	void save(List<Trigger> triggers) {
		List<Map<String, Object>> list = new ArrayList<>();
		for (Trigger t : triggers) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", t.id());
			m.put("name", t.name());
			if (!t.group().isEmpty()) {
				m.put("group", t.group());
			}
			m.put("active", t.active());
			m.put("aiMayEdit", t.aiMayEdit());
			m.put("onlyDuringSimulation", t.onlyDuringSimulation());
			if (t.calendar()) {
				m.put("calendar", true);
			}
			if (t.onOverview()) {
				m.put("onOverview", true);
			}
			if (t.notifyPhone()) {
				m.put("notifyPhone", true);
			}
			if (t.symbol() != null) {
				m.put("symbol", t.symbol().name().toLowerCase(Locale.ROOT));
			}
			m.put("weekdays", EnumSet.copyOf(t.weekdays()).stream().map(d -> d.name().toLowerCase(Locale.ROOT)).toList());
			if (t.variable() != null) {
				m.put("variable", t.variable());
				m.put("value", t.value());
				m.put("endValue", t.endValue());
			}
			if (t.climate() != null) {
				Map<String, Object> c = new LinkedHashMap<>();
				c.put("deviceId", t.climate().deviceId());
				c.put("room", t.climate().room());
				c.put("mode", t.climate().mode());
				if (t.climate().temperature() != null) {
					c.put("temperature", t.climate().temperature().toPlainString());
				}
				if (t.climate().fanLevel() != null) {
					c.put("fanLevel", t.climate().fanLevel());
				}
				c.put("runOnMinutes", t.climate().runOnMinutes());
				m.put("climate", c);
			}
			if (t.radio() != null) {
				Map<String, Object> r = new LinkedHashMap<>();
				r.put("speakers", t.radio().speakers());
				r.put("stations", t.radio().stations());
				r.put("percent", t.radio().percent());
				m.put("radio", r);
			}
			m.put("start", timePoint(t.start()));
			m.put("end", timePoint(t.end()));
			if (t.pauses() != null) {
				Map<String, Object> p = new LinkedHashMap<>();
				p.put("minOnMinutes", t.pauses().minOnMinutes());
				p.put("maxOnMinutes", t.pauses().maxOnMinutes());
				p.put("minPauseMinutes", t.pauses().minPauseMinutes());
				p.put("maxPauseMinutes", t.pauses().maxPauseMinutes());
				m.put("pauses", p);
			}
			if (t.temperatureDuration() != null) {
				Map<String, Object> d = new LinkedHashMap<>();
				d.put("baseC", t.temperatureDuration().baseC().toPlainString());
				d.put("percentPerDegree", t.temperatureDuration().percentPerDegree().toPlainString());
				d.put("minMinutes", t.temperatureDuration().minMinutes());
				d.put("maxMinutes", t.temperatureDuration().maxMinutes());
				m.put("temperatureDuration", d);
			}
			if (!t.conditions().isEmpty()) {
				m.put("conditions", t.conditions().stream().map(Condition::toString).toList());
			}
			list.add(m);
		}
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		root.put("triggers", list);
		JsonFiles.write(file, root);
	}

	private Trigger trigger(Map<String, Object> t) {
		Set<DayOfWeek> weekdays = EnumSet.noneOf(DayOfWeek.class);
		Object days = t.get("weekdays");
		if (!(days instanceof List<?> dayList)) {
			throw new IllegalArgumentException("'weekdays' must be a JSON array.");
		}
		for (Object day : dayList) {
			weekdays.add(DayOfWeek.valueOf(String.valueOf(day).toUpperCase(Locale.ROOT)));
		}
		Map<String, Object> p = JsonFiles.object(t, "pauses", file);
		Pauses pauses = p.isEmpty() ? null
				: new Pauses(required(p, "minOnMinutes"), required(p, "maxOnMinutes"), required(p, "minPauseMinutes"),
						required(p, "maxPauseMinutes"));
		return new Trigger(JsonFiles.string(t, "id", file), JsonFiles.string(t, "name", file),
				JsonFiles.bool(t, "active", true, file), JsonFiles.bool(t, "aiMayEdit", false, file),
				JsonFiles.bool(t, "onlyDuringSimulation", false, file), weekdays, JsonFiles.string(t, "variable", file),
				JsonFiles.string(t, "value", file), JsonFiles.string(t, "endValue", file),
				timePoint(JsonFiles.object(t, "start", file)), timePoint(JsonFiles.object(t, "end", file)), pauses,
				conditions(t.get("conditions")), JsonFiles.bool(t, "calendar", false, file),
				JsonFiles.bool(t, "onOverview", false, file), CalendarSymbol.parse(JsonFiles.string(t, "symbol", file)),
				temperatureDuration(JsonFiles.object(t, "temperatureDuration", file)),
				JsonFiles.bool(t, "notifyPhone", false, file), climate(JsonFiles.object(t, "climate", file)),
				radio(JsonFiles.object(t, "radio", file)), JsonFiles.string(t, "group", file));
	}

	private RadioTarget radio(Map<String, Object> r) {
		if (r.isEmpty()) {
			return null;
		}
		Map<String, Object> volumes = JsonFiles.object(r, "speakers", file);
		Map<String, Integer> speakers = new LinkedHashMap<>();
		volumes.keySet().forEach(id -> speakers.put(id, required(volumes, id)));
		if (!(r.get("stations") instanceof List<?> stations)) {
			throw new IllegalArgumentException("'stations' must be a JSON array.");
		}
		return new RadioTarget(speakers, stations.stream().map(String::valueOf).toList(), required(r, "percent"));
	}

	private ClimateTarget climate(Map<String, Object> c) {
		if (c.isEmpty()) {
			return null;
		}
		String temperature = JsonFiles.string(c, "temperature", file);
		return new ClimateTarget(JsonFiles.string(c, "deviceId", file), JsonFiles.string(c, "room", file),
				JsonFiles.string(c, "mode", file), temperature == null ? null : new BigDecimal(temperature),
				JsonFiles.string(c, "fanLevel", file), required(c, "runOnMinutes"));
	}

	private TemperatureDuration temperatureDuration(Map<String, Object> d) {
		return d.isEmpty() ? null
				: new TemperatureDuration(new BigDecimal(JsonFiles.string(d, "baseC", file)),
						new BigDecimal(JsonFiles.string(d, "percentPerDegree", file)), required(d, "minMinutes"),
						required(d, "maxMinutes"));
	}

	private static List<Condition> conditions(Object value) {
		if (value == null) {
			return List.of();
		}
		if (!(value instanceof List<?> list)) {
			throw new IllegalArgumentException("'conditions' must be a JSON array.");
		}
		return list.stream().map(o -> Condition.parse(String.valueOf(o))).toList();
	}

	private TimePoint timePoint(Map<String, Object> m) {
		TimePoint.Kind kind = TimePoint.Kind.valueOf(JsonFiles.string(m, "kind", file).toUpperCase(Locale.ROOT));
		String time = JsonFiles.string(m, "time", file);
		Integer offset = JsonFiles.integer(m, "offsetMinutes", file);
		Integer random = JsonFiles.integer(m, "randomMinutes", file);
		return new TimePoint(kind, time == null ? null : LocalTime.parse(time), offset == null ? 0 : offset,
				random == null ? 0 : random);
	}

	private static Map<String, Object> timePoint(TimePoint p) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("kind", p.kind().name().toLowerCase(Locale.ROOT));
		if (p.time() != null) {
			m.put("time", p.time().toString());
		}
		m.put("offsetMinutes", p.offsetMinutes());
		m.put("randomMinutes", p.randomMinutes());
		return m;
	}

	private int required(Map<String, Object> m, String name) {
		Integer value = JsonFiles.integer(m, name, file);
		if (value == null) {
			throw new IllegalArgumentException("'" + name + "' is required.");
		}
		return value;
	}

}
