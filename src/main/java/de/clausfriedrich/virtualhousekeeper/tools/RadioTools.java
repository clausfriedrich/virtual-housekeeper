package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import de.clausfriedrich.virtualhousekeeper.radio.RadioConfig;
import de.clausfriedrich.virtualhousekeeper.radio.RadioService;
import de.clausfriedrich.virtualhousekeeper.radio.Speaker;
import de.clausfriedrich.virtualhousekeeper.radio.Station;
import de.clausfriedrich.virtualhousekeeper.tools.ToolSupport.ToolInputException;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tools of the radio: {@code list_speakers}, {@code list_radio_stations}, {@code start_radio} and
 * {@code stop_radio}. Starting and stopping needs the write access for the AI and "the AI may control"
 * on the speaker; the limits of the radio apply. Speakers, stations and triggers cannot be changed.
 */
public class RadioTools {

	public static final String LIST_SPEAKERS = "list_speakers";

	public static final String LIST_STATIONS = "list_radio_stations";

	public static final String START = "start_radio";

	public static final String STOP = "stop_radio";

	private static final String EMPTY_SCHEMA = """
			{
			  "type": "object",
			  "properties": {},
			  "additionalProperties": false
			}
			""";

	private static final String START_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "speaker": {"type": "string", "description": "Room of the speaker, as in list_speakers."},
			    "station": {"type": "string", "description": "Name of the station, as in list_radio_stations."},
			    "minutes": {"type": "integer", "minimum": 1, "description": "How long it plays; longer than the limit is cut."},
			    "volume": {"type": "integer", "minimum": 1, "maximum": 100, "description": "Volume; default is the one the \
			admin set for the speaker. Louder than the limit is cut."}
			  },
			  "required": ["speaker", "station", "minutes"],
			  "additionalProperties": false
			}
			""";

	private static final String STOP_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "speaker": {"type": "string", "description": "Room of the speaker, as in list_speakers."}
			  },
			  "required": ["speaker"],
			  "additionalProperties": false
			}
			""";

	private static final String LIST_SPEAKERS_DESCRIPTION = """
			Lists the speakers in the house with their state right now: playing or not, what is playing, volume, \
			group, whether the AI may control them, and what the housekeeper itself plays. Read-only.""";

	private static final String LIST_STATIONS_DESCRIPTION = """
			Lists the radio stations the admin entered, and the limits: quiet hours, highest volume and longest \
			time. Read-only.""";

	private static final String START_DESCRIPTION = """
			Plays a radio station on a speaker for some minutes; afterwards the volume is as before. Only on \
			speakers with aiMayControl, outside the quiet hours and while nothing else plays there. In a group it \
			plays in all rooms. Returns what plays, with the volume and the end after the limits.""";

	private static final String STOP_DESCRIPTION = """
			Stops the radio on a speaker, but only what the housekeeper itself has started (a trigger, the AI or the \
			admin). Only on speakers with aiMayControl.""";

	private final VariableRegistry registry;

	private final RadioService radio;

	private final ZoneId zone;

	private final McpJsonMapper mcpJsonMapper;

	public RadioTools(VariableRegistry registry, RadioService radio, ZoneId zone, McpJsonMapper mcpJsonMapper) {
		this.registry = registry;
		this.radio = radio;
		this.zone = zone;
		this.mcpJsonMapper = mcpJsonMapper;
	}

	public List<SyncToolSpecification> specifications() {
		return List.of(
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(LIST_SPEAKERS, "List speakers", LIST_SPEAKERS_DESCRIPTION, EMPTY_SCHEMA,
							mcpJsonMapper))
					.callHandler((exchange, request) -> listSpeakers())
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(LIST_STATIONS, "List radio stations", LIST_STATIONS_DESCRIPTION,
							EMPTY_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> listStations())
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(START, "Start radio", START_DESCRIPTION, START_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> start(request))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(STOP, "Stop radio", STOP_DESCRIPTION, STOP_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> stop(request))
					.build());
	}

	CallToolResult listSpeakers() {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		return ToolSupport.run(LIST_SPEAKERS, () -> {
			List<Map<String, Object>> list = new ArrayList<>();
			for (RadioService.SpeakerStatus s : radio.speakers()) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("speaker", s.speaker().room());
				m.put("aiMayControl", s.speaker().aiMayControl());
				m.put("state", s.error() != null ? "not reachable" : s.playback().playing() ? "playing" : "stopped");
				if (s.error() == null) {
					m.put("source", s.playback().playing() ? s.playback().title() : null);
					m.put("volume", s.volume());
					m.put("model", s.description().model());
					m.put("rooms", s.group().members().stream().map(d -> d.room()).toList());
					m.put("stereoPair", s.group().stereoPair());
				}
				list.add(m);
			}
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("speakers", list);
			response.put("playedByHousekeeper", radio.playing().stream().map(p -> playing(p, zone)).toList());
			return response;
		});
	}

	CallToolResult listStations() {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		return ToolSupport.run(LIST_STATIONS, () -> {
			RadioConfig c = radio.config();
			List<Map<String, Object>> list = new ArrayList<>();
			for (Station s : c.stations()) {
				list.add(Map.of("station", s.name(), "active", s.active()));
			}
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("stations", list);
			response.put("quietHours", c.quietFrom() == null ? null : c.quietFrom() + " to " + c.quietTo());
			response.put("maxVolume", c.maxVolume());
			response.put("maxMinutes", c.maxMinutes());
			return response;
		});
	}

	CallToolResult start(CallToolRequest request) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		if (denied != null) {
			return denied;
		}
		return ToolSupport.run(START, () -> {
			Map<String, Object> args = ToolSupport.args(request);
			Speaker speaker = speaker(args);
			Station station = find("station", args.get("station"), radio.config().stations(), Station::name);
			Integer minutes = number(args, "minutes", RadioConfig.MAX_MINUTES);
			if (minutes == null) {
				throw new ToolInputException("'minutes' is required.");
			}
			return Map.of("playing", playing(radio.playForAi(speaker.id(), station.id(), Duration.ofMinutes(minutes),
					number(args, "volume", 100)), zone));
		});
	}

	CallToolResult stop(CallToolRequest request) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		if (denied != null) {
			return denied;
		}
		return ToolSupport.run(STOP, () -> {
			Speaker speaker = speaker(ToolSupport.args(request));
			radio.stopForAi(speaker.id());
			return Map.of("stopped", speaker.room());
		});
	}

	private Speaker speaker(Map<String, Object> args) {
		return find("speaker", args.get("speaker"), radio.config().speakers(), Speaker::room);
	}

	private static <T> T find(String what, Object wanted, List<T> list, Function<T, String> name) {
		String text = wanted == null ? "" : wanted.toString().strip();
		return list.stream()
			.filter(e -> name.apply(e).equalsIgnoreCase(text))
			.findFirst()
			.orElseThrow(() -> new ToolInputException("Unknown " + what + " '" + text + "'. Known: "
					+ String.join(", ", list.stream().map(name).toList()) + "."));
	}

	/** A whole number from 1, cut at the largest; {@code null} if it is missing. */
	private static Integer number(Map<String, Object> args, String name, int largest) {
		Object value = args.get(name);
		if (value == null) {
			return null;
		}
		if (!(value instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue()) || n.doubleValue() < 1) {
			throw new ToolInputException("'" + name + "' must be a whole number of at least 1.");
		}
		return (int) Math.min(n.doubleValue(), largest);
	}

	static Map<String, Object> playing(RadioService.Playing p, ZoneId zone) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("speaker", p.room());
		m.put("station", p.station());
		m.put("until", p.endsAt().atZone(zone).toOffsetDateTime().toString());
		m.put("volume", p.volume());
		m.put("startedBy", p.by());
		return m;
	}

}
