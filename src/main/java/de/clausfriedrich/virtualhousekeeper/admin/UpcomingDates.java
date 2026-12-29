package de.clausfriedrich.virtualhousekeeper.admin;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeed;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeeds;

/** The section "Upcoming dates" of the overview: the next dates of the calendar feeds marked for it. */
final class UpcomingDates {

	static final int DAYS = 14;

	static final int MAX_ROWS = 15;

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE yyyy-MM-dd", Locale.ENGLISH);

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

	private UpcomingDates() {
	}

	/** Empty if no feed is marked for the overview. */
	static String section(CalendarFeeds feeds) {
		if (feeds == null || feeds.feeds().stream().noneMatch(CalendarFeed::onOverview)) {
			return "";
		}
		LocalDate today = feeds.today();
		List<CalendarFeeds.Dated> dates = feeds.entries(CalendarFeed::onOverview, today, today.plusDays(DAYS));
		StringBuilder html = new StringBuilder("<h2>Upcoming dates</h2>\n");
		if (dates.isEmpty()) {
			return html.append("<p class=\"muted\">Nothing in the next ").append(DAYS).append(" days.</p>\n").toString();
		}
		html.append("<div class=\"scroll\"><table><tr><th>Day</th><th>Entry</th><th>Calendar</th></tr>");
		for (CalendarFeeds.Dated d : dates.subList(0, Math.min(MAX_ROWS, dates.size()))) {
			html.append("<tr><td>").append(Html.escape(when(feeds, d.entry(), today)))
				.append("</td><td>").append(Html.escape(d.entry().title()))
				.append("</td><td>").append(Html.escape(d.feed().name()))
				.append("</td></tr>");
		}
		html.append("</table></div>\n");
		if (dates.size() > MAX_ROWS) {
			html.append("<p class=\"muted\">").append(dates.size() - MAX_ROWS).append(" more in the next ").append(DAYS)
				.append(" days.</p>\n");
		}
		return html.toString();
	}

	/** E.g. {@code Tomorrow}, {@code Today 19:00}, {@code Fri 2027-01-08} or {@code until Fri 2027-01-08}. */
	private static String when(CalendarFeeds feeds, CalendarEntry e, LocalDate today) {
		LocalDate first = feeds.firstDay(e);
		LocalDate last = feeds.lastDay(e);
		if (first.isBefore(today)) {
			return "until " + day(last, today).replace("Today", "today").replace("Tomorrow", "tomorrow");
		}
		String text = day(first, today);
		if (!e.allDay()) {
			return text + " " + TIME.format(e.start().atZone(feeds.zone()));
		}
		return last.equals(first) ? text : text + " – " + DAY.format(last);
	}

	private static String day(LocalDate day, LocalDate today) {
		return day.equals(today) ? "Today" : day.equals(today.plusDays(1)) ? "Tomorrow" : DAY.format(day);
	}

}
