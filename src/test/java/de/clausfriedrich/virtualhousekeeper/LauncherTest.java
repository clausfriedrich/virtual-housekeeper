package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class LauncherTest {

	@Test
	void logLevelFromTheEnvironment() {
		List<String> warnings = new ArrayList<>();

		assertEquals("INFO", Launcher.logLevel(null, warnings));
		assertEquals("INFO", Launcher.logLevel(" ", warnings));
		assertEquals("DEBUG", Launcher.logLevel(" debug ", warnings));
		assertEquals("OFF", Launcher.logLevel("OFF", warnings));
		assertEquals(List.of(), warnings);

		assertEquals("INFO", Launcher.logLevel("verbose", warnings));
		assertEquals(1, warnings.size());
	}

	@Test
	void dataDirectoryLikeTheAdminConfiguration() {
		assertEquals(Path.of("data"), Launcher.dataDir(Map.of()));
		assertEquals(Path.of("/data"), Launcher.dataDir(Map.of("DATA_DIR", "/data")));
	}

	@Test
	void jettyLogsAtMostInfo() {
		assertEquals("INFO", Launcher.jettyLogLevel("TRACE"));
		assertEquals("INFO", Launcher.jettyLogLevel("DEBUG"));
		assertEquals("INFO", Launcher.jettyLogLevel("INFO"));
		assertEquals("WARN", Launcher.jettyLogLevel("WARN"));
		assertEquals("ERROR", Launcher.jettyLogLevel("ERROR"));
		assertEquals("OFF", Launcher.jettyLogLevel("OFF"));
	}

}
