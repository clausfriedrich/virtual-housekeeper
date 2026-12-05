package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;

class GetVersionToolTest {

	private final GetVersionTool tool = new GetVersionTool("virtual-housekeeper", "1.2.3",
			McpJsonDefaults.getMapper());

	@Test
	void returnsNameAndVersion() {
		CallToolResult result = tool
			.call(CallToolRequest.builder().name(GetVersionTool.NAME).arguments(Map.of()).build());

		assertFalse(Boolean.TRUE.equals(result.isError()));
		String json = ((TextContent) result.content().get(0)).text();
		assertTrue(json.startsWith("{\"name\":\"virtual-housekeeper\",\"version\":\"1.2.3\",\"javaVersion\":\""),
				json);
	}

	@Test
	void worksWithoutArguments() {
		CallToolResult result = tool.call(CallToolRequest.builder().name(GetVersionTool.NAME).build());

		assertFalse(Boolean.TRUE.equals(result.isError()));
	}

	@Test
	void isMarkedReadOnly() {
		Tool definition = tool.specification().tool();

		assertEquals("get_version", definition.name());
		assertTrue(definition.annotations().readOnlyHint());
		assertFalse(definition.annotations().destructiveHint());
	}

}
