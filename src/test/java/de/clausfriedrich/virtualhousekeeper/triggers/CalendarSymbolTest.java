package de.clausfriedrich.virtualhousekeeper.triggers;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class CalendarSymbolTest {

	@Test
	void everySymbolIsReadWithAndWithoutVariationSelector() {
		for (CalendarSymbol s : CalendarSymbol.values()) {
			String bare = s.emoji().replace("\uFE0F", "");
			for (String title : new String[] { bare + " Name", bare + "\uFE0F Name", bare + "Name" }) {
				assertEquals(Optional.of(s), CalendarSymbol.at(title), title);
				assertEquals("Name", s.after(title), title);
			}
		}
	}

}
