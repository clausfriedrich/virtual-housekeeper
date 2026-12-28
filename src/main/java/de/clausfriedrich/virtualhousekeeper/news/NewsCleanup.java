package de.clausfriedrich.virtualhousekeeper.news;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Cleans up the news database with the configured limits: deletes old texts, old items, and gives the space
 * back. The time of publication counts, without one the time of the first fetch.
 */
final class NewsCleanup {

	private static final Logger log = LoggerFactory.getLogger(NewsCleanup.class);

	/** @param freedBytes by how much the database file became smaller */
	record Result(Instant at, long texts, long articles, long freedBytes) {
	}

	private final NewsDatabase database;

	private final Clock clock;

	NewsCleanup(NewsDatabase database, Clock clock) {
		this.database = database;
		this.clock = clock;
	}

	/** What {@link #run} would delete now. */
	NewsDatabase.Affected preview(NewsConfig c) {
		return database.affected(before(c.deleteTextsAfterDays()), before(c.deleteAllAfterDays()));
	}

	Result run(NewsConfig c) {
		long before = database.bytes();
		NewsDatabase.Affected deleted = database.delete(before(c.deleteTextsAfterDays()), before(c.deleteAllAfterDays()));
		if (deleted.texts() > 0 || deleted.articles() > 0) {
			long bytes = database.bytes();
			if (database.freeBytes() < 2 * bytes) {
				log.warn("News cleanup: not enough free space to compact the database of {} MB, its size stays.", mb(bytes));
			}
			else {
				database.compact();
			}
		}
		Result result = new Result(clock.instant(), deleted.texts(), deleted.articles(),
				Math.max(0, before - database.bytes()));
		database.saveCleanup(result);
		log.info("News cleanup: {} texts and {} items deleted, {} MB freed, database now {} MB.", result.texts(),
				result.articles(), mb(result.freedBytes()), mb(database.bytes()));
		return result;
	}

	/** The time before which something is deleted; {@code null} if the option is off. */
	Instant before(Integer days) {
		return days == null ? null : clock.instant().minus(Duration.ofDays(days));
	}

	private static String mb(long bytes) {
		return String.format(Locale.ROOT, "%.1f", bytes / 1024.0 / 1024.0);
	}

}
