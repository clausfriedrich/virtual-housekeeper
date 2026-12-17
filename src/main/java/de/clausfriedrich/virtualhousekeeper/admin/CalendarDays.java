package de.clausfriedrich.virtualhousekeeper.admin;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarEntry;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;

/**
 * The calendar of yesterday, today and tomorrow for the overview: one column per day, all-day
 * entries on top, below them a time grid with the timed entries as blocks (side by side where they
 * overlap) and a line at the current time. Pure HTML and CSS, no scripts.
 */
final class CalendarDays {

	/** Hours shown at least; widened to every entry of the three days. */
	static final int FIRST_HOUR = 6;

	static final int LAST_HOUR = 23;

	/** Short entries take at least this much room, so that their time stays readable. */
	static final int MIN_MINUTES = 30;

	/** Height of one hour in the grid; the hour lines in the CSS of {@link Html} use the same. */
	static final double HOUR_REM = 2.6;

	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);

	private static final String[] NAMES = { "Yesterday", "Today", "Tomorrow" };

	/** A timed entry cut to one day, in minutes since its midnight. */
	private record Block(CalendarEntry entry, CalendarService.Kind kind, int from, int to) {
	}

	private CalendarDays() {
	}

	/** The section, or an empty string without a calendar. */
	static String section(CalendarService calendar, Instant now, ZoneId zone) {
		if (calendar == null || !calendar.enabled()) {
			return "";
		}
		return section(calendar.entries(), e -> calendar.classify(e).kind(), now, zone);
	}

	/** The section for the entries; {@code kind} says what an entry is (sets its colour). */
	static String section(List<CalendarEntry> entries, Function<CalendarEntry, CalendarService.Kind> kind,
			Instant now, ZoneId zone) {
		LocalDate today = LocalDate.ofInstant(now, zone);
		List<List<CalendarEntry>> allDay = new ArrayList<>();
		List<List<Block>> timed = new ArrayList<>();
		int first = FIRST_HOUR;
		int last = LAST_HOUR;
		for (int i = 0; i < 3; i++) {
			LocalDate day = today.plusDays(i - 1L);
			List<CalendarEntry> dayEntries = new ArrayList<>();
			List<Block> blocks = new ArrayList<>();
			for (CalendarEntry e : entries) {
				if (e.allDay()) {
					if (e.covers(day)) {
						dayEntries.add(e);
					}
					continue;
				}
				Block b = block(e, kind.apply(e), day, zone);
				if (b != null) {
					blocks.add(b);
					first = Math.min(first, b.from() / 60);
					last = Math.max(last, (b.to() + 59) / 60);
				}
			}
			blocks.sort(Comparator.comparingInt(Block::from).thenComparing(b -> -b.to()));
			allDay.add(dayEntries);
			timed.add(blocks);
		}
		int nowMinute = (int) ChronoUnit.MINUTES.between(today.atStartOfDay(zone), now.atZone(zone));
		// The grid always shows the current time
		first = Math.min(first, nowMinute / 60);
		last = Math.max(last, Math.min(24, nowMinute / 60 + 1));
		return html(today, allDay, timed, first, last, nowMinute, kind);
	}

	/** The part of a timed entry on the day, or {@code null} if it is not on the day. */
	private static Block block(CalendarEntry e, CalendarService.Kind kind, LocalDate day, ZoneId zone) {
		ZonedDateTime start = day.atStartOfDay(zone);
		ZonedDateTime end = day.plusDays(1).atStartOfDay(zone);
		Instant from = e.start().isBefore(start.toInstant()) ? start.toInstant() : e.start();
		Instant to = e.end().isAfter(end.toInstant()) ? end.toInstant() : e.end();
		// An entry without length counts on the day of its start
		boolean onDay = to.isAfter(from) || e.start().equals(from) && from.isBefore(end.toInstant());
		if (!onDay) {
			return null;
		}
		int fromMinute = (int) ChronoUnit.MINUTES.between(start, from.atZone(zone));
		int toMinute = (int) ChronoUnit.MINUTES.between(start, to.atZone(zone));
		return new Block(e, kind, fromMinute, Math.max(toMinute, fromMinute));
	}

	private static String html(LocalDate today, List<List<CalendarEntry>> allDay, List<List<Block>> timed, int first,
			int last, int nowMinute, Function<CalendarEntry, CalendarService.Kind> kind) {
		int hours = last - first;
		StringBuilder html = new StringBuilder("<h2>Calendar</h2>\n<section class=\"cal\">\n");
		// Head row: empty corner, then the days
		html.append("<div class=\"cal-corner\"></div>");
		for (int i = 0; i < 3; i++) {
			LocalDate day = today.plusDays(i - 1L);
			html.append("<div class=\"cal-head").append(i == 1 ? " today" : "").append("\"><strong>")
				.append(NAMES[i])
				.append("</strong><small>")
				.append(Html.escape(DATE.format(day)))
				.append("</small></div>");
		}
		// All-day row
		boolean anyAllDay = allDay.stream().anyMatch(l -> !l.isEmpty());
		if (anyAllDay) {
			html.append("<div class=\"cal-corner cal-label\">all day</div>");
			for (int i = 0; i < 3; i++) {
				html.append("<div class=\"cal-allday").append(i == 1 ? " today" : "").append("\">");
				for (CalendarEntry e : allDay.get(i)) {
					html.append("<span class=\"cal-entry ").append(css(kind.apply(e))).append("\" title=\"")
						.append(Html.escape(e.title()))
						.append("\">")
						.append(Html.escape(e.title()))
						.append("</span>");
				}
				html.append("</div>");
			}
		}
		// Hour labels
		html.append("<div class=\"cal-hours\" style=\"height:").append(rem(hours * HOUR_REM)).append("\">");
		for (int h = first; h < last; h++) {
			html.append("<span style=\"top:").append(percent((h - first) * 60.0, hours)).append("\">")
				.append(String.format(Locale.ROOT, "%02d:00", h))
				.append("</span>");
		}
		html.append("</div>");
		// Day columns
		for (int i = 0; i < 3; i++) {
			html.append("<div class=\"cal-day").append(i == 1 ? " today" : "").append("\" style=\"height:")
				.append(rem(hours * HOUR_REM))
				.append("\">");
			List<Block> blocks = timed.get(i);
			int[] lanes = lanes(blocks);
			int[] widths = widths(blocks, lanes);
			for (int b = 0; b < blocks.size(); b++) {
				Block block = blocks.get(b);
				double top = block.from() - first * 60.0;
				double length = Math.max(block.to() - block.from(), MIN_MINUTES);
				double width = 100.0 / widths[b];
				String time = clock(block.from()) + "–" + clock(block.to());
				html.append("<div class=\"cal-entry ").append(css(block.kind())).append("\" style=\"top:")
					.append(percent(top, hours))
					.append(";height:")
					.append(percent(length, hours))
					.append(";left:")
					.append(pct(width * lanes[b]))
					.append(";width:")
					.append(pct(width))
					.append("\" title=\"")
					.append(Html.escape(time + " " + block.entry().title()))
					.append("\"><small>")
					.append(Html.escape(time))
					.append("</small> ")
					.append(Html.escape(block.entry().title()))
					.append("</div>");
			}
			if (i == 1 && nowMinute >= first * 60 && nowMinute <= last * 60) {
				html.append("<div class=\"cal-now\" style=\"top:").append(percent(nowMinute - first * 60.0, hours))
					.append("\"></div>");
			}
			html.append("</div>");
		}
		html.append("\n</section>\n<p class=\"cal-legend\"><span class=\"cal-entry trigger\">Trigger</span>"
				+ "<span class=\"cal-entry status\">Day status</span><span class=\"cal-entry planned\">Planned</span>"
				+ "<span class=\"cal-entry info\">Other</span><span class=\"cal-entry ignored\">Ignored</span></p>\n");
		if (allDay.stream().allMatch(List::isEmpty) && timed.stream().allMatch(List::isEmpty)) {
			html.append("<p class=\"muted\">No entries from yesterday to tomorrow.</p>\n");
		}
		return html.toString();
	}

	/** Lane of each block: the first lane free at its start. */
	private static int[] lanes(List<Block> blocks) {
		int[] lanes = new int[blocks.size()];
		List<Integer> laneEnds = new ArrayList<>();
		for (int b = 0; b < blocks.size(); b++) {
			Block block = blocks.get(b);
			int lane = 0;
			while (lane < laneEnds.size() && laneEnds.get(lane) > block.from()) {
				lane++;
			}
			if (lane == laneEnds.size()) {
				laneEnds.add(0);
			}
			laneEnds.set(lane, Math.max(block.to(), block.from() + MIN_MINUTES));
			lanes[b] = lane;
		}
		return lanes;
	}

	/** For each block the number of lanes of its group of overlapping blocks. */
	private static int[] widths(List<Block> blocks, int[] lanes) {
		int[] widths = new int[blocks.size()];
		int groupStart = 0;
		int groupEnd = -1;
		for (int b = 0; b <= blocks.size(); b++) {
			if (b == blocks.size() || blocks.get(b).from() >= groupEnd) {
				int max = 0;
				for (int g = groupStart; g < b; g++) {
					max = Math.max(max, lanes[g] + 1);
				}
				for (int g = groupStart; g < b; g++) {
					widths[g] = max;
				}
				groupStart = b;
				groupEnd = -1;
			}
			if (b < blocks.size()) {
				Block block = blocks.get(b);
				groupEnd = Math.max(groupEnd, Math.max(block.to(), block.from() + MIN_MINUTES));
			}
		}
		return widths;
	}

	/** Minutes since midnight as HH:mm, the end of the day as 24:00. */
	private static String clock(int minute) {
		return String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60);
	}

	static String css(CalendarService.Kind kind) {
		return switch (kind) {
			case TRIGGER -> "trigger";
			case DAY_STATUS -> "status";
			case PLANNED -> "planned";
			case IGNORED -> "ignored";
			case INFO -> "info";
		};
	}

	private static String percent(double minutes, int hours) {
		return pct(minutes * 100.0 / (hours * 60.0));
	}

	private static String pct(double value) {
		return String.format(Locale.ROOT, "%.3f%%", value);
	}

	private static String rem(double value) {
		return String.format(Locale.ROOT, "%.1frem", value);
	}

}
