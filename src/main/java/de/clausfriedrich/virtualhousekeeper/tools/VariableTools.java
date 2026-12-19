package de.clausfriedrich.virtualhousekeeper.tools;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import de.clausfriedrich.virtualhousekeeper.tools.ToolSupport.ToolInputException;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tools on the variable registry: {@code list_variables}, {@code get_variable} and
 * {@code set_variable}. All three answer with an error while the admin has not switched on MCP
 * access in the admin interface (off by default). {@code set_variable} additionally needs the
 * per-variable switch "AI may set"; neither switch can be changed over MCP.
 */
public class VariableTools {

	public static final String LIST = "list_variables";

	public static final String GET = "get_variable";

	public static final String SET = "set_variable";

	static final String DISABLED = "MCP access to the variables is switched off. The admin can switch it on "
			+ "in the admin interface under Settings.";

	private static final String LIST_SCHEMA = """
			{
			  "type": "object",
			  "properties": {},
			  "additionalProperties": false
			}
			""";

	private static final String GET_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "key": { "type": "string", "description": "Key of the variable, as returned by list_variables" }
			  },
			  "required": ["key"],
			  "additionalProperties": false
			}
			""";

	private static final String SET_SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "key": { "type": "string", "description": "Key of the variable, as returned by list_variables" },
			    "value": {
			      "type": ["boolean", "number", "string"],
			      "description": "New value; must fit the type of the variable"
			    }
			  },
			  "required": ["key", "value"],
			  "additionalProperties": false
			}
			""";

	private static final String LIST_DESCRIPTION = """
			Lists all variables of the virtual housekeeper with type, current value, last change and \
			whether you may set them (aiMaySet). Variables kept in step with the CCU carry 'ccu' with \
			state SYNCHRONIZED, NOT_SYNCHRONIZED, ERROR, NOT_CHECKED or OFF. Secret values are masked. Read-only.""";

	private static final String GET_DESCRIPTION = """
			Returns one variable of the virtual housekeeper with type, current value, last change and \
			whether you may set it (aiMaySet), and for variables kept in step with the CCU its state there \
			('ccu'). Secret values are masked. Read-only.""";

	private static final String SET_DESCRIPTION = """
			Sets the value of a variable of the virtual housekeeper. Only allowed for variables with \
			aiMaySet = true; the admin decides that in the admin interface. Every change is recorded in \
			the change log. Returns the variable after the change; 'warnings' lists known problems with \
			the CCU, e.g. that it cannot be reached and the value is written later.""";

	private final VariableRegistry registry;

	private final McpJsonMapper mcpJsonMapper;

	private final CcuStatus ccu;

	public VariableTools(VariableRegistry registry, McpJsonMapper mcpJsonMapper) {
		this(registry, mcpJsonMapper, CcuStatus.DISABLED);
	}

	/** Like {@link #VariableTools(VariableRegistry, McpJsonMapper)}, and reports the state towards the CCU. */
	public VariableTools(VariableRegistry registry, McpJsonMapper mcpJsonMapper, CcuStatus ccu) {
		this.registry = registry;
		this.mcpJsonMapper = mcpJsonMapper;
		this.ccu = ccu;
	}

	public List<SyncToolSpecification> specifications() {
		return List.of(
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(LIST, "List variables", LIST_DESCRIPTION, LIST_SCHEMA,
							mcpJsonMapper))
					.callHandler((exchange, request) -> list(request))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.readOnlyTool(GET, "Get variable", GET_DESCRIPTION, GET_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> get(request))
					.build(),
				SyncToolSpecification.builder()
					.tool(ToolSupport.writingTool(SET, "Set variable", SET_DESCRIPTION, SET_SCHEMA, mcpJsonMapper))
					.callHandler((exchange, request) -> set(request))
					.build());
	}

	CallToolResult list(CallToolRequest request) {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(DISABLED);
		}
		return ToolSupport.run(LIST, () -> {
			List<Map<String, Object>> variables = new ArrayList<>();
			for (Variable v : registry.list()) {
				variables.add(describe(v));
			}
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("writeAccessUntil", ToolSupport.writeAccessUntil(registry));
			response.put("variables", variables);
			return response;
		});
	}

	CallToolResult get(CallToolRequest request) {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(DISABLED);
		}
		return ToolSupport.run(GET, () -> {
			String key = key(request);
			return describe(registry.get(key)
				.orElseThrow(() -> new ToolInputException("Unknown variable '" + key + "'.")));
		});
	}

	CallToolResult set(CallToolRequest request) {
		CallToolResult denied = ToolSupport.checkWrite(registry);
		if (denied != null) {
			return denied;
		}
		return ToolSupport.run(SET, () -> {
			String key = key(request);
			Object value = ToolSupport.args(request).get("value");
			if (value == null) {
				throw new ToolInputException("'value' is required.");
			}
			if (!(value instanceof Boolean || value instanceof Number || value instanceof String)) {
				throw new ToolInputException("'value' must be a boolean, a number or a string.");
			}
			Map<String, Object> result = describe(registry.set(key, value.toString(), ChangeSource.AI));
			List<String> warnings = ccuWarnings(registry.get(key).orElseThrow());
			if (!warnings.isEmpty()) {
				result.put("warnings", warnings);
			}
			return result;
		});
	}

	private static String key(CallToolRequest request) {
		Object key = ToolSupport.args(request).get("key");
		if (!(key instanceof String s) || s.isBlank()) {
			throw new ToolInputException("'key' is required.");
		}
		return s.strip();
	}

	/**
	 * Warnings for the answer of set_variable. The value goes to the CCU in the background, so
	 * this reports what is already known: CCU unreachable or the variable in error.
	 */
	private List<String> ccuWarnings(Variable v) {
		if (!v.settings().sendToCcu()) {
			return List.of();
		}
		if (!ccu.enabled()) {
			return List.of("The variable is marked for the CCU, but the CCU is not configured (CCU_URL).");
		}
		List<String> warnings = new ArrayList<>();
		if (!ccu.reachable()) {
			warnings.add("The CCU cannot be reached at the moment; the value is written when it is back, "
					+ "or dropped after the expiry time.");
		}
		ccu.status(v.definition().key())
			.filter(s -> s.state() == CcuSync.State.ERROR)
			.ifPresent(s -> warnings.add("CCU: " + s.message()));
		return warnings;
	}

	private Map<String, Object> describe(Variable v) {
		VariableDefinition d = v.definition();
		boolean secret = d.visibility() == Visibility.SECRET;
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("key", d.key());
		m.put("group", d.group());
		m.put("description", d.description());
		m.put("type", d.type().name().toLowerCase());
		if (!d.unit().isEmpty()) {
			m.put("unit", d.unit());
		}
		m.put("writable", d.writable());
		m.put("aiMaySet", d.aiMaySetAllowed() && v.settings().aiMaySet());
		m.put("value", secret ? (v.value().value() == null ? null : "***") : d.type().toJson(v.value().value()));
		m.put("changedAt", v.value().changedAt() == null ? null : v.value().changedAt().toString());
		m.put("changedBy", v.value().source() == null ? null : v.value().source().name());
		if (v.settings().sendToCcu()) {
			Map<String, Object> state = new LinkedHashMap<>();
			if (!ccu.enabled()) {
				state.put("state", "OFF");
			}
			else {
				ccu.status(d.key()).ifPresentOrElse(s -> {
					state.put("state", s.state().name());
					if (s.message() != null) {
						state.put("message", s.message());
					}
				}, () -> state.put("state", "NOT_CHECKED"));
			}
			m.put("ccu", state);
		}
		return m;
	}

}
