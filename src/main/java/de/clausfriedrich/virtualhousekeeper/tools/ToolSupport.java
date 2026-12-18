package de.clausfriedrich.virtualhousekeeper.tools;

import java.time.Instant;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared helpers of the tools: tool definition, execution with error results and arguments.
 */
final class ToolSupport {

	private static final Logger log = LoggerFactory.getLogger(ToolSupport.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** Invalid input of the caller; the message is passed on to Claude as is. */
	static final class ToolInputException extends RuntimeException {

		private static final long serialVersionUID = 1L;

		ToolInputException(String message) {
			super(message);
		}

	}

	private ToolSupport() {
	}

	/** Definition of a read-only tool that changes nothing and gives the same answer when repeated. */
	static Tool readOnlyTool(String name, String title, String description, String inputSchema,
			McpJsonMapper mapper) {
		return Tool.builder(name, mapper, inputSchema)
			.title(title)
			.description(description)
			.annotations(ToolAnnotations.builder()
				.readOnlyHint(true)
				.destructiveHint(false)
				.idempotentHint(true)
				.openWorldHint(false)
				.build())
			.build();
	}

	/** Definition of a tool that changes state; repeating it with the same input gives the same state. */
	static Tool writingTool(String name, String title, String description, String inputSchema,
			McpJsonMapper mapper) {
		return Tool.builder(name, mapper, inputSchema)
			.title(title)
			.description(description)
			.annotations(ToolAnnotations.builder()
				.readOnlyHint(false)
				.destructiveHint(false)
				.idempotentHint(true)
				.openWorldHint(false)
				.build())
			.build();
	}

	/**
	 * Runs the tool logic and turns the response into JSON text. Input errors become a tool
	 * result with {@code isError} (not a protocol error), so that Claude sees the message.
	 */
	static CallToolResult run(String toolName, Supplier<Map<String, Object>> logic) {
		try {
			return CallToolResult.builder().addTextContent(JSON.writeValueAsString(logic.get())).build();
		}
		catch (ToolInputException | IllegalArgumentException e) {
			log.info("{}: {}", toolName, e.getMessage());
			return error(e.getMessage());
		}
	}

	/** Answer of a writing tool while the AI may only read. */
	static final String WRITE_LOCKED = "Write access for the AI is switched off or has expired, so the tools may "
			+ "only read right now. The admin can switch it on for 24 hours in the admin interface under Settings "
			+ "('Write access for the AI').";

	/**
	 * Checks before a writing tool runs: MCP access on and write access not expired.
	 *
	 * @return the error result, {@code null} if the tool may write
	 */
	static CallToolResult checkWrite(VariableRegistry registry) {
		if (!registry.global().mcpEnabled()) {
			return error(VariableTools.DISABLED);
		}
		if (!registry.aiMayWrite()) {
			return error(WRITE_LOCKED);
		}
		return null;
	}

	/** End of the write access as text for the answers, {@code null} while the AI may only read. */
	static String writeAccessUntil(VariableRegistry registry) {
		Instant until = registry.aiWriteUntil();
		return until == null ? null : until.toString();
	}

	static CallToolResult error(String message) {
		return CallToolResult.builder().isError(true).addTextContent(message).build();
	}

	static Map<String, Object> args(CallToolRequest request) {
		return request.arguments() == null ? Map.of() : request.arguments();
	}

}
