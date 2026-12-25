package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TemperatureDurationTest {

	private static TemperatureDuration of(String base, String percent, int min, int max) {
		return new TemperatureDuration(new BigDecimal(base), new BigDecimal(percent), min, max);
	}

	@ParameterizedTest
	@CsvSource({ "20, 90", "24, 108", "23.4, 105", "16, 72", "10, 45", "0, 45", "-10, 45", "33, 149", "34, 150", "40, 150" })
	void changesByPercentPerDegreeWithinTheLimits(String temperature, int minutes) {
		assertEquals(minutes, of("20", "5", 45, 150).minutes(90, new BigDecimal(temperature)));
	}

	@Test
	void explainsTheDuration() {
		TemperatureDuration d = of("20", "5", 45, 150);
		assertEquals("Duration 90 min: up to 20 °C forecast, 0 % (5 % per degree from 20 °C).",
				d.explain(90, new BigDecimal("20.0")));
		assertEquals("Duration 81 min instead of 90 min: up to 18 °C forecast, -10 % (5 % per degree from 20 °C).",
				d.explain(90, new BigDecimal("18.0")));
		assertEquals("Duration 150 min instead of 90 min: up to 35.5 °C forecast, +77.5 % (5 % per degree from 20 °C), "
				+ "limited to the longest duration.", d.explain(90, new BigDecimal("35.5")));
	}

	@Test
	void rejectsValuesThatMakeNoSense() {
		assertThrows(IllegalArgumentException.class, () -> of("51", "5", 45, 150));
		assertThrows(IllegalArgumentException.class, () -> of("20", "0", 45, 150));
		assertThrows(IllegalArgumentException.class, () -> of("20", "101", 45, 150));
		assertThrows(IllegalArgumentException.class, () -> of("20", "5", 0, 150));
		assertThrows(IllegalArgumentException.class, () -> of("20", "5", 45, 44));
		assertThrows(IllegalArgumentException.class, () -> of("20", "5", 45, 1441));
	}

}
