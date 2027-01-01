package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;

class TriggerRepositoryTest {

	@TempDir
	Path dataDir;

	private VariableRegistry registry;

	private TriggerRepository triggers;

	@BeforeEach
	void setUp() {
		registry = VariableRegistry.open(dataDir, List.of(
				new VariableDefinition("light.living", "Light", VariableType.BOOLEAN, null, true, Visibility.PUBLIC,
						"false", null),
				new VariableDefinition("dimmer", "Light", VariableType.NUMBER, null, true, Visibility.PUBLIC, null,
						null),
				new VariableDefinition("astro.sunset", "Astro", VariableType.STRING, null, false, Visibility.PUBLIC,
						null, null)),
				Clock.systemUTC());
		triggers = TriggerRepository.open(dataDir, registry);
	}

	private static Trigger trigger(String id, String variable, String value, String endValue, Pauses pauses) {
		return new Trigger(id, "Light living room", true, true, true, EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.SUNDAY),
				variable, value, endValue, new TimePoint(TimePoint.Kind.SUNSET, null, -30, 15),
				new TimePoint(TimePoint.Kind.TIME, LocalTime.of(22, 30), 0, 10), pauses);
	}

	@Test
	void booleanEndValueDefaultsToTheOpposite() {
		Trigger saved = triggers.save(trigger("light", "light.living", "TRUE", "", null));

		assertEquals("true", saved.value());
		assertEquals("false", saved.endValue());
	}

	@Test
	void theGroupIsKept() {
		Trigger t = trigger("light", "light.living", "true", "", null);
		assertEquals("", triggers.save(t).group());
		assertEquals("", TriggerRepository.open(dataDir, registry).list().getFirst().group());

		Trigger saved = triggers.save(withGroup(t, " Licht "));
		assertEquals("Licht", saved.group());
		assertEquals("Licht", saved.withActive(false).group());
		assertEquals("Licht", saved.withTimes(t.start(), t.end(), t.weekdays()).group());
		assertEquals(List.of(saved), TriggerRepository.open(dataDir, registry).list());

		assertThrows(IllegalArgumentException.class, () -> withGroup(t, "x".repeat(41)));
	}

	private static Trigger withGroup(Trigger t, String group) {
		return new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(), t.conditions(), false, false, null,
				null, false, null, null, group);
	}

	@Test
	void numberNeedsAnEndValue() {
		assertThrows(IllegalArgumentException.class, () -> triggers.save(trigger("dim", "dimmer", "0.5", "", null)));
		assertEquals("0", triggers.save(trigger("dim", "dimmer", "0.50", "0.0", null)).endValue());
	}

	@Test
	void rejectsUnknownOrReadOnlyVariablesAndWrongValues() {
		assertThrows(IllegalArgumentException.class, () -> triggers.save(trigger("a", "nope", "true", "", null)));
		assertThrows(IllegalArgumentException.class,
				() -> triggers.save(trigger("a", "astro.sunset", "x", "y", null)));
		assertThrows(IllegalArgumentException.class,
				() -> triggers.save(trigger("a", "light.living", "on", "", null)));
		assertTrue(triggers.list().isEmpty());
	}

	@Test
	void savesAndLoadsAllFields() {
		Trigger saved = triggers.save(trigger("light", "light.living", "true", "", new Pauses(20, 60, 5, 15)));
		assertTrue(Files.exists(dataDir.resolve(TriggerStore.FILE)));

		List<Trigger> loaded = TriggerRepository.open(dataDir, registry).list();

		assertEquals(List.of(saved), loaded);
	}

	@Test
	void savesAndLoadsADuration() {
		Trigger t = trigger("zone", "light.living", "true", "", null);
		Trigger saved = triggers.save(t.withTimes(t.start(), new TimePoint(TimePoint.Kind.DURATION, null, 30, 2),
				t.weekdays()));

		List<Trigger> loaded = TriggerRepository.open(dataDir, registry).list();

		assertEquals(List.of(saved), loaded);
		assertEquals(30, loaded.getFirst().end().offsetMinutes());
	}

	@Test
	void savesAndLoadsTheDurationByTemperature() {
		Trigger t = trigger("zone", "light.living", "true", "", null);
		TemperatureDuration byTemperature = new TemperatureDuration(new java.math.BigDecimal("20.5"),
				new java.math.BigDecimal("5"), 45, 150);
		Trigger saved = triggers.save(withTemperature(t, byTemperature, true));
		assertEquals(byTemperature, saved.temperatureDuration());
		assertEquals(byTemperature, saved.withActive(false).temperatureDuration());
		assertEquals(List.of(saved), TriggerRepository.open(dataDir, registry).list());

		assertThrows(IllegalArgumentException.class, () -> triggers.save(withTemperature(t, byTemperature, false)),
				"only calendar triggers");
	}

	private static Trigger withTemperature(Trigger t, TemperatureDuration byTemperature, boolean calendar) {
		return new Trigger(t.id(), t.name(), t.active(), t.aiMayEdit(), t.onlyDuringSimulation(), t.weekdays(),
				t.variable(), t.value(), t.endValue(), t.start(), t.end(), t.pauses(),
				Condition.parseLines("light.living on"), calendar, false, null, byTemperature);
	}

	@Test
	void replacesAndDeletes() {
		triggers.save(trigger("light", "light.living", "true", "", null));
		triggers.save(trigger("light", "light.living", "false", "", null));
		assertEquals(1, triggers.list().size());
		assertEquals("false", triggers.list().getFirst().value());

		triggers.delete("light");
		assertTrue(TriggerRepository.open(dataDir, registry).list().isEmpty());
	}

	@Test
	void newIdsAreDerivedFromTheNameAndUnique() {
		assertEquals("licht-kueche-ost", triggers.newId("Licht Küche (Ost)"));
		triggers.save(trigger("light", "light.living", "true", "", null));
		assertEquals("light-2", triggers.newId("Light"));
	}

	@Test
	void notifiesListeners() {
		List<String> changed = new java.util.ArrayList<>();
		triggers.addListener(changed::add);
		triggers.save(trigger("light", "light.living", "true", "", null));
		triggers.delete("light");
		assertEquals(List.of("light", "light"), changed);
	}

	@Test
	void keepsTheAirConditioner() {
		ClimateTarget target = new ClimateTarget("a", "Bad", "cool", new java.math.BigDecimal("24"), "auto", 15);
		Trigger t = trigger("ac", "light.living", "true", "", null);
		for (String variable : new String[] { null, "light.living" }) {
			Trigger saved = triggers.save(new Trigger(t.id(), t.name(), true, false, false, t.weekdays(), variable, "true",
					"", t.start(), t.end(), null, List.of(), false, false, null, null, false, target));
			assertEquals(variable, saved.variable());
			assertEquals(saved, TriggerRepository.open(dataDir, registry).get("ac").orElseThrow());
		}
		assertThrows(IllegalArgumentException.class,
				() -> new Trigger(t.id(), t.name(), true, false, false, t.weekdays(), null, null, null, t.start(), t.end(),
						new Pauses(20, 60, 5, 15), List.of(), false, false, null, null, false, target));
	}

}
