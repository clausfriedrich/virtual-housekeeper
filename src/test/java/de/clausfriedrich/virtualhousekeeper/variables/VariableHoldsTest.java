package de.clausfriedrich.virtualhousekeeper.variables;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class VariableHoldsTest {

	@Test
	void fallsBackOnlyWhenTheLastHolderLetsGo() {
		VariableHolds holds = new VariableHolds();
		holds.hold("light", "trigger a");
		holds.hold("light", "camera keller/PERSON");
		holds.hold("light", "trigger a");
		assertEquals(List.of("trigger a", "camera keller/PERSON"), holds.holders("light"));
		assertFalse(holds.release("light", "trigger a"));
		assertTrue(holds.isHeld("light"));
		assertTrue(holds.release("light", "camera keller/PERSON"));
		assertFalse(holds.isHeld("light"));
	}

	@Test
	void releasingWhatNobodyHoldsAllowsTheEndValue() {
		assertTrue(new VariableHolds().release("light", "trigger a"));
	}

}
