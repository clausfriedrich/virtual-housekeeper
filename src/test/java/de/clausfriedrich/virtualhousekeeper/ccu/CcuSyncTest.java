package de.clausfriedrich.virtualhousekeeper.ccu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class CcuSyncTest {

	private static final String LIGHT = "light.living";
	private static final String LEVEL = "light.level";
	private static final String TEXT = "note.text";

	@TempDir
	Path dataDir;

	private final MutableClock clock = new MutableClock(Instant.parse("2026-12-12T18:00:00Z"));
	private final FakeCcu ccu = new FakeCcu();
	private final Queue<Runnable> tasks = new ArrayDeque<>();
	private VariableRegistry registry;
	private CcuSync sync;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, List.of(
				new VariableDefinition(LIGHT, "Light", VariableType.BOOLEAN, null, true, Visibility.PUBLIC, "false", null),
				new VariableDefinition(LEVEL, "Light", VariableType.NUMBER, null, true, Visibility.PUBLIC, "0", null),
				new VariableDefinition(TEXT, "Misc", VariableType.STRING, null, true, Visibility.PUBLIC, null, null)),
				clock);
		registry.updateSettings(Map.of(
				LIGHT, new VariableSettings(false, true, "EG Wohnen", null, null, null),
				LEVEL, new VariableSettings(false, true, null, null, null, 5)));
		ccu.put("EG Wohnen", "LOGIC", "false");
		ccu.put(LEVEL, "NUMBER", "0.000000");
		sync = new CcuSync(registry, ccu, clock, tasks::add);
	}

	@Test
	void keepsTheSystemVariablesForTheAdmin() {
		ccu.put("alarm", "ALARM", "false");
		sync.poll();
		List<String> names = List.of("alarm", "EG Wohnen", LEVEL);
		assertEquals(names, sync.systemVariables().stream().map(CcuSystemVariable::name).toList());
		ccu.down = true;
		sync.poll();
		assertEquals(names, sync.systemVariables().stream().map(CcuSystemVariable::name).toList());
	}

	private void runTasks() {
		while (!tasks.isEmpty()) {
			tasks.poll().run();
		}
	}

	private String value(String key) {
		return registry.get(key).orElseThrow().value().value();
	}

	private CcuSync.State state(String key) {
		return sync.status(key).map(CcuSync.Status::state).orElse(null);
	}

	@Test
	void writesALocalChangeAndConfirmsIt() {
		registry.set(LIGHT, "true", ChangeSource.ADMIN);
		runTasks();
		assertEquals("true", ccu.values.get("EG Wohnen"));
		assertEquals(List.of("EG Wohnen=true"), ccu.writes);
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LIGHT));

		sync.poll();
		assertEquals("true", value(LIGHT));
		assertEquals(1, ccu.writes.size(), "own write is not written again");
		assertTrue(sync.warnings().isEmpty());
	}

	@Test
	void writesAnUnchangedValueAgainWhenRefreshedOrResent() {
		registry.set(LIGHT, "true", ChangeSource.ADMIN);
		runTasks();
		registry.refresh(LIGHT);
		runTasks();
		registry.setAndResend(LIGHT, "true", ChangeSource.TRIGGER, "Wohnen");
		runTasks();
		assertEquals(List.of("EG Wohnen=true", "EG Wohnen=true", "EG Wohnen=true"), ccu.writes);
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LIGHT));
		assertTrue(sync.warnings().isEmpty());
	}

	@Test
	void doesNotRefreshVariablesNotSentToTheCcu() {
		registry.updateSettings(Map.of(LIGHT, VariableSettings.DEFAULT));
		registry.refresh(LIGHT);
		runTasks();
		assertTrue(ccu.writes.isEmpty());
	}

	@Test
	void writesNumbers() {
		registry.set(LEVEL, "0.5", ChangeSource.ADMIN);
		runTasks();
		assertEquals(List.of("light.level=0.5"), ccu.writes);
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LEVEL));
	}

	@Test
	void writesMeasuredValuesWithoutAWarningPerChange() {
		sync.poll();
		registry.set(LEVEL, "12", ChangeSource.MEASUREMENT);
		runTasks();
		assertEquals(0, new BigDecimal("12").compareTo(new BigDecimal(ccu.read(LEVEL))));
		ccu.down = true;
		for (String v : List.of("13", "14", "15")) {
			registry.set(LEVEL, v, ChangeSource.MEASUREMENT);
			runTasks();
		}
		assertEquals(List.of(), sync.warnings());
		ccu.down = false;
		sync.poll();
		assertEquals(0, new BigDecimal("15").compareTo(new BigDecimal(ccu.read(LEVEL))), "the last one is written late");
		assertEquals("15", value(LEVEL));
	}

	@Test
	void takesOverChangesInTheCcu() {
		ccu.values.put("EG Wohnen", "true");
		ccu.values.put(LEVEL, "16.000000");
		sync.poll();
		assertEquals("true", value(LIGHT));
		assertEquals("16", value(LEVEL));
		assertEquals(ChangeSource.CCU, registry.get(LIGHT).orElseThrow().value().source());
		assertTrue(ccu.writes.isEmpty(), "values from the CCU are not written back");
		runTasks();
		assertTrue(ccu.writes.isEmpty());
	}

	@Test
	void aPollBeforeAQueuedLocalChangeDoesNotOverwriteIt() {
		// 13.12.: the camera switched the light off while a poll still saw "on" in the CCU.
		ccu.values.put("EG Wohnen", "true");
		sync.poll();
		assertEquals("true", value(LIGHT));

		registry.set(LIGHT, "false", ChangeSource.HOUSEKEEPER); // queued, not yet written
		sync.poll();
		assertEquals("false", value(LIGHT), "the queued local change is kept");
		assertEquals(ChangeSource.HOUSEKEEPER, registry.get(LIGHT).orElseThrow().value().source());

		runTasks();
		assertEquals("false", ccu.values.get("EG Wohnen"));
		assertEquals(List.of("EG Wohnen=false"), ccu.writes);
		sync.poll();
		assertEquals("false", value(LIGHT));
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LIGHT));
	}

	@Test
	void aLocalChangeWhileReadingTheCcuIsNotOverwritten() {
		ccu.values.put("EG Wohnen", "true");
		sync.poll();
		ccu.afterReadAll = () -> registry.set(LIGHT, "false", ChangeSource.HOUSEKEEPER);
		sync.poll();
		assertEquals("false", value(LIGHT));
		ccu.afterReadAll = null;

		runTasks();
		assertEquals("false", ccu.values.get("EG Wohnen"));
		sync.poll();
		assertEquals("false", value(LIGHT));
	}

	@Test
	void ccuChangesAreTakenOverAgainOnceTheQueueIsEmpty() {
		registry.set(LIGHT, "true", ChangeSource.ADMIN);
		registry.set(LIGHT, "false", ChangeSource.ADMIN);
		runTasks();
		ccu.values.put("EG Wohnen", "true");
		sync.poll();
		assertEquals("true", value(LIGHT), "nothing queued any more: the CCU leads");
	}

	@Test
	void ignoresVariablesNotSentToTheCcu() {
		registry.updateSettings(Map.of(LIGHT, VariableSettings.DEFAULT));
		ccu.values.put("EG Wohnen", "true");
		registry.set(LIGHT, "false", ChangeSource.ADMIN);
		runTasks();
		sync.poll();
		assertTrue(ccu.writes.isEmpty());
		assertEquals("false", value(LIGHT));
		assertNull(state(LIGHT));
	}

	@Test
	void writesLateAfterAnOutageEvenIfTheCcuChanged() {
		ccu.down = true;
		registry.set(LIGHT, "true", ChangeSource.HOUSEKEEPER);
		runTasks();
		assertEquals(CcuSync.State.NOT_SYNCHRONIZED, state(LIGHT));
		assertEquals(1, sync.warnings().size());

		clock.advance(Duration.ofMinutes(10));
		ccu.down = false;
		ccu.values.put("EG Wohnen", "false");
		sync.poll();
		assertEquals("true", ccu.values.get("EG Wohnen"), "the housekeeper wins after an outage");
		assertEquals("true", value(LIGHT));
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LIGHT));
		assertTrue(sync.warnings().get(0).message().startsWith("Written late"));
	}

	@Test
	void dropsExpiredChanges() {
		ccu.down = true;
		registry.set(LEVEL, "3", ChangeSource.HOUSEKEEPER);
		runTasks();
		clock.advance(Duration.ofMinutes(6)); // expiry of this variable: 5 minutes
		ccu.down = false;
		sync.poll();
		assertTrue(ccu.writes.isEmpty());
		assertEquals("0", value(LEVEL), "the CCU value is taken over");
		assertTrue(sync.warnings().get(0).message().contains("dropped"));
	}

	@Test
	void usesTheDefaultExpiryOf15Minutes() {
		ccu.down = true;
		registry.set(LIGHT, "true", ChangeSource.HOUSEKEEPER);
		runTasks();
		clock.advance(Duration.ofMinutes(16));
		ccu.down = false;
		sync.poll();
		assertTrue(ccu.writes.isEmpty());
		assertEquals("false", value(LIGHT));
	}

	@Test
	void reportsMissingSystemVariablesAndWrongTypes() {
		ccu.values.remove("EG Wohnen");
		ccu.types.put(LEVEL, "LOGIC");
		sync.poll();
		assertEquals(CcuSync.State.ERROR, state(LIGHT));
		assertTrue(sync.status(LIGHT).orElseThrow().message().contains("does not exist"));
		assertEquals(CcuSync.State.ERROR, state(LEVEL));
		assertTrue(sync.status(LEVEL).orElseThrow().message().contains("type LOGIC"));
	}

	@Test
	void reportsAValueTheCcuDidNotTake() {
		ccu.ignoreWrites = true;
		registry.set(LIGHT, "true", ChangeSource.ADMIN);
		runTasks();
		assertEquals(CcuSync.State.ERROR, state(LIGHT));
		sync.poll();
		assertEquals("false", value(LIGHT), "the CCU leads");
	}

	@Test
	void doesNotWriteStrings() {
		assertEquals("Strings cannot be written to the CCU.", CcuSync.typeProblem(VariableType.STRING, "STRING"));
		assertNull(CcuSync.typeProblem(VariableType.BOOLEAN, "LOGIC"));
		assertNull(CcuSync.typeProblem(VariableType.NUMBER, "NUMBER"));
	}

	@Test
	void marksEverythingNotSynchronizedWhileTheCcuIsDown() {
		sync.poll();
		assertEquals(CcuSync.State.SYNCHRONIZED, state(LIGHT));
		ccu.down = true;
		sync.poll();
		assertEquals(CcuSync.State.NOT_SYNCHRONIZED, state(LIGHT));
		assertEquals(CcuSync.State.NOT_SYNCHRONIZED, state(LEVEL));
	}

	/** In-memory CCU. */
	private static final class FakeCcu implements CcuSystemVariables {

		final Map<String, String> values = new LinkedHashMap<>();
		final Map<String, String> types = new LinkedHashMap<>();
		final List<String> writes = new ArrayList<>();
		boolean down;
		boolean ignoreWrites;
		Runnable afterReadAll;

		void put(String name, String type, String value) {
			types.put(name, type);
			values.put(name, value);
		}

		private void check() {
			if (down) {
				throw new CcuException("CCU not reachable");
			}
		}

		@Override
		public Map<String, CcuSystemVariable> readAll() {
			check();
			Map<String, CcuSystemVariable> all = new LinkedHashMap<>();
			values.forEach((name, value) -> all.put(name, new CcuSystemVariable(name, types.get(name), value)));
			if (afterReadAll != null) {
				afterReadAll.run();
			}
			return all;
		}

		@Override
		public String read(String name) {
			check();
			return values.getOrDefault(name, "");
		}

		@Override
		public void writeBoolean(String name, boolean value) {
			write(name, String.valueOf(value));
		}

		@Override
		public void writeNumber(String name, BigDecimal value) {
			write(name, value.toPlainString());
		}

		private void write(String name, String value) {
			check();
			writes.add(name + "=" + value);
			if (!ignoreWrites) {
				values.put(name, value);
			}
		}

		@Override
		public void close() {
		}

	}

	private static final class MutableClock extends Clock {

		private Instant now;

		MutableClock(Instant now) {
			this.now = now;
		}

		void advance(Duration duration) {
			now = now.plus(duration);
		}

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	}

}
