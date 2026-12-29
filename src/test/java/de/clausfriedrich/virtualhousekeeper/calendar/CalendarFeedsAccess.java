package de.clausfriedrich.virtualhousekeeper.calendar;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.function.Function;

import de.clausfriedrich.virtualhousekeeper.phone.PhoneMessages;

/** Gives the tests of other packages calendar feeds without network and threads. */
public final class CalendarFeedsAccess {

	private CalendarFeedsAccess() {
	}

	public static CalendarFeeds open(Path dataDir, Function<String, String> files, PhoneMessages phone, Clock clock,
			ZoneId zone) {
		return new CalendarFeeds(dataDir, url -> files.apply(url).getBytes(StandardCharsets.UTF_8), phone, clock, zone);
	}

	public static void tick(CalendarFeeds feeds) {
		feeds.tick();
	}

	/** A file with one all-day event. */
	public static String file(String title, String day) {
		return "BEGIN:VCALENDAR\r\nBEGIN:VEVENT\r\nUID:" + day + "\r\nSUMMARY:" + title + "\r\nDTSTART;VALUE=DATE:"
				+ day.replace("-", "") + "\r\nEND:VEVENT\r\nEND:VCALENDAR\r\n";
	}

}
