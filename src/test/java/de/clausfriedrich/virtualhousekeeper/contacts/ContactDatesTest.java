package de.clausfriedrich.virtualhousekeeper.contacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.Test;

class ContactDatesTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-17T07:00:00Z"), ZoneOffset.UTC);

	private static ContactDates dates(String... cards) {
		return new ContactDates(() -> List.of(cards), CLOCK, ZoneId.of("Europe/Berlin"));
	}

	private static String card(String fn, String... lines) {
		return "BEGIN:VCARD\nFN:" + fn + "\n" + String.join("\n", lines) + "\nEND:VCARD\n";
	}

	@Test
	void ageOnlyWithKnownYear() {
		List<ContactDates.Occurrence> o = dates(card("Erika", "BDAY:1976-12-20"), card("Max", "BDAY:1604-12-21"))
			.between(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 31));
		assertEquals(2, o.size());
		assertEquals(LocalDate.of(2026, 12, 20), o.getFirst().date());
		assertEquals(50, o.getFirst().count());
		assertEquals("Max", o.get(1).contact().name());
		assertNull(o.get(1).count());
	}

	@Test
	void periodOverNewYearAndSorted() {
		List<ContactDates.Occurrence> o = dates(card("B", "BDAY:2000-01-02"), card("A", "BDAY:2000-12-30"),
				card("C", "item1.X-ABDATE:1990-01-02", "item1.X-ABLabel:_$!<Anniversary>!$_"))
			.between(LocalDate.of(2026, 12, 17), LocalDate.of(2027, 1, 5));
		assertEquals(List.of("A", "B", "C"), o.stream().map(x -> x.contact().name()).toList());
		assertEquals(LocalDate.of(2027, 1, 2), o.get(1).date());
		assertEquals(27, o.get(1).count());
		assertEquals(37, o.get(2).count());
	}

	@Test
	void leapDayFallsOnTheTwentyEighth() {
		ContactDates d = dates(card("Leap", "BDAY:2000-02-29"));
		ContactDates.Occurrence o = d.between(LocalDate.of(2027, 2, 1), LocalDate.of(2027, 3, 1)).getFirst();
		assertEquals(LocalDate.of(2027, 2, 28), o.date());
		assertTrue(o.moved());
		ContactDates.Occurrence leap = d.between(LocalDate.of(2028, 2, 1), LocalDate.of(2028, 3, 1)).getFirst();
		assertEquals(LocalDate.of(2028, 2, 29), leap.date());
		assertFalse(leap.moved());
		assertEquals(28, leap.count());
	}

	@Test
	void periodOfAtMostTwelveMonths() {
		ContactDates d = dates(card("A", "BDAY:2000-12-17"));
		assertEquals(1, d.between(LocalDate.of(2026, 12, 17), LocalDate.of(2027, 12, 16)).size());
		assertThrows(IllegalArgumentException.class,
				() -> d.between(LocalDate.of(2026, 12, 17), LocalDate.of(2027, 12, 17)));
		assertThrows(IllegalArgumentException.class,
				() -> d.between(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 16)));
	}

	@Test
	void nothingBeforeTheYearItHappened() {
		assertTrue(dates(card("Baby", "BDAY:2027-03-01")).between(LocalDate.of(2026, 12, 17), LocalDate.of(2027, 1, 31))
			.isEmpty());
		assertEquals(0, dates(card("Baby", "BDAY:2027-03-01"))
			.between(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 1))
			.getFirst()
			.count());
	}

	@Test
	void sameContactInTwoAddressBooksOnce() {
		String c = card("A", "BDAY:2000-12-20");
		assertEquals(1, dates(c, c).between(LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 31)).size());
	}

}
