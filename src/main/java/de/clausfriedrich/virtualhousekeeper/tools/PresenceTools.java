package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.radio.RadioService;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler.Status;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tools of the presence simulation: {@code start_presence_simulation},
 * {@code stop_presence_simulation}, {@code get_presence_simulation_status} and {@code list_triggers}.
 * Like the variable tools they answer with an error while MCP access is switched off. Starting and
 * stopping sets the variable {@value Variables#PRESENCE_SIMULATION} as the AI, so it additionally
 * needs "AI may set" on that variable.
 */
public class PresenceTools {

	public static final String START = "start_presence_simulation";

	public static final String STOP = "stop_presence_simulation";

	public static final String STATUS = "get_presence_simulation_status";

	public static final String LIST_TRIGGERS = "list_triggers";

	private static final String EMPTY_SCHEMA = """
			{
			  "type": "object",
			  "properties": {},
			  "additionalProperties": false
			}
			""";

	private static final String START_DESCRIPTION = """
			Starts the presence simulation of the virtual housekeeper: sets presence.simulation to true, so \
			triggers marked onlyDuringSimulation switch their variables. Windows that are already running are \
			switched to their current state at once. Needs aiMaySet on presence.simulation. Returns the status.""";

	private static final String STOP_DESCRIPTION = """
			Stops the presence simulation of the virtual housekeeper: sets presence.simulation to false and sets \
			the variables of running simulation windows to their end value at once; radio of these windows and radio started by the AI stops. If the \
			simulation started by itself because nobody is at home, it stays off until somebody has been back. \
			Needs aiMaySet on presence.simulation. Returns the status.""";

	private static final String STATUS_DESCRIPTION = """
			Returns whether the presence simulation is running, today's planned switching times of all triggers \
			(with the random scatter already drawn, times in the server's time zone), the last executed actions, \
			triggers that could not be planned, and the radio: what the housekeeper plays right now and what is \
			planned next today. Read-only.""";

	private static final String LIST_TRIGGERS_DESCRIPTION = """
			Lists all triggers of the virtual housekeeper: time windows in which a variable gets a value, an air conditioner runs or radio plays, with \
			weekdays, start and end (clock time, sunrise or sunset, offset and random scatter in minutes), \
			optional random pauses, and whether they switch only during the presence simulation. Triggers are \
			edited by the admin in the admin interface. Read-only.""";

	private final VariableRegistry registry;

	private final TriggerRepository triggers;

	private final TriggerScheduler scheduler;

	private final ZoneId zone;

	private final RadioService radio;

	private final McpJsonMapper mcpJsonMapper;

	/** @param radio {@code null} if it is not available */
	public PresenceTools(VariableRegistry registry, TriggerRepository triggers, TriggerScheduler scheduler,
			ZoneId zone, RadioService radio, McpJsonMapper mcpJsonMapper) {
		this.registry = registry;
		this.triggers = triggers;
		this.scheduler = scheduler;
		this.zone = zone;
		this.radio = radio;
		this.mcpJsonMapper = mcpJsonMapper;
	}

	public List<SyncToolSpecification> specifications() {
		return List.of(
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(START, "Start presence simulation", START_DESCRIPTION, EMPTY_SCHEMA,
							mcpJsonMapper))
					.callHandler((exchange, request) -> setSimulation(START, true))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(STOP, "Stop presence simulation", STOP_DESCRIPTION, EMPTY_SCHEMA,
							mcpJsonMapper))
					.callHandler((exchange, request) -> setSimulation(STOP, false))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(STATUS, "Get presence simulation status", STATUS_DESCRIPTION,
							EMPTY_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> status())
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(LIST_TRIGGERS, "List triggers", LIST_TRIGGERS_DESCRIPTION,
							EMPTY_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> listTriggers())
					.build());
	}

	CallToolResult setSimulation(String tool, boolean running) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		if (denied != null) {
			return denied;
		}
		return ToolSupport.run(tool, () -> {
			scheduler.setSimulation(running, ChangeSource.AI);
			return describe(scheduler.status());
		});
	}

	CallToolResult status() {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		return ToolSupport.run(STATUS, () -> describe(scheduler.status()));
	}

	CallToolResult listTriggers() {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		return ToolSupport.run(LIST_TRIGGERS, () -> {
			List<Map<String, Object>> list = new ArrayList<>();
			for (Trigger t : triggers.list()) {
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("id", t.id());
				m.put("name", t.name());
				m.put("active", t.active());
				m.put("onlyDuringSimulation", t.onlyDuringSimulation());
				m.put("conditions", t.conditions().stream().map(Object::toString).toList());
				m.put("calendar", t.calendar());
				m.put("aiMayEdit", t.aiMayEdit());
				m.put("weekdays", t.describeWeekdays());
				m.put("variable", t.variable());
				m.put("value", t.value());
				m.put("endValue", t.endValue());
				m.put("airConditioner", t.climate() == null ? null
						: t.climate().room() + ": " + t.climate().describeSettings() + "; at the end "
								+ t.climate().describeEnd());
				m.put("radio", t.radio() == null ? null
						: radio == null ? "not available" : radio.describe(t.radio(), t.calendar()));
				m.put("start", t.start().describe());
				m.put("end", t.end().describe());
				m.put("pauses", t.pauses() == null ? null : t.pauses().describe());
				m.put("temperatureDuration",
						t.temperatureDuration() == null ? null : t.temperatureDuration().describe());
				m.put("notifyPhone", t.notifyPhone());
				list.add(m);
			}
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("triggers", list);
			return response;
		});
	}

	private Map<String, Object> describe(Status status) {
		List<Map<String, Object>> plan = new ArrayList<>();
		for (TriggerScheduler.PlannedAction a : status.plan()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("time", a.time().atZone(zone).toOffsetDateTime().toString());
			m.put("trigger", a.triggerName());
			m.put("variable", a.variable());
			m.put("value", a.value());
			m.put("airConditioner", a.radio() ? null : a.device());
			m.put("radio", a.radio() ? a.device() : null);
			m.put("action", a.kind());
			m.put("done", a.done());
			plan.add(m);
		}
		List<Map<String, Object>> history = new ArrayList<>();
		for (TriggerScheduler.ExecutedAction a : status.history()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("time", a.time().atZone(zone).toOffsetDateTime().toString());
			m.put("trigger", a.triggerName());
			m.put("variable", a.variable());
			m.put("value", a.value());
			m.put("airConditioner", a.radio() ? null : a.device());
			m.put("radio", a.radio() ? a.device() : null);
			m.put("action", a.kind());
			m.put("result", a.result());
			history.add(m);
		}
		List<Map<String, Object>> problems = new ArrayList<>();
		for (TriggerScheduler.Problem p : status.problems()) {
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("trigger", p.triggerName());
			m.put("date", p.date().toString());
			m.put("problem", p.message());
			problems.add(m);
		}
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("simulationRunning", status.simulationRunning());
		response.put("timeZone", zone.getId());
		if (radio != null) {
			response.put("radio", radio(status));
		}
		response.put("plan", plan);
		response.put("lastActions", history);
		response.put("problems", problems);
		return response;
	}

	private Map<String, Object> radio(Status status) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("playing", radio.playing().stream().map(p -> RadioTools.playing(p, zone)).toList());
		m.put("next", status.plan()
			.stream()
			.filter(a -> a.radio() && !a.done() && a.kind().equals("start"))
			.findFirst()
			.map(a -> Map.of("time", a.time().atZone(zone).toOffsetDateTime().toString(), "trigger", a.triggerName(),
					"radio", a.device()))
			.orElse(null));
		m.put("notTodayByProbability", status.resting());
		return m;
	}

}
