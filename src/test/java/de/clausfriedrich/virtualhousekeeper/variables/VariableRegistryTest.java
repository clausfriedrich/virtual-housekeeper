package de.clausfriedrich.virtualhousekeeper.variables;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader;

class VariableRegistryTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC);

	private static final VariableDefinition AWAY = new VariableDefinition("presence.away", "Presence",
			VariableType.BOOLEAN, null, true, Visibility.PUBLIC, "false", "Nobody is at home");

	private static final VariableDefinition BRIGHTNESS = new VariableDefinition("light.level", "Light",
			VariableType.NUMBER, "%", true, Visibility.ADMIN, null, null);

	private static final VariableDefinition SECRET = new VariableDefinition("secret.token", "Secrets",
			VariableType.STRING, null, true, Visibility.SECRET, null, null);

	private static final VariableDefinition READ_ONLY = new VariableDefinition("astro.sunset", "Astro",
			VariableType.STRING, null, false, Visibility.PUBLIC, null, null);

	private static final List<VariableDefinition> DEFINITIONS = List.of(AWAY, BRIGHTNESS, SECRET, READ_ONLY);

	@TempDir
	Path dataDir;

	private VariableRegistry open() {
		return VariableRegistry.open(dataDir, DEFINITIONS, CLOCK);
	}

	@Test
	void startsWithDefaultsWhenNothingIsStored() {
		VariableRegistry registry = open();

		assertEquals(GlobalSettings.DEFAULT, registry.global());
		assertFalse(registry.global().mcpEnabled(), "MCP is off by default");
		Variable away = registry.get("presence.away").orElseThrow();
		assertEquals("false", away.value().value());
		assertNull(away.value().changedAt());
		assertEquals(VariableSettings.DEFAULT, away.settings());
		assertFalse(Files.exists(dataDir.resolve(ConfigStore.CONFIG_FILE)), "nothing written yet");
	}

	@Test
	void valuesAndSettingsSurviveARestart() {
		VariableRegistry registry = open();
		registry.set("light.level", "42.50", ChangeSource.ADMIN);
		registry.updateSettings(Map.of("presence.away",
				new VariableSettings(true, true, " Abwesend ", 30, "False", 15)));
		registry.updateGlobal(new GlobalSettings(true, false, null));

		VariableRegistry reopened = open();

		Variable level = reopened.get("light.level").orElseThrow();
		assertEquals("42.5", level.value().value());
		assertEquals(CLOCK.instant(), level.value().changedAt());
		assertEquals(ChangeSource.ADMIN, level.value().source());
		assertEquals(new VariableSettings(true, true, "Abwesend", 30, "false", 15),
				reopened.get("presence.away").orElseThrow().settings());
		assertEquals(new GlobalSettings(true, false, null), reopened.global());
	}

	@Test
	void aiMaySetOnlyWhenAllowed() {
		VariableRegistry registry = open();

		IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
				() -> registry.set("presence.away", "true", ChangeSource.AI));
		assertTrue(e.getMessage().contains("not allowed"), e.getMessage());

		registry.updateSettings(Map.of("presence.away", new VariableSettings(true, false, null, null, null, null)));
		assertEquals("true", registry.set("presence.away", "TRUE", ChangeSource.AI).value().value());
	}

	@Test
	void secretAndReadOnlyVariablesCannotBeReleasedToTheAi() {
		VariableRegistry registry = open();
		VariableSettings ai = new VariableSettings(true, false, null, null, null, null);

		assertThrows(IllegalArgumentException.class, () -> registry.updateSettings(Map.of("secret.token", ai)));
		assertThrows(IllegalArgumentException.class, () -> registry.updateSettings(Map.of("astro.sunset", ai)));
		assertThrows(IllegalArgumentException.class, () -> registry.set("astro.sunset", "x", ChangeSource.ADMIN));
	}

	@Test
	void invalidSettingsChangeNothing() {
		VariableRegistry registry = open();

		assertThrows(IllegalArgumentException.class, () -> registry.updateSettings(Map.of(
				"presence.away", new VariableSettings(true, false, null, null, null, null),
				"light.level", new VariableSettings(false, false, null, 0, null, null))));

		assertFalse(registry.get("presence.away").orElseThrow().settings().aiMaySet());
	}

	@Test
	void valuesMustFitTheType() {
		VariableRegistry registry = open();

		assertThrows(IllegalArgumentException.class, () -> registry.set("presence.away", "yes", ChangeSource.ADMIN));
		assertThrows(IllegalArgumentException.class, () -> registry.set("light.level", "a lot", ChangeSource.ADMIN));
		assertThrows(IllegalArgumentException.class, () -> registry.set("unknown", "1", ChangeSource.ADMIN));
	}

	@Test
	void changesAreLoggedAndSecretsMasked() {
		List<String> lines = new ArrayList<>();
		VariableRegistry registry = VariableRegistry.open(dataDir, DEFINITIONS, CLOCK,
				new EventLog(CLOCK, ZoneId.of("Europe/Berlin"), lines::add));
		registry.set("presence.away", "true", ChangeSource.ADMIN);
		registry.set("presence.away", "true", ChangeSource.ADMIN);
		registry.set("secret.token", "s3cr3t", ChangeSource.ADMIN);

		assertEquals(2, lines.size(), "setting the same value again is not logged");
		EventLogReader.Entry first = EventLogReader.parse(lines.get(0));
		assertEquals(new EventLogReader.Entry("2026-12-10T13:00:00.000+01:00", first.operationId(), "variable", "changed",
				"admin", null, "presence.away", "false", "true", null, null, null), first);
		EventLogReader.Entry secret = EventLogReader.parse(lines.get(1));
		assertNull(secret.oldValue());
		assertEquals("***", secret.newValue());
		assertFalse(lines.get(1).contains("s3cr3t"));
	}

	@Test
	void aFailingEventLogNeitherBlocksTheChangeNorTheListeners() {
		VariableRegistry registry = VariableRegistry.open(dataDir, DEFINITIONS, CLOCK,
				new EventLog(CLOCK, ZoneOffset.UTC, line -> {
					throw new IllegalStateException("disk full");
				}));
		List<String> notified = new ArrayList<>();
		registry.addChangeListener((variable, source) -> notified.add(variable.definition().key()));

		registry.set("presence.away", "true", ChangeSource.ADMIN);

		assertEquals("true", registry.get("presence.away").orElseThrow().value().value());
		assertEquals(List.of("presence.away"), notified);
	}

	@Test
	void theTriggerNameGoesToTheEventLog() {
		List<String> lines = new ArrayList<>();
		VariableRegistry registry = VariableRegistry.open(dataDir, DEFINITIONS, CLOCK,
				new EventLog(CLOCK, ZoneOffset.UTC, lines::add));

		registry.set("presence.away", "true", ChangeSource.TRIGGER, "Evening");

		EventLogReader.Entry entry = EventLogReader.parse(lines.getFirst());
		assertEquals("trigger", entry.by());
		assertEquals("Evening", entry.trigger());
	}

	@Test
	void settingsOfVariablesNoLongerInCodeAreKept() throws Exception {
		VariableRegistry registry = open();
		registry.updateSettings(Map.of("light.level", new VariableSettings(true, false, null, null, null, null)));

		VariableRegistry without = VariableRegistry.open(dataDir, List.of(AWAY), CLOCK);
		without.updateGlobal(new GlobalSettings(true, true, null));

		assertTrue(open().get("light.level").orElseThrow().settings().aiMaySet());
	}

	@Test
	void unreadableConfigurationStopsTheStartAndIsNotOverwritten() throws Exception {
		Path config = dataDir.resolve(ConfigStore.CONFIG_FILE);
		Files.writeString(config, "{ not json", StandardCharsets.UTF_8);

		IllegalStateException e = assertThrows(IllegalStateException.class, this::open);

		assertTrue(e.getMessage().contains("not valid JSON"), e.getMessage());
		assertEquals("{ not json", Files.readString(config, StandardCharsets.UTF_8));
	}

	@Test
	void newerFormatVersionIsRejected() throws Exception {
		Files.writeString(dataDir.resolve(ConfigStore.CONFIG_FILE), "{\"formatVersion\": 99}");

		assertThrows(IllegalStateException.class, this::open);
	}

	@Test
	void storedValueThatNoLongerFitsTheTypeIsIgnored() throws Exception {
		Files.writeString(dataDir.resolve(ConfigStore.VALUES_FILE),
				"{\"formatVersion\":1,\"values\":{\"light.level\":{\"value\":\"bright\"}}}");

		assertNull(open().get("light.level").orElseThrow().value().value());
	}

	@Test
	void duplicateKeysAreRejected() {
		assertThrows(IllegalArgumentException.class,
				() -> VariableRegistry.open(dataDir, List.of(AWAY, AWAY), CLOCK));
	}

	@Test
	void customVariablesSurviveARestartAndCanBeDeleted() {
		VariableRegistry registry = open();
		registry.addCustom(VariableDefinition.custom(" light.terrace ", "", VariableType.BOOLEAN, Visibility.PUBLIC,
				"Terrace light"));
		registry.set("light.terrace", "true", ChangeSource.ADMIN);

		VariableRegistry reopened = open();
		Variable terrace = reopened.get("light.terrace").orElseThrow();
		assertTrue(reopened.isCustom("light.terrace"));
		assertFalse(reopened.isCustom("presence.away"));
		assertEquals("Custom", terrace.definition().group());
		assertEquals("true", terrace.value().value());
		assertEquals("light.terrace", reopened.list().getLast().definition().key(), "after the built-in ones");

		reopened.removeCustom("light.terrace");
		assertTrue(open().get("light.terrace").isEmpty());
		assertThrows(IllegalArgumentException.class, () -> reopened.removeCustom("presence.away"));
	}

	@Test
	void customVariablesCannotTakeAnExistingKey() {
		VariableRegistry registry = open();
		assertThrows(IllegalArgumentException.class, () -> registry
			.addCustom(VariableDefinition.custom("presence.away", null, VariableType.BOOLEAN, Visibility.PUBLIC, null)));
		assertThrows(IllegalArgumentException.class, () -> VariableDefinition.custom("Bad Key", null,
				VariableType.BOOLEAN, Visibility.PUBLIC, null));
	}

	@Test
	void notifiesListenersOfChangesOnly() {
		VariableRegistry registry = open();
		List<String> seen = new ArrayList<>();
		registry.addChangeListener((variable, source) -> seen.add(variable.definition().key() + "="
				+ variable.value().value() + " by " + source));
		registry.addChangeListener((variable, source) -> {
			throw new IllegalStateException("a failing listener does not stop the change");
		});
		registry.set("presence.away", "true", ChangeSource.ADMIN);
		registry.set("presence.away", "true", ChangeSource.CCU);
		registry.set("presence.away", "false", ChangeSource.CCU);
		assertEquals(List.of("presence.away=true by ADMIN", "presence.away=false by CCU"), seen);
	}

}
