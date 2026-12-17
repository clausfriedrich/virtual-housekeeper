package de.clausfriedrich.virtualhousekeeper.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.contacts.CardDavClient;
import de.clausfriedrich.virtualhousekeeper.contacts.ContactDates;
import de.clausfriedrich.virtualhousekeeper.contacts.ContactsException;
import de.clausfriedrich.virtualhousekeeper.variables.GlobalSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.Variables;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;

class ContactDateToolsTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T07:00:00Z"), ZoneOffset.UTC);

	private static final String CARDS = """
			BEGIN:VCARD
			FN:Erika Muster
			TEL:+49 170 1234567
			EMAIL:erika@example.org
			ADR:;;Weg 1;Ort;;12345;DE
			NOTE:geheim
			BDAY:1976-12-20
			item1.X-ABDATE:2001-12-24
			item1.X-ABLabel:_$!<Anniversary>!$_
			END:VCARD
			BEGIN:VCARD
			FN:Max
			BDAY;X-APPLE-OMIT-YEAR=1604:1604-12-19
			END:VCARD
			""";

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private CardDavClient client = () -> List.of(CARDS);

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, Variables.builtIn(), CLOCK);
		registry.updateGlobal(new GlobalSettings(true, false, null));
	}

	private CallToolResult call(Map<String, Object> args) {
		SyncToolSpecification spec = new ContactDateTools(registry,
				new ContactDates(() -> client.vCards(), CLOCK, ZoneId.of("Europe/Berlin")), McpJsonDefaults.getMapper())
			.specification();
		assertEquals(ContactDateTools.LIST, spec.tool().name());
		assertTrue(spec.tool().annotations().readOnlyHint());
		return spec.callHandler()
			.apply(null, CallToolRequest.builder().name(ContactDateTools.LIST).arguments(args).build());
	}

	private static String text(CallToolResult r) {
		return ((TextContent) r.content().getFirst()).text();
	}

	@Test
	void namesAndDatesOnly() {
		CallToolResult r = call(Map.of("from", "2026-12-17", "to", "2026-12-31"));
		assertFalse(Boolean.TRUE.equals(r.isError()), text(r));
		String t = text(r);
		assertEquals("{\"from\":\"2026-12-17\",\"to\":\"2026-12-31\",\"today\":\"2026-12-17\",\"entries\":["
				+ "{\"date\":\"2026-12-19\",\"name\":\"Max\",\"type\":\"birthday\"},"
				+ "{\"date\":\"2026-12-20\",\"name\":\"Erika Muster\",\"type\":\"birthday\",\"year\":1976,\"age\":50},"
				+ "{\"date\":\"2026-12-24\",\"name\":\"Erika Muster\",\"type\":\"anniversary\",\"label\":\"Anniversary\","
				+ "\"year\":2001,\"years\":25}]}", t);
		for (String hidden : List.of("170", "example.org", "Weg", "geheim")) {
			assertFalse(t.contains(hidden), hidden);
		}
	}

	@Test
	void needsMcpAccess() {
		registry.updateGlobal(new GlobalSettings(false, false, null));
		assertTrue(call(Map.of("from", "2026-12-17", "to", "2026-12-31")).isError());
	}

	@Test
	void inputErrorsAndUnreadableContactsBecomeToolErrors() {
		assertTrue(call(Map.of("from", "2026-12-17")).isError());
		assertTrue(call(Map.of("from", "17.12.2026", "to", "2026-12-31")).isError());
		CallToolResult tooLong = call(Map.of("from", "2026-12-17", "to", "2027-12-17"));
		assertTrue(tooLong.isError());
		assertTrue(text(tooLong).contains("12 months"));
		client = () -> {
			throw new ContactsException("The contacts server refuses the login (HTTP 401).");
		};
		CallToolResult r = call(Map.of("from", "2026-12-17", "to", "2026-12-31"));
		assertTrue(r.isError());
		assertTrue(text(r).contains("HTTP 401"));
	}

}
