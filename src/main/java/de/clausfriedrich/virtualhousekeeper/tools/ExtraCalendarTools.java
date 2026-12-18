package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarException;
import de.clausfriedrich.virtualhousekeeper.calendar.ExtraCalendars;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tools for the further calendars (see {@link ExtraCalendars}), apart from the tools of the
 * calendar that controls the housekeeper: {@code list_extra_calendar_entries} reads the days asked
 * for; {@code create_extra_calendar_entry} and {@code update_extra_calendar_entry} exist only if a
 * calendar may be written, {@code delete_extra_calendar_entry} only if one may be deleted in. All
 * need MCP access; what each calendar allows comes from the configuration.
 */
public class ExtraCalendarTools {

	public static final String LIST = "list_extra_calendar_entries";

	public static final String CREATE = "create_extra_calendar_entry";

	public static final String UPDATE = "update_extra_calendar_entry";

	public static final String DELETE = "delete_extra_calendar_entry";

	private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	private static final String LIST_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "from": {"type": "string", "description": "First day YYYY-MM-DD (inclusive)"},
			    "to": {"type": "string", "description": "Last day YYYY-MM-DD (inclusive)"},
			    "calendars": {"type": "array", "items": {"type": "string"}, "description": "Names of the calendars to read; all if omitted"}
			  },
			  "required": ["from", "to"],
			  "additionalProperties": false
			}""";

	private static final String CREATE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "calendar": {"type": "string", "description": "Name of a calendar that may be written (see list_extra_calendar_entries)"},
			    "title": {"type": "string", "description": "Title of the entry"},
			    "start": {"type": "string", "description": "Timed entry: start as local time YYYY-MM-DDTHH:MM"},
			    "end": {"type": "string", "description": "Timed entry: end as local time YYYY-MM-DDTHH:MM"},
			    "firstDay": {"type": "string", "description": "All-day entry: first day YYYY-MM-DD"},
			    "lastDay": {"type": "string", "description": "All-day entry: last day YYYY-MM-DD (inclusive)"},
			    "description": {"type": "string", "description": "Optional text for the description"}
			  },
			  "required": ["calendar", "title"],
			  "additionalProperties": false
			}""";

	private static final String UPDATE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "calendar": {"type": "string", "description": "Name of the calendar"},
			    "uid": {"type": "string", "description": "uid from list_extra_calendar_entries"},
			    "title": {"type": "string", "description": "New title"},
			    "description": {"type": "string", "description": "New description (replaces the old one)"},
			    "start": {"type": "string", "description": "Timed entries: new start YYYY-MM-DDTHH:MM (keeps the length if no end is given)"},
			    "end": {"type": "string", "description": "Timed entries: new end YYYY-MM-DDTHH:MM"},
			    "firstDay": {"type": "string", "description": "All-day entries: new first day YYYY-MM-DD"},
			    "lastDay": {"type": "string", "description": "All-day entries: new last day YYYY-MM-DD (inclusive)"}
			  },
			  "required": ["calendar", "uid"],
			  "additionalProperties": false
			}""";

	private static final String DELETE_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "calendar": {"type": "string", "description": "Name of the calendar"},
			    "uid": {"type": "string", "description": "uid from list_extra_calendar_entries"}
			  },
			  "required": ["calendar", "uid"],
			  "additionalProperties": false
			}""";

	private final VariableRegistry registry;

	private final ExtraCalendars calendars;

	private final Clock clock;

	private final McpJsonMapper mapper;

	public ExtraCalendarTools(VariableRegistry registry, ExtraCalendars calendars, Clock clock, McpJsonMapper mapper) {
		this.registry = registry;
		this.calendars = calendars;
		this.clock = clock;
		this.mapper = mapper;
	}

	public List<SyncToolSpecification> specifications() {
		List<SyncToolSpecification> specs = new ArrayList<>();
		specs.add(SyncToolSpecification.builder()
			.tool(ToolSupport.readOnlyTool(LIST, "List entries of the further calendars", """
					The entries of the further calendars (not the calendar that controls the housekeeper) for the \
					days 'from' to 'to', e.g. today and tomorrow for a briefing. Days from %d days ago to %d \
					days ahead can be read. Each calendar says whether its entries may be written or deleted. \
					If a calendar cannot be read (e.g. the login is refused), 'complete' is false and 'warning' \
					names it: its entries are missing, which does not mean it has none. \
					These calendars switch nothing in the housekeeper.""".formatted(ExtraCalendars.DAYS_BACK,
					ExtraCalendars.DAYS_AHEAD), LIST_SCHEMA, mapper))
			.callHandler((exchange, request) -> run(LIST, () -> list(ToolSupport.args(request))))
			.build());
		if (calendars.anyMayWrite()) {
			specs.add(SyncToolSpecification.builder()
				.tool(ToolSupport.writingTool(CREATE, "Create entry in a further calendar", """
						Creates an entry in a further calendar that may be written: timed with start and end, \
						or all-day with firstDay and lastDay. The description notes that the AI created it.""",
						CREATE_SCHEMA, mapper))
				.callHandler((exchange, request) -> write(CREATE, () -> create(ToolSupport.args(request))))
				.build());
			specs.add(SyncToolSpecification.builder()
				.tool(ToolSupport.writingTool(UPDATE, "Change entry in a further calendar", """
						Changes title, description or times of an entry that does not repeat, in a further \
						calendar that may be written. Everything else of the entry (place, alarms, attendees) \
						stays as it is.""", UPDATE_SCHEMA, mapper))
				.callHandler((exchange, request) -> write(UPDATE, () -> update(ToolSupport.args(request))))
				.build());
		}
		if (calendars.anyMayDelete()) {
			specs.add(SyncToolSpecification.builder()
				.tool(ToolSupport.writingTool(DELETE, "Delete entry in a further calendar", """
						Deletes an entry that does not repeat, in a further calendar whose entries may be \
						deleted.""", DELETE_SCHEMA, mapper))
				.callHandler((exchange, request) -> write(DELETE, () -> delete(ToolSupport.args(request))))
				.build());
		}
		return specs;
	}

	/** Like {@link #run}, and only while the AI may write. */
	private CallToolResult write(String name, Supplier<Map<String, Object>> logic) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		return denied != null ? denied : run(name, logic);
	}

	private CallToolResult run(String name, Supplier<Map<String, Object>> logic) {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		return ToolSupport.run(name, () -> {
			try {
				return logic.get();
			}
			catch (CalendarException e) {
				throw new ToolSupport.ToolInputException(e.getMessage());
			}
		});
	}

	Map<String, Object> list(Map<String, Object> args) {
		LocalDate from = date(args, "from");
		LocalDate to = date(args, "to");
		if (from == null || to == null) {
			throw new ToolSupport.ToolInputException("'from' and 'to' are required.");
		}
		ExtraCalendars.Result r = calendars.read(names(args), from, to);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("from", r.from().toString());
		result.put("to", r.to().toString());
		if (r.limited()) {
			result.put("note", "Limited to the readable days " + calendars.firstReadableDay() + " to "
					+ calendars.lastReadableDay() + ".");
		}
		result.put("timeZone", calendars.zone().getId());
		result.put("writeAccessUntil", ToolSupport.writeAccessUntil(registry));
		List<Map<String, Object>> list = new ArrayList<>();
		List<String> unreadable = new ArrayList<>();
		for (ExtraCalendars.Read read : r.calendars()) {
			Map<String, Object> c = new LinkedHashMap<>();
			c.put("calendar", read.calendar());
			c.put("mayWrite", read.access().mayWrite());
			c.put("mayDelete", read.access().mayDelete());
			if (read.error() != null) {
				c.put("readable", false);
				c.put("error", read.error());
				unreadable.add(read.calendar());
			}
			List<Map<String, Object>> entries = new ArrayList<>();
			for (CalendarEntry e : read.entries()) {
				entries.add(entry(e));
			}
			c.put("entries", entries);
			list.add(c);
		}
		result.put("complete", unreadable.isEmpty());
		if (!unreadable.isEmpty()) {
			result.put("warning", "Not readable: " + String.join(", ", unreadable) + ". Their entries are missing "
					+ "here; an empty list for them does not mean there are no appointments. Say so in a summary.");
		}
		result.put("calendars", list);
		return result;
	}

	private Map<String, Object> entry(CalendarEntry e) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("uid", e.uid());
		m.put("title", e.title());
		if (e.allDay()) {
			m.put("allDay", true);
			m.put("firstDay", e.firstDay().toString());
			m.put("lastDay", e.lastDay().toString());
		}
		else {
			m.put("start", LocalDateTime.ofInstant(e.start(), calendars.zone()).toString());
			m.put("end", LocalDateTime.ofInstant(e.end(), calendars.zone()).toString());
		}
		if (!e.description().isEmpty()) {
			m.put("description", e.description());
		}
		if (e.recurring()) {
			m.put("recurring", true);
		}
		return m;
	}

	Map<String, Object> create(Map<String, Object> args) {
		String note = string(args, "description");
		String description = (note == null ? "" : note + "\n\n") + "Created by the AI on "
				+ STAMP.format(LocalDateTime.now(clock.withZone(calendars.zone()))) + ".";
		CalendarEntry saved = calendars.create(string(args, "calendar"), string(args, "title"), dateTime(args, "start"),
				dateTime(args, "end"), date(args, "firstDay"), date(args, "lastDay"), description);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("created", saved.title());
		result.put("calendar", string(args, "calendar"));
		result.put("uid", saved.uid());
		return result;
	}

	Map<String, Object> update(Map<String, Object> args) {
		CalendarEntry saved = calendars.update(string(args, "calendar"), string(args, "uid"), string(args, "title"),
				rawString(args, "description"), dateTime(args, "start"), dateTime(args, "end"), date(args, "firstDay"),
				date(args, "lastDay"));
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("changed", saved.title());
		result.put("calendar", string(args, "calendar"));
		result.putAll(entry(saved));
		return result;
	}

	Map<String, Object> delete(Map<String, Object> args) {
		CalendarEntry old = calendars.delete(string(args, "calendar"), string(args, "uid"));
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("deleted", old.title());
		result.put("calendar", string(args, "calendar"));
		result.put("uid", old.uid());
		return result;
	}

	private static List<String> names(Map<String, Object> args) {
		Object v = args.get("calendars");
		if (v == null) {
			return null;
		}
		if (!(v instanceof List<?> list)) {
			throw new ToolSupport.ToolInputException("'calendars' must be a list of names.");
		}
		List<String> names = new ArrayList<>();
		for (Object o : list) {
			if (!(o instanceof String s) || s.isBlank()) {
				throw new ToolSupport.ToolInputException("'calendars' must be a list of names.");
			}
			names.add(s.strip());
		}
		return names;
	}

	private static String string(Map<String, Object> args, String key) {
		String v = rawString(args, key);
		return v == null || v.isBlank() ? null : v.strip();
	}

	/** A string as given (empty stays empty), {@code null} if missing. */
	private static String rawString(Map<String, Object> args, String key) {
		Object v = args.get(key);
		if (v == null) {
			return null;
		}
		if (!(v instanceof String s)) {
			throw new ToolSupport.ToolInputException("'" + key + "' must be a string.");
		}
		return s;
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
