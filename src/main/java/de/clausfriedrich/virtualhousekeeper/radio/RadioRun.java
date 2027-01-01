package de.clausfriedrich.virtualhousekeeper.radio;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Device;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Playback;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioSwitch;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

/**
 * Something the housekeeper plays, with everything needed to stop it and to put the speaker back as it
 * was. Kept in {@value #FILE}, so that this works after a restart as well.
 *
 * @param room        room it was started for
 * @param coordinator device that plays, for the whole group
 * @param station     name of the station
 * @param by          who started it, as in the event log
 * @param uri         source as the device names it once the station is chosen
 * @param before      what was chosen before
 * @param volumes     volumes of all rooms of the group
 * @param trigger     the window of a trigger it was started for, {@code null} if the admin or the AI did;
 *                    after a restart without its target
 */
record RadioRun(String room, Device coordinator, String station, String by, String uri, Playback before,
		List<Volume> volumes, Instant startedAt, Instant endsAt, RadioSwitch.Run trigger) {

	static final String FILE = "radio-runs.json";

	/** The volume of a device before, and the one it got. */
	record Volume(Device device, int before, int set) {
	}

	RadioRun withUri(String value) {
		return new RadioRun(room, coordinator, station, by, value, before, volumes, startedAt, endsAt, trigger);
	}

	RadioRun withEnd(Instant value, RadioSwitch.Run window) {
		return new RadioRun(room, coordinator, station, by, uri, before, volumes, startedAt, value, window);
	}

	/** Once the variable has its end value, a later success of stopping must not set it again. */
	RadioRun withoutVariable() {
		return trigger == null ? this
				: new RadioRun(room, coordinator, station, by, uri, before, volumes, startedAt, endsAt,
						new RadioSwitch.Run(trigger.holder(), trigger.triggerId(), trigger.triggerName(),
								trigger.notifyPhone(), trigger.target(), null, null, null, trigger.until()));
	}

	/** The window it was started for, {@code null} without trigger. */
	String holder() {
		return trigger == null ? null : trigger.holder();
	}

	/** @throws IllegalStateException if the file cannot be read */
	static List<RadioRun> load(Path dataDir) {
		Path file = dataDir.resolve(FILE);
		Map<String, Object> root = JsonFiles.read(file);
		List<RadioRun> runs = new ArrayList<>();
		if (root == null) {
			return runs;
		}
		for (Map<String, Object> m : RadioConfig.objects(root, "runs", file)) {
			Map<String, Object> b = JsonFiles.object(m, "before", file);
			List<Volume> volumes = new ArrayList<>();
			for (Map<String, Object> v : RadioConfig.objects(m, "volumes", file)) {
				volumes.add(new Volume(device(JsonFiles.object(v, "device", file), file),
						JsonFiles.integer(v, "before", file), JsonFiles.integer(v, "set", file)));
			}
			runs.add(new RadioRun(JsonFiles.string(m, "room", file),
					device(JsonFiles.object(m, "coordinator", file), file), JsonFiles.string(m, "station", file),
					JsonFiles.string(m, "by", file), JsonFiles.string(m, "uri", file),
					new Playback(false, JsonFiles.string(b, "uri", file), JsonFiles.string(b, "metadata", file), null,
							JsonFiles.integer(b, "track", file)),
					List.copyOf(volumes), Instant.parse(JsonFiles.string(m, "startedAt", file)),
					Instant.parse(JsonFiles.string(m, "endsAt", file)),
					trigger(JsonFiles.object(m, "trigger", file), file)));
		}
		return runs;
	}

	static void save(Path dataDir, Iterable<RadioRun> runs) {
		List<Map<String, Object>> list = new ArrayList<>();
		for (RadioRun r : runs) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("room", r.room());
			m.put("coordinator", map(r.coordinator()));
			m.put("station", r.station());
			m.put("by", r.by());
			m.put("uri", r.uri());
			m.put("before", Map.of("uri", r.before().uri(), "metadata", r.before().metadata(), "track", r.before().track()));
			m.put("volumes", r.volumes()
				.stream()
				.map(v -> Map.of("device", map(v.device()), "before", v.before(), "set", v.set()))
				.toList());
			m.put("startedAt", r.startedAt().toString());
			m.put("endsAt", r.endsAt().toString());
			if (r.trigger() != null) {
				Map<String, Object> t = new LinkedHashMap<>();
				t.put("holder", r.trigger().holder());
				t.put("id", r.trigger().triggerId());
				t.put("name", r.trigger().triggerName());
				t.put("notifyPhone", r.trigger().notifyPhone());
				if (r.trigger().variable() != null) {
					t.put("variable", r.trigger().variable());
					t.put("value", r.trigger().value());
					t.put("endValue", r.trigger().endValue());
				}
				t.put("until", r.trigger().until().toString());
				m.put("trigger", t);
			}
			list.add(m);
		}
		JsonFiles.write(dataDir.resolve(FILE), Map.of("runs", list));
	}

	private static RadioSwitch.Run trigger(Map<String, Object> t, Path file) {
		return t.isEmpty() ? null
				: new RadioSwitch.Run(JsonFiles.string(t, "holder", file), JsonFiles.string(t, "id", file),
						JsonFiles.string(t, "name", file), JsonFiles.bool(t, "notifyPhone", false, file), null,
						JsonFiles.string(t, "variable", file), JsonFiles.string(t, "value", file),
						JsonFiles.string(t, "endValue", file), Instant.parse(JsonFiles.string(t, "until", file)));
	}

	private static Map<String, Object> map(Device d) {
		return Map.of("id", d.id(), "room", d.room(), "host", d.host(), "port", d.port());
	}

	private static Device device(Map<String, Object> m, Path file) {
		return new Device(JsonFiles.string(m, "id", file), JsonFiles.string(m, "room", file),
				JsonFiles.string(m, "host", file), JsonFiles.integer(m, "port", file));
	}

}
