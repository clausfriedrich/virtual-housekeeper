package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

class ConditionTest {

	@Test
	void parsesAndWritesTheThreeForms() {
		List<Condition> list = Condition.parseLines("rain.enough off\n\n  temperature.outside < 5,5 \nhistorian:32 MIN 24h > -2");
		assertEquals(3, list.size());
		assertEquals("rain.enough off", list.get(0).toString());
		assertEquals("temperature.outside < 5.5", list.get(1).toString());
		assertEquals("historian:32 min 24h > -2", list.get(2).toString());
		assertEquals(list, Condition.parseLines(String.join("\n", list.stream().map(Condition::toString).toList())));
	}

	@Test
	void parsesAndWritesTheIncreaseOfACounter() {
		Condition c = Condition.parse("historian:1293 DELTA 7d < 10");
		assertEquals(Condition.Statistic.DELTA, c.statistic());
		assertEquals(168, c.hours());
		assertEquals("historian:1293 delta 7d < 10", c.toString());
		assertEquals(c, Condition.parse("historian:1293 delta 168h < 10"));
		assertEquals("historian:1293 delta 36h > 2.5", Condition.parse("historian:1293 delta 36h > 2,5").toString());
		assertEquals("historian:32 min 48h < 5", Condition.parse("historian:32 min 2d < 5").toString());
		assertEquals(744, Condition.parse("historian:1293 delta 31d < 10").hours());
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("historian:1293 delta 32d < 10"));
	}

	@Test
	void parsesAndWritesWeatherConditions() {
		List<Condition> list = Condition.parseLines("weather:temp_max > 28\nWEATHER:Wind<20,5\nweather:gusts > 40");
		assertEquals(Condition.Weather.TEMP_MAX, list.get(0).weather());
		assertTrue(list.get(0).isWeather());
		assertEquals("weather:temp_max > 28", list.get(0).toString());
		assertEquals("weather:wind < 20.5", list.get(1).toString());
		assertEquals(Condition.Weather.GUSTS, list.get(2).weather());
		assertEquals(list, Condition.parseLines(String.join("\n", list.stream().map(Condition::toString).toList())));
	}

	@Test
	void rejectsWrongWeatherConditions() {
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("weather:temp_max on"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("weather:sunshine > 5"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("weather:wind"));
	}

	@Test
	void parsesAndWritesClimateConditions() {
		List<Condition> list = Condition.parseLines("climate:Wohnzimmer temp > 26\nCLIMATE: Büro oben humidity<60,5\n"
				+ "climate:Temp power OFF\nclimate:Bad on temp < 5");
		assertEquals("climate:Wohnzimmer temp > 26", list.get(0).toString());
		assertEquals("climate:Büro oben humidity < 60.5", list.get(1).toString());
		assertEquals("Büro oben", list.get(1).room());
		assertEquals(new Condition("Temp", Condition.Climate.POWER, Condition.Operator.OFF, null), list.get(2));
		assertEquals("Bad on", list.get(3).room());
		assertEquals(list, Condition.parseLines(String.join("\n", list.stream().map(Condition::toString).toList())));
		for (String wrong : List.of("climate:Bad power > 5", "climate:Bad temp on", "climate:temp > 5", "climate:Bad",
				"climate:Bad temp >", "climate:Bad power on 5", "climate:Bad mode on")) {
			assertThrows(IllegalArgumentException.class, () -> Condition.parse(wrong), wrong);
		}
	}

	@Test
	void compares() {
		assertTrue(Condition.parse("a on").test(true));
		assertTrue(Condition.parse("a off").test(false));
		assertTrue(Condition.parse("a < 5").test(new BigDecimal("4.9")));
		assertFalse(Condition.parse("a < 5").test(new BigDecimal("5")));
		assertTrue(Condition.parse("a > 5").test(new BigDecimal("6")));
	}

	@Test
	void rejectsWhatItDoesNotUnderstand() {
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("a = 5"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("a <"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("a on 5"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("historian:32 min 24h on"));
		assertThrows(IllegalArgumentException.class, () -> Condition.parse("historian:32 min 0h < 5"));
	}

}
