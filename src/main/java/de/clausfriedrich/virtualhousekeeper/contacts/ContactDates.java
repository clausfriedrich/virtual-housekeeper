package de.clausfriedrich.virtualhousekeeper.contacts;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.MonthDay;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Birthdays and anniversaries of the contacts for a period of up to 12 months, read on request
 * from all address books.
 */
public final class ContactDates {

	private static final Logger log = LoggerFactory.getLogger(ContactDates.class);

	/** Longest period in months. */
	public static final int MAX_MONTHS = 12;

	/**
	 * A date in the period.
	 *
	 * @param date     the day it falls on in the period
	 * @param contact  what the contact says
	 * @param count    the age reached (birthday) or the years since (anniversary), {@code null}
	 *                 if the year is not known
	 * @param moved    whether the date is 29 February and was moved to 28 February, as the year
	 *                 has no 29 February
	 */
	public record Occurrence(LocalDate date, ContactDate contact, Integer count, boolean moved) {
	}

	private final CardDavClient client;

	private final Clock clock;

	private final ZoneId zone;

	public ContactDates(CardDavClient client, Clock clock, ZoneId zone) {
		this.client = client;
		this.clock = clock;
		this.zone = zone;
	}

	public ZoneId zone() {
		return zone;
	}

	public LocalDate today() {
		return LocalDate.ofInstant(clock.instant(), zone);
	}

	/**
	 * The birthdays and anniversaries of the days {@code from} to {@code to} (both inclusive),
	 * sorted by day and name.
	 *
	 * @throws IllegalArgumentException if {@code to} is before {@code from} or the period is longer
	 *                                  than {@link #MAX_MONTHS} months
	 * @throws ContactsException        if the contacts cannot be read
	 */
	public List<Occurrence> between(LocalDate from, LocalDate to) {
		if (to.isBefore(from)) {
			throw new IllegalArgumentException("'to' is before 'from'.");
		}
		if (!to.isBefore(from.plusMonths(MAX_MONTHS))) {
			throw new IllegalArgumentException("The period may be at most " + MAX_MONTHS + " months long; 'to' must be "
					+ "before " + from.plusMonths(MAX_MONTHS) + ".");
		}
		Set<ContactDate> dates = new LinkedHashSet<>();
		List<String> cards = client.vCards();
		for (String card : cards) {
			dates.addAll(VCardDates.parse(card));
		}
		log.debug("{} contacts read, {} yearly dates.", cards.size(), dates.size());
		List<Occurrence> result = new ArrayList<>();
		for (ContactDate d : dates) {
			for (int y = from.getYear(); y <= to.getYear(); y++) {
				LocalDate day = on(d.day(), y);
				if (day.isBefore(from) || day.isAfter(to) || d.year() != null && y < d.year()) {
					continue;
				}
				result.add(new Occurrence(day, d, d.year() == null ? null : y - d.year(),
						!d.day().isValidYear(y)));
			}
		}
		result.sort(Comparator.comparing(Occurrence::date)
			.thenComparing(o -> o.contact().name(), String.CASE_INSENSITIVE_ORDER)
			.thenComparing(o -> o.contact().kind()));
		return result;
	}

	/** The day in {@code year}; 29 February becomes 28 February in a year without it. */
	static LocalDate on(MonthDay day, int year) {
		return day.isValidYear(year) ? day.atYear(year) : LocalDate.of(year, Month.FEBRUARY, 28);
	}

}
