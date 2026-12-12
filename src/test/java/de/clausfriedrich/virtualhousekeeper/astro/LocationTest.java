package de.clausfriedrich.virtualhousekeeper.astro;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

class LocationTest {

	@Test
	void emptyWithoutVariables() {
		assertTrue(Location.fromEnvironment(Map.of()).isEmpty());
	}

	@Test
	void readsBothVariables() {
		Location location = Location
			.fromEnvironment(Map.of("LOCATION_LATITUDE", " 52.52 ", "LOCATION_LONGITUDE", "-13.405"))
			.orElseThrow();

		assertEquals(52.52, location.latitude());
		assertEquals(-13.405, location.longitude());
	}

	@Test
	void rejectsOnlyOneVariable() {
		assertThrows(IllegalArgumentException.class,
				() -> Location.fromEnvironment(Map.of("LOCATION_LATITUDE", "52.52")));
	}

	@Test
	void rejectsDecimalComma() {
		IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Location
			.fromEnvironment(Map.of("LOCATION_LATITUDE", "52,52", "LOCATION_LONGITUDE", "13.405")));

		assertTrue(e.getMessage().contains("decimal point"), e.getMessage());
	}

	@Test
	void rejectsOutOfRange() {
		assertThrows(IllegalArgumentException.class, () -> Location
			.fromEnvironment(Map.of("LOCATION_LATITUDE", "91", "LOCATION_LONGITUDE", "13.405")));
		assertThrows(IllegalArgumentException.class, () -> Location
			.fromEnvironment(Map.of("LOCATION_LATITUDE", "52.52", "LOCATION_LONGITUDE", "NaN")));
	}

}
