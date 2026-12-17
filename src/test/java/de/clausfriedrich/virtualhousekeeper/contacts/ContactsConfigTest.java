package de.clausfriedrich.virtualhousekeeper.contacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarConfig;

class ContactsConfigTest {

	private static final CalendarConfig CALENDAR = CalendarConfig
		.fromEnvironment(Map.of("CALENDAR_USER", "me@icloud.com", "CALENDAR_PASSWORD", "pw", "CALENDAR_NAME", "Home"));

	private static final CalendarConfig NO_CALENDAR = CalendarConfig.fromEnvironment(Map.of());

	@Test
	void offByDefault() {
		assertFalse(ContactsConfig.fromEnvironment(Map.of(), CALENDAR).enabled());
		assertFalse(ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", "false"), CALENDAR).enabled());
		assertFalse(ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", ""), NO_CALENDAR).enabled());
	}

	@Test
	void usesTheCalendarLoginAndICloudByDefault() {
		ContactsConfig c = ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", "TRUE"), CALENDAR);
		assertTrue(c.enabled());
		assertEquals("me@icloud.com", c.user());
		assertEquals("pw", c.password());
		assertEquals("https://contacts.icloud.com", c.url().toString());
		assertEquals("https://dav.example/card", ContactsConfig
			.fromEnvironment(Map.of("CONTACTS_DATES", "true", "CONTACTS_URL", "https://dav.example/card/"), CALENDAR)
			.url()
			.toString());
	}

	@Test
	void rejectsWrongValues() {
		assertThrows(IllegalArgumentException.class,
				() -> ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", "yes"), CALENDAR));
		assertThrows(IllegalArgumentException.class,
				() -> ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", "true"), NO_CALENDAR));
		assertThrows(IllegalArgumentException.class, () -> ContactsConfig
			.fromEnvironment(Map.of("CONTACTS_DATES", "true", "CONTACTS_URL", "ftp://x"), CALENDAR));
	}

	@Test
	void toStringHasNoLogin() {
		String s = ContactsConfig.fromEnvironment(Map.of("CONTACTS_DATES", "true"), CALENDAR).toString();
		assertFalse(s.contains("me@icloud.com"));
		assertFalse(s.contains("pw"));
	}

}
