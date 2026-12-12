package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TimeZoneSettingTest {

	@TempDir
	Path dataDir;

	@Test
	void adminSettingComesFirst() throws Exception {
		Files.writeString(dataDir.resolve("config.json"), "{\"global\":{\"timeZone\":\"America/New_York\"}}");

		TimeZoneSetting.Resolved resolved = TimeZoneSetting.resolve(dataDir, Map.of("TZ", "Asia/Tokyo"));

		assertEquals(ZoneId.of("America/New_York"), resolved.zone());
		assertEquals("admin", resolved.origin());
		assertEquals(List.of(), resolved.warnings());
	}

	@Test
	void thenTheEnvironmentVariableTz() {
		TimeZoneSetting.Resolved resolved = TimeZoneSetting.resolve(dataDir, Map.of("TZ", ":Asia/Tokyo"));

		assertEquals(ZoneId.of("Asia/Tokyo"), resolved.zone());
		assertEquals("TZ", resolved.origin());
	}

	@Test
	void otherwiseEuropeBerlin() {
		TimeZoneSetting.Resolved resolved = TimeZoneSetting.resolve(dataDir, Map.of());

		assertEquals(ZoneId.of("Europe/Berlin"), resolved.zone());
		assertEquals("default", resolved.origin());
	}

	@Test
	void invalidValuesAreSkippedWithAWarning() throws Exception {
		Files.writeString(dataDir.resolve("config.json"), "{\"global\":{\"timeZone\":\"Mars/Olympus\"}}");

		TimeZoneSetting.Resolved resolved = TimeZoneSetting.resolve(dataDir, Map.of("TZ", "CET-1CEST"));

		assertEquals(ZoneId.of("Europe/Berlin"), resolved.zone());
		assertEquals(2, resolved.warnings().size(), resolved.warnings().toString());
	}

	@Test
	void anUnreadableConfigurationIsOnlyAWarningHere() throws Exception {
		Files.writeString(dataDir.resolve("config.json"), "{ broken");

		TimeZoneSetting.Resolved resolved = TimeZoneSetting.resolve(dataDir, Map.of("TZ", "Asia/Tokyo"));

		assertEquals(ZoneId.of("Asia/Tokyo"), resolved.zone());
		assertTrue(resolved.warnings().getFirst().contains("config.json"), resolved.warnings().toString());
	}

}
