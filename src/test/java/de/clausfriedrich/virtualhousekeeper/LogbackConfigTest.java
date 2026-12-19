package de.clausfriedrich.virtualhousekeeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.util.LogbackMDCAdapter;

/** The production configuration logback.xml, in its own context with a temporary data directory. */
class LogbackConfigTest {

	@TempDir
	Path dataDir;

	private LoggerContext configure(String zone, String level) throws Exception {
		LoggerContext context = new LoggerContext();
		context.setMDCAdapter(new LogbackMDCAdapter());
		context.putProperty("DATA_DIR", dataDir.toString());
		context.putProperty(TimeZoneSetting.PROPERTY, zone);
		context.putProperty(Launcher.PROPERTY_LOG_LEVEL, level);
		context.putProperty(Launcher.PROPERTY_JETTY_LOG_LEVEL, Launcher.jettyLogLevel(level));
		JoranConfigurator configurator = new JoranConfigurator();
		configurator.setContext(context);
		URL config = getClass().getClassLoader().getResource("logback.xml");
		configurator.doConfigure(config);
		return context;
	}

	@Test
	void eventsGoToTheirOwnDailyFileAndOperationsToAnother() throws Exception {
		String zone = "Pacific/Kiritimati"; // UTC+14: the date differs from UTC most of the day
		LoggerContext context = configure(zone, "INFO");
		context.getLogger("events").info("{\"v\":1}");
		Logger operations = context.getLogger("de.clausfriedrich.virtualhousekeeper.Something");
		operations.info("started");
		operations.debug("not at INFO");
		context.stop();

		LocalDate today = LocalDate.now(ZoneId.of(zone));
		Path logs = dataDir.resolve("logs");
		assertEquals(List.of("{\"v\":1}"), Files.readAllLines(logs.resolve("events-" + today + ".jsonl")));
		String operationsLog = Files.readString(logs.resolve("housekeeper-" + today + ".log"), StandardCharsets.UTF_8);
		assertTrue(operationsLog.contains("INFO  Something - started"), operationsLog);
		assertTrue(operationsLog.contains("+14:00"), "time stamp with offset: " + operationsLog);
		assertFalse(operationsLog.contains("{\"v\":1}"), "events are not passed on to the operations log");
		assertFalse(operationsLog.contains("not at INFO"));
	}

	@Test
	void theLevelComesFromTheLauncherAndDoesNotAffectEvents() throws Exception {
		LoggerContext context = configure("Europe/Berlin", "ERROR");
		context.getLogger("events").info("event");
		context.getLogger("x").warn("warning");
		context.stop();

		LocalDate today = LocalDate.now(ZoneId.of("Europe/Berlin"));
		Path logs = dataDir.resolve("logs");
		assertEquals(List.of("event"), Files.readAllLines(logs.resolve("events-" + today + ".jsonl")));
		assertFalse(Files.readString(logs.resolve("housekeeper-" + today + ".log")).contains("warning"));
	}

	@Test
	void jettyLogsAtMostInfoEvenAtDebug() throws Exception {
		LoggerContext context = configure("Europe/Berlin", "DEBUG");
		context.getLogger("org.eclipse.jetty.http.HttpParser").debug("Authorization: Bearer secret");
		context.getLogger("org.eclipse.jetty.server.Server").info("jetty started");
		context.getLogger("de.clausfriedrich.virtualhousekeeper.Something").debug("own debug");
		context.stop();

		LocalDate today = LocalDate.now(ZoneId.of("Europe/Berlin"));
		String log = Files.readString(dataDir.resolve("logs").resolve("housekeeper-" + today + ".log"));
		assertFalse(log.contains("Bearer secret"), log);
		assertTrue(log.contains("jetty started"), log);
		assertTrue(log.contains("own debug"), log);
	}

	@Test
	void jettyFollowsLevelsAboveInfo() throws Exception {
		LoggerContext context = configure("Europe/Berlin", "WARN");
		context.getLogger("org.eclipse.jetty.server.Server").info("jetty started");
		context.getLogger("org.eclipse.jetty.server.Server").warn("jetty warning");
		context.stop();

		LocalDate today = LocalDate.now(ZoneId.of("Europe/Berlin"));
		String log = Files.readString(dataDir.resolve("logs").resolve("housekeeper-" + today + ".log"));
		assertFalse(log.contains("jetty started"), log);
		assertTrue(log.contains("jetty warning"), log);
	}

}
