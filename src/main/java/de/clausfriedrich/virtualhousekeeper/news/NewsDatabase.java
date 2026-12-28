package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;

/**
 * The news archive in SQLite ({@code news/news.db}) with full-text search (FTS5) over title, summary and
 * article text. An item is unique by source and guid. The triggers of the schema keep the search index in
 * step.
 * <p>
 * One connection writes and another one reads, so that a search does not wait for the cleanup (WAL
 * mode). All methods may be called from any thread. A database error becomes an
 * {@link IllegalStateException}.
 */
final class NewsDatabase implements AutoCloseable {

	static final String DIRECTORY = "news";

	static final String FILE = "news.db";

	/**
	 * The steps from an empty database to the current schema. The number of steps done is the schema
	 * version ({@code user_version}). Never change a released step, add a new one.
	 */
	private static final List<List<String>> SCHEMA = List.of(List.of("""
			CREATE TABLE article (
			  id INTEGER PRIMARY KEY AUTOINCREMENT,
			  source TEXT NOT NULL,
			  guid TEXT NOT NULL,
			  title TEXT,
			  link TEXT,
			  summary TEXT,
			  body TEXT,
			  text_status TEXT NOT NULL,
			  text_error TEXT,
			  attempts INTEGER NOT NULL DEFAULT 0,
			  next_attempt INTEGER,             -- seconds since 1970; NULL: nothing to fetch
			  top INTEGER NOT NULL DEFAULT 0,
			  published TEXT,                   -- times with offset
			  modified TEXT,
			  fetched TEXT NOT NULL,
			  time INTEGER NOT NULL,            -- published, else fetched, in seconds since 1970
			  UNIQUE (source, guid)
			)""", "CREATE INDEX article_time ON article (time)",
			"CREATE INDEX article_fetch ON article (source, time) WHERE next_attempt IS NOT NULL", """
			CREATE TABLE article_feed (
			  article_id INTEGER NOT NULL REFERENCES article (id) ON DELETE CASCADE,
			  section TEXT NOT NULL,
			  fingerprint TEXT NOT NULL,        -- of what this feed delivered last
			  PRIMARY KEY (article_id, section)
			) WITHOUT ROWID""", """
			CREATE VIRTUAL TABLE article_fts USING fts5 (title, summary, body,
			  content='article', content_rowid='id', tokenize='unicode61 remove_diacritics 2')""", """
			CREATE TRIGGER article_ai AFTER INSERT ON article BEGIN
			  INSERT INTO article_fts (rowid, title, summary, body)
			  VALUES (new.id, new.title, new.summary, new.body);
			END""", """
			CREATE TRIGGER article_ad AFTER DELETE ON article BEGIN
			  INSERT INTO article_fts (article_fts, rowid, title, summary, body)
			  VALUES ('delete', old.id, old.title, old.summary, old.body);
			END""", """
			CREATE TRIGGER article_au AFTER UPDATE OF title, summary, body ON article BEGIN
			  INSERT INTO article_fts (article_fts, rowid, title, summary, body)
			  VALUES ('delete', old.id, old.title, old.summary, old.body);
			  INSERT INTO article_fts (rowid, title, summary, body)
			  VALUES (new.id, new.title, new.summary, new.body);
			END""", """
			CREATE TABLE feed_state (
			  url TEXT PRIMARY KEY,
			  etag TEXT,
			  last_modified TEXT,
			  last_success INTEGER,
			  last_error TEXT,
			  last_error_at INTEGER,
			  failing INTEGER NOT NULL DEFAULT 0,
			  possible_gap INTEGER
			) WITHOUT ROWID""", """
			CREATE TABLE feed_undated (         -- first fetch of delivered items without a time
			  url TEXT NOT NULL,
			  guid TEXT NOT NULL,
			  first_fetched INTEGER NOT NULL,
			  PRIMARY KEY (url, guid)
			) WITHOUT ROWID""", """
			CREATE TABLE cleanup (              -- one row per cleanup
			  at INTEGER PRIMARY KEY,
			  texts INTEGER NOT NULL,
			  articles INTEGER NOT NULL,
			  freed_bytes INTEGER NOT NULL
			)"""));

	private static final Pattern TERM = Pattern.compile("\"([^\"]*)\"?|(\\S+)");

	/** What happened to a delivered item. */
	enum Result {

		NEW, UPDATED, KNOWN

	}

	/** What to search for; {@code null} means any. {@code to} is exclusive. */
	record Query(Instant from, Instant to, String source, String section, boolean topOnly, String text) {
	}

	/** Items found: the newest ones up to the limit, and how many match in all. */
	record Found(long total, List<NewsItem> items) {
	}

	/** An article page to fetch. */
	record Job(long id, String source, String link, int attempts) {
	}

	/**
	 * State of a feed.
	 *
	 * @param undated first fetch of the items without a time, as long as the feed delivers them; without
	 *                it they would come back as new after their deletion
	 */
	record FeedState(String etag, String lastModified, Instant lastSuccess, String lastError, Instant lastErrorAt,
			boolean failing, Instant possibleGap, Map<String, Instant> undated) {

		static final FeedState NONE = new FeedState(null, null, null, null, null, false, null, Map.of());

		/** The next request asks for the whole feed. */
		FeedState unconditional() {
			return new FeedState(null, null, lastSuccess, lastError, lastErrorAt, failing, possibleGap, undated);
		}

	}

	/** Number of texts and whole items that a cleanup deletes. */
	record Affected(long texts, long articles) {
	}

	@FunctionalInterface
	private interface Work<T> {

		T run() throws SQLException;

	}

	private final Path file;

	private final ZoneId zone;

	private final Connection writer;

	private final Connection reader;

	/** Opens the database, creates it if needed and brings its schema up to date. */
	NewsDatabase(Path dataDir, ZoneId zone) {
		this.file = dataDir.resolve(DIRECTORY).resolve(FILE);
		this.zone = zone;
		try {
			Files.createDirectories(file.getParent());
			this.writer = connect();
			try {
				migrate();
				this.reader = connect();
			}
			catch (SQLException | RuntimeException e) {
				writer.close();
				throw e;
			}
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot create " + file.getParent() + ": " + e.getMessage(), e);
		}
		catch (SQLException e) {
			throw new IllegalStateException("Cannot open " + file + ": " + e.getMessage(), e);
		}
	}

	private Connection connect() throws SQLException {
		SQLiteConfig config = new SQLiteConfig();
		config.setJournalMode(SQLiteConfig.JournalMode.WAL);
		config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
		config.enforceForeignKeys(true);
		config.setBusyTimeout(30_000);
		return config.createConnection("jdbc:sqlite:" + file);
	}

	private void migrate() throws SQLException {
		int version;
		try (Statement s = writer.createStatement(); ResultSet r = s.executeQuery("PRAGMA user_version")) {
			version = r.getInt(1);
		}
		if (version > SCHEMA.size()) {
			throw new IllegalStateException(file + " has schema version " + version
					+ ", this version of the housekeeper only knows " + SCHEMA.size() + ".");
		}
		for (int v = version; v < SCHEMA.size(); v++) {
			List<String> step = SCHEMA.get(v);
			int next = v + 1;
			transaction(() -> {
				try (Statement s = writer.createStatement()) {
					for (String sql : step) {
						s.execute(sql);
					}
					s.execute("PRAGMA user_version = " + next);
				}
				return null;
			});
		}
	}

	int schemaVersion() {
		return read(() -> {
			try (Statement s = reader.createStatement(); ResultSet r = s.executeQuery("PRAGMA user_version")) {
				return r.getInt(1);
			}
		});
	}

	// ---------------------------------------------------------------------------------- items

	/**
	 * Adds delivered items of a feed in one transaction.
	 *
	 * @param firstFetched  when the item was fetched first, per entry
	 * @param noTextBefore  items older than this get no text, {@code null} for no limit
	 * @return what happened to each entry
	 */
	List<Result> add(NewsFeed feed, List<FeedParser.Entry> entries, List<Instant> firstFetched, Instant now,
			Instant noTextBefore) {
		return write(() -> transaction(() -> {
			List<Result> results = new ArrayList<>();
			for (int i = 0; i < entries.size(); i++) {
				results.add(add(feed, entries.get(i), firstFetched.get(i), now, noTextBefore));
			}
			return results;
		}));
	}

	private Result add(NewsFeed feed, FeedParser.Entry e, Instant fetched, Instant now, Instant noTextBefore)
			throws SQLException {
		String fingerprint = fingerprint(e);
		Instant time = e.published() == null ? fetched : e.published();
		boolean wantsText = e.link() != null && (noTextBefore == null || !time.isBefore(noTextBefore));
		Long id = number("SELECT id FROM article WHERE source = ? AND guid = ?", feed.source(), e.id());
		if (id == null) {
			TextStatus status = e.link() == null ? TextStatus.ERROR : wantsText ? TextStatus.PENDING : TextStatus.DELETED;
			update("""
					INSERT INTO article (source, guid, title, link, summary, text_status, text_error, next_attempt, top,
					  published, modified, fetched, time) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", feed.source(),
					e.id(), e.title(), e.link(), e.summary(), status.id(), e.link() == null ? "no link" : null,
					wantsText ? now.getEpochSecond() : null, feed.top() ? 1 : 0, local(e.published()), local(e.modified()),
					local(fetched), time.getEpochSecond());
			id = number("SELECT id FROM article WHERE source = ? AND guid = ?", feed.source(), e.id());
			section(id, feed, fingerprint);
			return Result.NEW;
		}
		if (feed.top()) {
			update("UPDATE article SET top = 1 WHERE id = ? AND top = 0", id);
		}
		// Compared with what the same feed delivered before: two feeds of a source may word an item
		// differently for good, which is no change.
		String before = text("SELECT fingerprint FROM article_feed WHERE article_id = ? AND section = ?", id,
				feed.section());
		if (before == null || before.equals(fingerprint)) {
			if (before == null) {
				section(id, feed, fingerprint);
			}
			return Result.KNOWN;
		}
		section(id, feed, fingerprint);
		if (number("""
				SELECT 1 FROM article WHERE id = ? AND title IS ? AND summary IS ? AND link IS ?
				  AND (? IS NULL OR published IS ?) AND (? IS NULL OR modified >= ?)""", id, e.title(), e.summary(), e.link(),
				local(e.published()), local(e.published()), local(e.modified()), local(e.modified())) != null) {
			return Result.KNOWN; // another feed brought the same change already
		}
		update("""
				UPDATE article SET title = ?, summary = ?, link = coalesce(?, link), published = coalesce(?, published),
				  modified = ?, time = coalesce(?, time) WHERE id = ?""", e.title(), e.summary(), e.link(),
				local(e.published()), local(e.modified() == null ? now : e.modified()),
				e.published() == null ? null : e.published().getEpochSecond(), id);
		if (wantsText) {
			update("UPDATE article SET next_attempt = ?, attempts = 0 WHERE id = ?", now.getEpochSecond(), id);
		}
		return Result.UPDATED;
	}

	private void section(long id, NewsFeed feed, String fingerprint) throws SQLException {
		update("INSERT OR REPLACE INTO article_feed (article_id, section, fingerprint) VALUES (?, ?, ?)", id,
				feed.section(), fingerprint);
	}

	private static String fingerprint(FeedParser.Entry e) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256")
				.digest((e.title() + "\n" + e.summary() + "\n" + e.published() + "\n" + e.modified())
					.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash, 0, 12);
		}
		catch (NoSuchAlgorithmException x) {
			throw new IllegalStateException(x); // every Java has SHA-256
		}
	}

	/** Matching items without their text, newest first. */
	Found find(Query q, int limit) {
		StringBuilder where = new StringBuilder(" WHERE 1 = 1");
		List<Object> values = new ArrayList<>();
		if (q.from() != null) {
			where.append(" AND a.time >= ?");
			values.add(q.from().getEpochSecond());
		}
		if (q.to() != null) {
			where.append(" AND a.time < ?");
			values.add(q.to().getEpochSecond());
		}
		if (q.source() != null) {
			where.append(" AND a.source = ? COLLATE NOCASE");
			values.add(q.source());
		}
		if (q.section() != null) {
			where.append(" AND EXISTS (SELECT 1 FROM article_feed f WHERE f.article_id = a.id AND f.section = ? COLLATE NOCASE)");
			values.add(q.section());
		}
		if (q.topOnly()) {
			where.append(" AND a.top = 1");
		}
		if (q.text() != null) {
			where.append(" AND a.id IN (SELECT rowid FROM article_fts WHERE article_fts MATCH ?)");
			values.add(match(q.text()));
		}
		return read(() -> {
			long total;
			try (PreparedStatement s = prepare(reader, "SELECT count(*) FROM article a" + where, values);
					ResultSet r = s.executeQuery()) {
				total = r.getLong(1);
			}
			List<Object> limited = new ArrayList<>(values);
			limited.add(limit);
			return new Found(total, items(" FROM article a" + where + " ORDER BY a.time DESC, a.id DESC LIMIT ?", false,
					limited));
		});
	}

	/** An item with its text, {@code null} if there is none with this number. */
	NewsItem get(long id) {
		return read(() -> {
			List<NewsItem> items = items(" FROM article a WHERE a.id = ?", true, List.of(id));
			return items.isEmpty() ? null : items.getFirst();
		});
	}

	private List<NewsItem> items(String from, boolean withText, List<Object> values) throws SQLException {
		List<NewsItem> items = new ArrayList<>();
		try (PreparedStatement s = prepare(reader, "SELECT a.id, a.source, a.guid, a.title, a.link, a.summary, "
				+ (withText ? "a.body" : "NULL") + " AS body, a.text_status, a.text_error, a.top, a.published, a.modified, "
				+ "a.fetched, (SELECT group_concat(f.section, char(10)) FROM article_feed f WHERE f.article_id = a.id) "
				+ "AS sections" + from, values); ResultSet r = s.executeQuery()) {
			while (r.next()) {
				String sections = r.getString("sections");
				items.add(new NewsItem(r.getLong("id"), r.getString("source"),
						sections == null ? List.of() : List.of(sections.split("\n")), r.getString("guid"),
						r.getString("title"), r.getString("link"), r.getString("summary"), r.getString("body"),
						TextStatus.of(r.getString("text_status")), r.getString("text_error"), r.getInt("top") == 1,
						time(r.getString("published")), time(r.getString("modified")), time(r.getString("fetched"))));
			}
		}
		return items;
	}

	/**
	 * Turns what a person types into an FTS5 query: all words must occur, each also as the beginning of a
	 * longer word; "words in quotes" must stand together; OR separates alternatives.
	 *
	 * @throws IllegalArgumentException if no word is left
	 */
	static String match(String text) {
		List<String> alternatives = new ArrayList<>();
		List<String> words = new ArrayList<>();
		Matcher m = TERM.matcher(text);
		while (m.find()) {
			String word = m.group(2);
			if ("OR".equals(word)) {
				if (!words.isEmpty()) {
					alternatives.add("(" + String.join(" AND ", words) + ")");
					words.clear();
				}
				continue;
			}
			String term = (word == null ? m.group(1) : word).replace("\"", " ").strip();
			if (term.codePoints().anyMatch(Character::isLetterOrDigit)) {
				words.add("\"" + term + "\"" + (word == null ? "" : "*"));
			}
		}
		if (!words.isEmpty()) {
			alternatives.add("(" + String.join(" AND ", words) + ")");
		}
		if (alternatives.isEmpty()) {
			throw new IllegalArgumentException("The search text contains no word.");
		}
		return String.join(" OR ", alternatives);
	}

	// ---------------------------------------------------------------------------------- article texts

	/** The next article page of each source that is due, the newest item first; without the given sources. */
	Job nextJob(Instant now, Collection<String> except) {
		return write(() -> {
			String marks = String.join(", ", except.stream().map(s -> "?").toList());
			List<Object> values = new ArrayList<>();
			values.add(now.getEpochSecond());
			values.addAll(except);
			try (PreparedStatement s = prepare(writer, "SELECT id, source, link, attempts FROM article "
					+ "WHERE next_attempt IS NOT NULL AND next_attempt <= ? AND source NOT IN (" + marks
					+ ") ORDER BY time DESC LIMIT 1", values); ResultSet r = s.executeQuery()) {
				return r.next() ? new Job(r.getLong(1), r.getString(2), r.getString(3), r.getInt(4)) : null;
			}
		});
	}

	/**
	 * Stores the text of an article. A full text stored earlier is not replaced by the beginning of one.
	 *
	 * @param modified time of the last change named by the page, {@code null} if none
	 */
	void saveText(long id, TextStatus status, String text, Instant modified) {
		write(() -> transaction(() -> {
			update("UPDATE article SET next_attempt = NULL, attempts = 0, text_error = NULL, "
					+ "modified = coalesce(?, modified) WHERE id = ?", local(modified), id);
			update("UPDATE article SET text_status = ?, body = ? WHERE id = ? AND NOT (? <> 'complete' AND body IS NOT NULL "
					+ "AND text_status = 'complete')", status.id(), text, id, status.id());
			return null;
		}));
	}

	/**
	 * Notes that a page could not be fetched. A text stored earlier stays, with its status.
	 *
	 * @param status {@link TextStatus#ERROR}, or {@link TextStatus#NOT_ALLOWED}
	 * @param retry  when to try again, {@code null} for never
	 */
	void saveFailure(long id, TextStatus status, String error, Instant retry) {
		write(() -> update("UPDATE article SET attempts = attempts + 1, next_attempt = ?, text_error = ?, "
				+ "text_status = CASE WHEN body IS NULL THEN ? ELSE text_status END WHERE id = ?",
				retry == null ? null : retry.getEpochSecond(), error, status.id(), id));
	}

	/** Number of items per source and text status. */
	Map<String, Map<TextStatus, Long>> textCounts() {
		return read(() -> {
			Map<String, Map<TextStatus, Long>> counts = new TreeMap<>();
			try (Statement s = reader.createStatement();
					ResultSet r = s.executeQuery("SELECT source, text_status, count(*) FROM article GROUP BY 1, 2")) {
				while (r.next()) {
					counts.computeIfAbsent(r.getString(1), k -> new EnumMap<>(TextStatus.class))
						.put(TextStatus.of(r.getString(2)), r.getLong(3));
				}
			}
			return counts;
		});
	}

	/** Number of items per feed; the key is source, line break, section. */
	Map<String, Long> feedCounts() {
		return read(() -> {
			Map<String, Long> counts = new HashMap<>();
			try (Statement s = reader.createStatement(); ResultSet r = s.executeQuery("SELECT a.source, f.section, count(*) "
					+ "FROM article_feed f JOIN article a ON a.id = f.article_id GROUP BY 1, 2")) {
				while (r.next()) {
					counts.put(r.getString(1) + "\n" + r.getString(2), r.getLong(3));
				}
			}
			return counts;
		});
	}

	long size() {
		return read(() -> {
			try (Statement s = reader.createStatement(); ResultSet r = s.executeQuery("SELECT count(*) FROM article")) {
				return r.getLong(1);
			}
		});
	}

	// ---------------------------------------------------------------------------------- feeds

	Map<String, FeedState> feedStates() {
		return write(() -> {
			Map<String, Map<String, Instant>> undated = new HashMap<>();
			Map<String, FeedState> states = new HashMap<>();
			try (Statement s = writer.createStatement()) {
				try (ResultSet r = s.executeQuery("SELECT url, guid, first_fetched FROM feed_undated")) {
					while (r.next()) {
						undated.computeIfAbsent(r.getString(1), k -> new HashMap<>())
							.put(r.getString(2), Instant.ofEpochSecond(r.getLong(3)));
					}
				}
				try (ResultSet r = s.executeQuery("SELECT * FROM feed_state")) {
					while (r.next()) {
						String url = r.getString("url");
						states.put(url, new FeedState(r.getString("etag"), r.getString("last_modified"),
								instant(r, "last_success"), r.getString("last_error"), instant(r, "last_error_at"),
								r.getInt("failing") == 1, instant(r, "possible_gap"), undated.getOrDefault(url, Map.of())));
					}
				}
			}
			return states;
		});
	}

	/** Replaces the state of all feeds. */
	void saveFeedStates(Map<String, FeedState> states) {
		write(() -> transaction(() -> {
			update("DELETE FROM feed_state");
			update("DELETE FROM feed_undated");
			for (Map.Entry<String, FeedState> e : states.entrySet()) {
				FeedState s = e.getValue();
				update("INSERT INTO feed_state VALUES (?, ?, ?, ?, ?, ?, ?, ?)", e.getKey(), s.etag(), s.lastModified(),
						seconds(s.lastSuccess()), s.lastError(), seconds(s.lastErrorAt()), s.failing() ? 1 : 0,
						seconds(s.possibleGap()));
				for (Map.Entry<String, Instant> u : s.undated().entrySet()) {
					update("INSERT INTO feed_undated VALUES (?, ?, ?)", e.getKey(), u.getKey(), seconds(u.getValue()));
				}
			}
			return null;
		}));
	}

	// ---------------------------------------------------------------------------------- cleanup

	/**
	 * What {@link #delete} would delete.
	 *
	 * @param textsBefore {@code null}: keep the texts
	 * @param allBefore   {@code null}: keep the items
	 */
	Affected affected(Instant textsBefore, Instant allBefore) {
		return read(() -> {
			try (PreparedStatement s = prepare(reader, """
					SELECT count(CASE WHEN time >= ?1 AND body IS NOT NULL AND time < ?2 THEN 1 END),
					  count(CASE WHEN time < ?1 THEN 1 END) FROM article WHERE time < max(?1, ?2)""",
					List.of(limit(allBefore), limit(textsBefore))); ResultSet r = s.executeQuery()) {
				return new Affected(r.getLong(1), r.getLong(2));
			}
		});
	}

	/** Deletes whole items, then the texts of the remaining ones; the search index follows. */
	Affected delete(Instant textsBefore, Instant allBefore) {
		return write(() -> transaction(() -> {
			int articles = update("DELETE FROM article WHERE time < ?", limit(allBefore));
			int texts = update("UPDATE article SET body = NULL, text_status = 'deleted', next_attempt = NULL "
					+ "WHERE time < ? AND body IS NOT NULL", limit(textsBefore));
			// Nor should a text come that would have to be deleted again
			update("UPDATE article SET text_status = 'deleted', next_attempt = NULL WHERE time < ? AND next_attempt IS NOT NULL",
					limit(textsBefore));
			return new Affected(texts, articles);
		}));
	}

	/** Gives the space of deleted content back to the file system. Needs a temporary copy of the database. */
	void compact() {
		write(() -> {
			// A statement of its own: VACUUM refuses to run while the one before is still open
			update("INSERT INTO article_fts (article_fts) VALUES ('optimize')");
			try (Statement s = writer.createStatement()) {
				s.execute("VACUUM");
				s.execute("PRAGMA wal_checkpoint(TRUNCATE)");
			}
			return null;
		});
	}

	void saveCleanup(NewsCleanup.Result result) {
		write(() -> update("INSERT OR REPLACE INTO cleanup VALUES (?, ?, ?, ?)", result.at().getEpochSecond(),
				result.texts(), result.articles(), result.freedBytes()));
	}

	/** {@code null} if there was none yet. */
	NewsCleanup.Result lastCleanup() {
		return read(() -> {
			try (Statement s = reader.createStatement();
					ResultSet r = s.executeQuery("SELECT at, texts, articles, freed_bytes FROM cleanup ORDER BY at DESC LIMIT 1")) {
				return r.next() ? new NewsCleanup.Result(Instant.ofEpochSecond(r.getLong(1)), r.getLong(2), r.getLong(3),
						r.getLong(4)) : null;
			}
		});
	}

	/** Size of the database files in bytes. */
	long bytes() {
		return length(file) + length(file.resolveSibling(FILE + "-wal"));
	}

	/** Free space of the file system in bytes. */
	long freeBytes() {
		return file.toFile().getUsableSpace();
	}

	private static long length(Path path) {
		return path.toFile().length(); // 0 if it does not exist
	}

	@Override
	public void close() {
		try {
			// A running cleanup would hold up the shutdown; SQLite undoes its unfinished part
			writer.unwrap(SQLiteConnection.class).getDatabase().interrupt();
		}
		catch (SQLException e) {
			// then closing waits
		}
		for (Connection c : List.of(reader, writer)) {
			synchronized (c) {
				try {
					c.close();
				}
				catch (SQLException e) {
					// SQLite recovers by itself at the next start
				}
			}
		}
	}

	// ---------------------------------------------------------------------------------- helpers

	private <T> T write(Work<T> work) {
		return locked(writer, work);
	}

	private <T> T read(Work<T> work) {
		return locked(reader, work);
	}

	private static <T> T locked(Connection connection, Work<T> work) {
		synchronized (connection) {
			try {
				return work.run();
			}
			catch (SQLException e) {
				throw new IllegalStateException("News database: " + e.getMessage(), e);
			}
		}
	}

	private <T> T transaction(Work<T> work) throws SQLException {
		writer.setAutoCommit(false);
		try {
			T result = work.run();
			writer.commit();
			return result;
		}
		catch (SQLException | RuntimeException e) {
			writer.rollback();
			throw e;
		}
		finally {
			writer.setAutoCommit(true);
		}
	}

	private int update(String sql, Object... values) throws SQLException {
		try (PreparedStatement s = prepare(writer, sql, Arrays.asList(values))) {
			return s.executeUpdate();
		}
	}

	private Long number(String sql, Object... values) throws SQLException {
		try (PreparedStatement s = prepare(writer, sql, Arrays.asList(values)); ResultSet r = s.executeQuery()) {
			return r.next() ? r.getLong(1) : null;
		}
	}

	private String text(String sql, Object... values) throws SQLException {
		try (PreparedStatement s = prepare(writer, sql, Arrays.asList(values)); ResultSet r = s.executeQuery()) {
			return r.next() ? r.getString(1) : null;
		}
	}

	private static PreparedStatement prepare(Connection c, String sql, List<?> values) throws SQLException {
		PreparedStatement s = c.prepareStatement(sql);
		for (int i = 0; i < values.size(); i++) {
			s.setObject(i + 1, values.get(i));
		}
		return s;
	}

	private static Instant instant(ResultSet r, String column) throws SQLException {
		long seconds = r.getLong(column);
		return r.wasNull() ? null : Instant.ofEpochSecond(seconds);
	}

	private static Long seconds(Instant t) {
		return t == null ? null : t.getEpochSecond();
	}

	private static long limit(Instant t) {
		return t == null ? Long.MIN_VALUE : t.getEpochSecond();
	}

	private String local(Instant t) {
		return t == null ? null : t.atZone(zone).toOffsetDateTime().toString();
	}

	private static OffsetDateTime time(String text) {
		return text == null ? null : OffsetDateTime.parse(text);
	}

}
