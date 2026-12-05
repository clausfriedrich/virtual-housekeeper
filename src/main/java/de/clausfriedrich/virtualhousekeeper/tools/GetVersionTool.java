package de.clausfriedrich.virtualhousekeeper.tools;

import java.util.LinkedHashMap;
import java.util.Map;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tool {@code get_version}: name and version of the running server.
 */
public class GetVersionTool {

	public static final String NAME = "get_version";

	private static final String INPUT_SCHEMA = """
			{
			  "type": "object",
			  "properties": {},
			  "additionalProperties": false
			}
			""";

	private static final String DESCRIPTION = """
			Returns the name and version of the virtual-housekeeper server that is running, plus the Java \
			version it runs on. Use it to check which release is deployed. Read-only.""";

	private final String serverName;

	private final String serverVersion;

	private final McpJsonMapper mcpJsonMapper;

	/**
	 * @param serverName    name reported to clients
	 * @param serverVersion version from the JAR manifest, {@code dev} when started from the IDE
	 */
	public GetVersionTool(String serverName, String serverVersion, McpJsonMapper mcpJsonMapper) {
		this.serverName = serverName;
		this.serverVersion = serverVersion;
		this.mcpJsonMapper = mcpJsonMapper;
	}

	public SyncToolSpecification specification() {
		return SyncToolSpecification.builder()
			.tool(ToolSupport.readOnlyTool(NAME, "Get version", DESCRIPTION, INPUT_SCHEMA, mcpJsonMapper))
			.callHandler((exchange, request) -> call(request))
			.build();
	}

	CallToolResult call(CallToolRequest request) {
		return ToolSupport.run(NAME, () -> {
			Map<String, Object> response = new LinkedHashMap<>();
			response.put("name", serverName);
			response.put("version", serverVersion);
			response.put("javaVersion", Runtime.version().toString());
			return response;
		});
	}

}
