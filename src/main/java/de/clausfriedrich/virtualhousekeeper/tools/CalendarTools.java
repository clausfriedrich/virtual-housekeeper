package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarException;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tools for the calendar: {@code list_calendar_entries} reads (MCP access is enough),
 * {@code create_calendar_entry}, {@code update_calendar_entry} and {@code delete_calendar_entry}
 * write and also need the switch "The AI may write to the calendar". The tool writes the title
 * itself, so the AI cannot misspell a trigger, and marks the entry as planned by the AI.
 */
public class CalendarTools {

	public static final String LIST = "list_calendar_entries";

	public static final String CREATE = "create_calendar_entry";

	public static final String UPDATE = "update_calendar_entry";

	public static final String DELETE = "delete_calendar_entry";

	static final String NOT_CONFIGURED = "No calendar is configured (CALENDAR_USER, CALENDAR_PASSWORD, CALENDAR_NAME).";

	static final String WRITE_DISABLED = "Writing to the calendar over MCP is switched off. The admin can switch it "
			+ "on in the admin interface under Settings ('The AI may write to the calendar').";

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private static final String EMPTY_SCHEMA = """
			{"type": "object", "properties": {}, "additionalProperties": false}""";

	private static final String CREATE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "name": {"type": "string", "description": "A calendar trigger (see list_calendar_entries: calendarTriggers), a day status name (dayStatus) or the planned marker (plannedName). The tool writes the title, for a trigger its symbol (or 'TR:') and its name."},
			    "start": {"type": "string", "description": "Trigger entries: start as local time YYYY-MM-DDTHH:MM"},
			    "end": {"type": "string", "description": "Trigger entries: end as local time YYYY-MM-DDTHH:MM"},
			    "firstDay": {"type": "string", "description": "Day status and planned marker: first day YYYY-MM-DD"},
			    "lastDay": {"type": "string", "description": "Day status and planned marker: last day YYYY-MM-DD (inclusive)"},
			    "note": {"type": "string", "description": "Optional text for the description, e.g. why it was planned"}
			  },
			  "required": ["name"],
			  "additionalProperties": false
			}""";

	private static final String UPDATE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "uid": {"type": "string", "description": "uid from list_calendar_entries"},
			    "start": {"type": "string", "description": "Timed entries: new start YYYY-MM-DDTHH:MM"},
			    "end": {"type": "string", "description": "Timed entries: new end YYYY-MM-DDTHH:MM"},
			    "firstDay": {"type": "string", "description": "All-day entries: new first day YYYY-MM-DD"},
			    "lastDay": {"type": "string", "description": "All-day entries: new last day YYYY-MM-DD"}
			  },
			  "required": ["uid"],
			  "additionalProperties": false
			}""";

	private static final String DELETE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {"uid": {"type": "string", "description": "uid from list_calendar_entries"}},
			  "required": ["uid"],
			  "additionalProperties": false
			}""";

	private final VariableRegistry registry;

	private final CalendarService calendar;

	private final TriggerRepository triggers;

	private final Clock clock;

	private final ZoneId zone;

	private final McpJsonMapper mapper;

	public CalendarTools(VariableRegistry registry, CalendarService calendar, TriggerRepository triggers, Clock clock,
			ZoneId zone, McpJsonMapper mapper) {
		this.registry = registry;
		this.calendar = calendar;
		this.triggers = triggers;
		this.clock = clock;
		this.zone = zone;
		this.mapper = mapper;
	}

	public List<SyncToolSpecification> specifications() {
		return List.of(
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(LIST, "List calendar entries", """
							The entries of the housekeeper's calendar from a week ago to four weeks ahead, each \
							with what it means: DAY_STATUS (all-day, sets a variable for its days), TRIGGER \
							(a symbol or 'TR:' and the name of a calendar trigger, plays it at its times), PLANNED (all-day marker: the day is \
							planned, the housekeeper does not plan it at 18:00), INFO or IGNORED (with the problem). \
							A trigger entry's title ends with ✅ if it ran (shortened to its actual end if it stopped early) \
							and with ⏭ if it did not start; the reason is in its description. \
							Also lists the calendar triggers, the day status names and the planned name.""",
							EMPTY_SCHEMA, mapper))
					.callHandler((exchange, request) -> list())
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(CREATE, "Create calendar entry", """
							Creates an entry in the housekeeper's calendar: a trigger entry (name of a calendar \
							trigger, start and end) or an all-day entry (day status name or the planned marker, \
							firstDay and lastDay). The tool writes the title and marks the entry as planned by the \
							AI. To plan a day, create its trigger entries and then the planned marker for that day. \
							Needs the admin switch 'The AI may write to the calendar'.""", CREATE_SCHEMA, mapper))
					.callHandler((exchange, request) -> write(() -> create(ToolSupport.args(request))))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(UPDATE, "Change calendar entry", """
							Changes the times or days of an entry that does not repeat; the title stays. Needs the \
							admin switch 'The AI may write to the calendar'.""", UPDATE_SCHEMA, mapper))
					.callHandler((exchange, request) -> write(() -> update(ToolSupport.args(request))))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(DELETE, "Delete calendar entry", """
							Deletes an entry that does not repeat. Needs the admin switch 'The AI may write to the \
							calendar'.""", DELETE_SCHEMA, mapper))
					.callHandler((exchange, request) -> write(() -> delete(ToolSupport.args(request))))
					.build());
	}

	CallToolResult list() {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		if (!calendar.enabled()) {
			return ToolSupport.error(NOT_CONFIGURED);
		}
		return ToolSupport.run(LIST, () -> {
			Map<String, Object> result = new LinkedHashMap<>();
			CalendarService.Status status = calendar.status();
			result.put("calendar", status.calendarName());
			result.put("readable", status.error() == null);
			if (status.error() != null) {
				result.put("error", status.error());
			}
			result.put("aiMayWrite", calendar.settings().aiMayWrite());
			result.put("writeAccessUntil", ToolSupport.writeAccessUntil(registry));
			result.put("calendarTriggers",
					triggers.list().stream().filter(Trigger::calendar).map(Trigger::name).toList());
			result.put("dayStatus", calendar.settings().dayStatus());
			result.put("plannedName", calendar.settings().plannedName());
			List<Map<String, Object>> entries = new ArrayList<>();
			for (CalendarEntry e : calendar.entries()) {
				CalendarService.Classified c = calendar.classify(e);
				Map<String, Object> m = new LinkedHashMap<>();
				m.put("uid", e.uid());
				m.put("title", e.title());
				m.put("kind", c.kind().name());
				if (c.target() != null) {
					m.put(c.kind() == CalendarService.Kind.TRIGGER ? "trigger" : "variable", c.target());
				}
				if (e.allDay()) {
					m.put("firstDay", e.firstDay().toString());
					m.put("lastDay", e.lastDay().toString());
				}
				else {
					m.put("start", LocalDateTime.ofInstant(e.start(), zone).toString());
					m.put("end", LocalDateTime.ofInstant(e.end(), zone).toString());
				}
				if (!e.description().isEmpty()) {
					m.put("description", e.description());
				}
				if (e.recurring()) {
					m.put("recurring", true);
				}
				if (c.problem() != null) {
					m.put("problem", c.problem());
				}
				entries.add(m);
			}
			result.put("timeZone", zone.getId());
			result.put("entries", entries);
			result.put("warnings", status.warnings());
			return result;
		});
	}

	private CallToolResult write(Supplier<Map<String, Object>> logic) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		if (denied != null) {
			return denied;
		}
		if (!calendar.enabled()) {
			return ToolSupport.error(NOT_CONFIGURED);
		}
		if (!calendar.settings().aiMayWrite()) {
			return ToolSupport.error(WRITE_DISABLED);
		}
		return ToolSupport.run("calendar", () -> {
			try {
				return logic.get();
			}
			catch (CalendarException | IllegalStateException e) {
				throw new ToolSupport.ToolInputException(e.getMessage());
			}
		});
	}

	Map<String, Object> create(Map<String, Object> args) {
		String name = string(args, "name");
		if (name == null) {
			throw new ToolSupport.ToolInputException("'name' is required.");
		}
		String note = string(args, "note");
		String description = "Planned by the AI on " + STAMP.format(LocalDateTime.now(clock.withZone(zone)))
				+ (note == null ? "." : ": " + note);
		CalendarEntry saved = calendar.create(name, dateTime(args, "start"), dateTime(args, "end"), date(args, "firstDay"),
				date(args, "lastDay"), description);
		return Map.of("created", saved.title(), "uid", saved.uid());
	}

	Map<String, Object> update(Map<String, Object> args) {
		String uid = required(args, "uid");
		CalendarEntry saved = calendar.move(uid, dateTime(args, "start"), dateTime(args, "end"), date(args, "firstDay"),
				date(args, "lastDay"), null);
		return Map.of("changed", saved.title(), "uid", saved.uid());
	}

	Map<String, Object> delete(Map<String, Object> args) {
		String uid = required(args, "uid");
		calendar.delete(uid);
		return Map.of("deleted", uid);
	}

	private static String required(Map<String, Object> args, String key) {
		String v = string(args, key);
		if (v == null) {
			throw new ToolSupport.ToolInputException("'" + key + "' is required.");
		}
		return v;
	}

	private static String string(Map<String, Object> args, String key) {
		Object v = args.get(key);
		if (v == null) {
			return null;
		}
		if (!(v instanceof String s)) {
			throw new ToolSupport.ToolInputException("'" + key + "' must be a string.");
		}
		return s.isBlank() ? null : s.strip();
	}

	private static LocalDateTime dateTime(Map<String, Object> args, String key) {
		String v = string(args, key);
		try {
			return v == null ? null : LocalDateTime.parse(v);
		}
		catch (DateTimeParseException e) {
			throw new ToolSupport.ToolInputException("'" + key + "' must look like 2026-12-24T18:30.");
		}
	}

	private static LocalDate date(Map<String, Object> args, String key) {
		String v = string(args, key);
		try {
			return v == null ? null : LocalDate.parse(v);
		}
		catch (DateTimeParseException e) {
			throw new ToolSupport.ToolInputException("'" + key + "' must look like 2026-12-24.");
		}
	}

}
