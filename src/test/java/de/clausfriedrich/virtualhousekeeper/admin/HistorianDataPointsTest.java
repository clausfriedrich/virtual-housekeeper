package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.DataPoint;

class HistorianDataPointsTest {

	@Test
	void theEntryOfTheListStartsWithTheId() {
		DataPoint d = new DataPoint(30, "BidCos-RF.IEQ0207266:1.TEMPERATURE", "Aussen", "Garten", null, "°C", "FLOAT");
		String entry = HistorianDataPoints.entry(d);
		assertEquals("30 – Aussen (TEMPERATURE, °C, Garten)", entry);
		assertEquals(30L, HistorianDataPoints.id(entry));
		assertEquals("7 – SysVar.1.VALUE (VALUE)",
				HistorianDataPoints.entry(new DataPoint(7, "SysVar.1.VALUE", null, null, null, null, "BOOL")));
	}

	@Test
	void anIdCanStillBeTypedByHand() {
		assertEquals(277L, HistorianDataPoints.id(" 277 "));
		assertNull(HistorianDataPoints.id(""));
		assertNull(HistorianDataPoints.id(null));
		assertThrows(IllegalArgumentException.class, () -> HistorianDataPoints.id("Aussen"));
		assertThrows(IllegalArgumentException.class, () -> HistorianDataPoints.id("12a"));
	}

	@Test
	void aChosenDataPointBecomesAConditionLine() {
		String text = TriggersServletForm.add("rain.enough off\n", "30 – Aussen (TEMPERATURE, °C)", "min", "24", "<", "5");
		assertEquals("rain.enough off\nhistorian:30 min 24h < 5", text);
		assertEquals(5, de.clausfriedrich.virtualhousekeeper.triggers.Condition.parseLines(text).get(1).threshold()
			.intValue());
		assertEquals("historian:1293 delta 7d < 10",
				TriggersServletForm.add("", "1293 – Rain (RAIN_COUNTER, mm)", "delta", " 7d ", "<", "10"));
		assertEquals("x", TriggersServletForm.add("x", " ", "min", "24", "<", "5"));
		assertEquals("historian:Aussen max 2h > 1", TriggersServletForm.add("", "Aussen", "max", "2", ">", "1"));
	}

	/** Shortcut to the form of the trigger page. */
	private static final class TriggersServletForm {

		static String add(String conditions, String point, String statistic, String hours, String operator,
				String value) {
			return TriggersServlet.Form.withHistorianCondition(conditions, point, statistic, hours, operator, value);
		}

	}

}
