package de.clausfriedrich.virtualhousekeeper.contacts;

import java.time.MonthDay;

/**
 * A date that comes back every year, read from a contact: the birthday or another date such as a
 * wedding anniversary. Nothing else of the contact is kept.
 *
 * @param name  the name of the contact
 * @param kind  birthday or anniversary
 * @param label the label of an anniversary as the contact names it (e.g. {@code Anniversary}),
 *              {@code null} for birthdays and dates without a label
 * @param day   month and day
 * @param year  the year it happened, {@code null} if not known
 */
public record ContactDate(String name, Kind kind, String label, MonthDay day, Integer year) {

	public enum Kind {

		BIRTHDAY, ANNIVERSARY

	}

}
