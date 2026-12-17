package de.clausfriedrich.virtualhousekeeper.contacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.MonthDay;
import java.util.List;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.contacts.ContactDate.Kind;

class VCardDatesTest {

	private static String card(String... lines) {
		return "BEGIN:VCARD\r\nVERSION:3.0\r\n" + String.join("\r\n", lines) + "\r\nEND:VCARD\r\n";
	}

	@Test
	void readsBirthdayWithYear() {
		List<ContactDate> d = VCardDates.parse(card("N:Muster;Erika;;;", "FN:Erika Muster", "TEL;type=CELL:+49 170 1",
				"EMAIL:erika@example.org", "BDAY;VALUE=date:1976-12-20"));
		assertEquals(List.of(new ContactDate("Erika Muster", Kind.BIRTHDAY, null, MonthDay.of(12, 20), 1976)), d);
	}

	@Test
	void appleWithoutYearHasNoYear() {
		assertNull(VCardDates.parse(card("FN:Max", "BDAY;X-APPLE-OMIT-YEAR=1604:1604-03-14")).getFirst().year());
		assertNull(VCardDates.parse(card("FN:Max", "BDAY:1604-03-14")).getFirst().year());
		assertEquals(MonthDay.of(3, 14), VCardDates.parse(card("FN:Max", "BDAY:1604-03-14")).getFirst().day());
	}

	@Test
	void readsOtherDateFormats() {
		assertEquals(new ContactDate("A", Kind.BIRTHDAY, null, MonthDay.of(3, 14), 1980),
				VCardDates.parse(card("FN:A", "BDAY:19800314")).getFirst());
		assertEquals(new ContactDate("A", Kind.BIRTHDAY, null, MonthDay.of(3, 14), 1980),
				VCardDates.parse(card("FN:A", "BDAY:1980-03-14T00:00:00Z")).getFirst());
		assertEquals(new ContactDate("A", Kind.BIRTHDAY, null, MonthDay.of(3, 14), null),
				VCardDates.parse(card("FN:A", "BDAY:--0314")).getFirst());
		assertEquals(new ContactDate("A", Kind.BIRTHDAY, null, MonthDay.of(3, 14), null),
				VCardDates.parse(card("FN:A", "BDAY:--03-14")).getFirst());
		assertTrue(VCardDates.parse(card("FN:A", "BDAY:unknown")).isEmpty());
		assertTrue(VCardDates.parse(card("FN:A", "BDAY:2000-02-30")).isEmpty());
	}

	@Test
	void readsAnniversariesWithTheirLabels() {
		List<ContactDate> d = VCardDates.parse(card("FN:Anna und Ben", "item1.X-ABDATE;type=pref:2001-06-15",
				"item1.X-ABLabel:_$!<Anniversary>!$_", "ITEM2.X-ABDATE:1604-09-01", "item2.X-ABLabel:Kennengelernt",
				"X-ABDATE:2010-01-02", "ANNIVERSARY:20050505"));
		assertEquals(List.of(new ContactDate("Anna und Ben", Kind.ANNIVERSARY, "Anniversary", MonthDay.of(6, 15), 2001),
				new ContactDate("Anna und Ben", Kind.ANNIVERSARY, "Kennengelernt", MonthDay.of(9, 1), null),
				new ContactDate("Anna und Ben", Kind.ANNIVERSARY, null, MonthDay.of(1, 2), 2010),
				new ContactDate("Anna und Ben", Kind.ANNIVERSARY, "Anniversary", MonthDay.of(5, 5), 2005)), d);
	}

	@Test
	void nameFromNWithoutFnAndUnescaped() {
		assertEquals("Dr. Erika Maria Muster",
				VCardDates.parse(card("N:Muster;Erika;Maria;Dr.;", "BDAY:1976-12-20")).getFirst().name());
		assertEquals("Müller, Hans", VCardDates.parse(card("FN:Müller\\, Hans", "BDAY:1976-12-20")).getFirst().name());
		assertTrue(VCardDates.parse(card("BDAY:1976-12-20")).isEmpty());
	}

	@Test
	void foldedLinesAndSeveralCards() {
		String text = "BEGIN:VCARD\nFN:Lang\n e Name\nBDAY:1990-01-01\nEND:VCARD\n" + card("FN:B", "BDAY:1991-02-02");
		List<ContactDate> d = VCardDates.parse(text);
		assertEquals(2, d.size());
		assertEquals("Lange Name", d.getFirst().name());
		assertEquals("B", d.get(1).name());
	}

	@Test
	void contactWithoutDatesGivesNothing() {
		assertTrue(VCardDates.parse(card("FN:Firma", "ORG:Firma", "ADR:;;Weg 1;Ort;;12345;DE")).isEmpty());
	}

}
