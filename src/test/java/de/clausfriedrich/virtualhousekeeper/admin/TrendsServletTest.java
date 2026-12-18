package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.DataPoint;

class TrendsServletTest {

	@Test
	void theEntryOfTheListStartsWithTheId() {
		DataPoint d = new DataPoint(30, "BidCos-RF.IEQ0207266:1.TEMPERATURE", "Aussen", "Garten", null, "°C", "FLOAT");
		String entry = TrendsServlet.entry(d);
		assertEquals("30 – Aussen (TEMPERATURE, °C, Garten)", entry);
		assertEquals(30L, TrendsServlet.historianId(entry));
		assertEquals("7 – SysVar.1.VALUE (VALUE)",
				TrendsServlet.entry(new DataPoint(7, "SysVar.1.VALUE", null, null, null, null, "BOOL")));
	}

	@Test
	void anIdCanStillBeTypedByHand() {
		assertEquals(277L, TrendsServlet.historianId(" 277 "));
		assertNull(TrendsServlet.historianId(""));
		assertNull(TrendsServlet.historianId(null));
		assertThrows(IllegalArgumentException.class, () -> TrendsServlet.historianId("Aussen"));
		assertThrows(IllegalArgumentException.class, () -> TrendsServlet.historianId("12a"));
	}

}
