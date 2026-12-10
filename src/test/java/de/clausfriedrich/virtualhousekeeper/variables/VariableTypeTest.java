package de.clausfriedrich.virtualhousekeeper.variables;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class VariableTypeTest {

	@Test
	void normalizesBooleans() {
		assertEquals("true", VariableType.BOOLEAN.normalize(" TRUE "));
		assertEquals("false", VariableType.BOOLEAN.normalize("false"));
		assertThrows(IllegalArgumentException.class, () -> VariableType.BOOLEAN.normalize("1"));
	}

	@Test
	void normalizesNumbers() {
		assertEquals("1.5", VariableType.NUMBER.normalize("1.50"));
		assertEquals("100", VariableType.NUMBER.normalize("1E+2"));
		assertEquals("0", VariableType.NUMBER.normalize("-0.0"));
		assertThrows(IllegalArgumentException.class, () -> VariableType.NUMBER.normalize("1,5"));
	}

	@Test
	void limitsStrings() {
		assertEquals(" a ", VariableType.STRING.normalize(" a "));
		assertThrows(IllegalArgumentException.class,
				() -> VariableType.STRING.normalize("x".repeat(VariableType.MAX_STRING_LENGTH + 1)));
	}

	@Test
	void rejectsInvalidKeys() {
		assertThrows(IllegalArgumentException.class, () -> new VariableDefinition("Presence.Away", "g",
				VariableType.BOOLEAN, null, true, Visibility.PUBLIC, null, null));
	}

}
