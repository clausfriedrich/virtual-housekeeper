package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.Clock;
import java.time.ZoneId;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/** Calls the calendar tools through their specifications, for tests in other packages. */
public final class CalendarToolsAccess {

	private final Map<String, SyncToolSpecification> specs = new java.util.HashMap<>();

	public CalendarToolsAccess(VariableRegistry registry, CalendarService calendar, TriggerRepository triggers,
			Clock clock, ZoneId zone) {
		for (SyncToolSpecification s : new CalendarTools(registry, calendar, triggers, clock, zone,
				McpJsonDefaults.getMapper()).specifications()) {
			specs.put(s.tool().name(), s);
		}
	}

	private CallToolResult call(String name, Map<String, Object> args) {
		return specs.get(name).callHandler().apply(null, CallToolRequest.builder().name(name).arguments(args).build());
	}

	public CallToolResult list() {
		return call(CalendarTools.LIST, Map.of());
	}

	public CallToolResult create(Map<String, Object> args) {
		return call(CalendarTools.CREATE, args);
	}

}
