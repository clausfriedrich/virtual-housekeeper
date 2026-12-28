package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.news.NewsConfig;
import de.clausfriedrich.virtualhousekeeper.news.NewsFeed;
import de.clausfriedrich.virtualhousekeeper.news.NewsService;
import de.clausfriedrich.virtualhousekeeper.news.TextStatus;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /news}: the feeds of the newsreader with their state, the form for a new or changed feed, the interval, and
 * the cleanup of the database. Saved in {@code news.json}. The news themselves are not shown.
 */
class NewsServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(NewsServlet.class);

	static final String PATH = "/news";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	/** What the feed form shows; as typed, so that nothing is lost after an error. */
	private record Form(String originalUrl, String source, String section, String url, boolean active, boolean top) {
	}

	private final String serverName;

	private final transient Housekeeper housekeeper;

	NewsServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		NewsService news = housekeeper.news();
		String edit = request.getParameter("edit");
		NewsFeed feed = edit == null || news == null ? null : news.config().feed(edit);
		String ok = request.getParameter("saved") != null ? "Saved."
				: request.getParameter("deleted") != null ? "Deleted. Its items stay in the archive."
						: request.getParameter("fetching") != null ? "The feeds are fetched now, reload the page in a moment."
								: request.getParameter("cleaning") != null
										? "The cleanup runs, reload the page in a moment. A large database takes some minutes."
										: null;
		send(request, response, HttpServletResponse.SC_OK, ok, null, feed == null ? null
				: new Form(feed.url(), feed.source(), feed.section(), feed.url(), feed.active(), feed.top()));
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		NewsService news = housekeeper.news();
		if (news == null) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not available.", null);
			return;
		}
		String action = request.getParameter("action");
		String result = "saved";
		Form form = null;
		try {
			if ("fetch".equals(action)) {
				news.requestRun();
				result = "fetching";
			}
			else if ("settings".equals(action)) {
				NewsConfig c = news.config();
				news.save(new NewsConfig(integer(request.getParameter("intervalMinutes"), "The interval"),
						integer(request.getParameter("pauseSeconds"), "The pause"), c.cleanupTime(),
						c.deleteTextsAfterDays(), c.deleteAllAfterDays(), c.feeds()));
			}
			else if ("cleanupSettings".equals(action)) {
				NewsConfig c = news.config();
				news.save(new NewsConfig(c.intervalMinutes(), c.pauseSeconds(), time(request.getParameter("cleanupTime")),
						days(request, "deleteTexts"), days(request, "deleteAll"), c.feeds()));
			}
			else if ("cleanup".equals(action)) {
				news.requestCleanup();
				result = "cleaning";
			}
			else if ("delete".equals(action)) {
				news.save(with(news.config(), request.getParameter("url"), null));
				result = "deleted";
			}
			else {
				String original = blankToNull(request.getParameter("originalUrl"));
				form = new Form(original, request.getParameter("source"), request.getParameter("section"),
						request.getParameter("url"), request.getParameter("active") != null,
						request.getParameter("top") != null);
				news.save(with(news.config(), original,
						new NewsFeed(form.source(), form.section(), form.url(), form.active(), form.top())));
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage(), form);
			return;
		}
		log.info("News feeds: {} by '{}'", result, AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?" + result, HttpServletResponse.SC_SEE_OTHER);
	}

	/**
	 * The settings with one feed replaced, added or removed.
	 *
	 * @param original address of the feed to replace or remove, {@code null} to add one
	 * @param feed     the new feed, {@code null} to remove it
	 */
	private static NewsConfig with(NewsConfig config, String original, NewsFeed feed) {
		if (original != null && config.feed(original) == null) {
			throw new IllegalArgumentException("The feed does not exist any more.");
		}
		List<NewsFeed> feeds = new ArrayList<>();
		for (NewsFeed f : config.feeds()) {
			if (!f.url().equals(original)) {
				feeds.add(f);
			}
			else if (feed != null) {
				feeds.add(feed);
			}
		}
		if (original == null) {
			feeds.add(feed);
		}
		return config.withFeeds(feeds);
	}

	/** The days of a cleanup option, {@code null} if it is not ticked. */
	private static Integer days(HttpServletRequest request, String option) {
		return request.getParameter(option) == null ? null
				: integer(request.getParameter(option + "AfterDays"), "The number of days");
	}

	private static LocalTime time(String text) {
		try {
			return LocalTime.parse(text == null ? "" : text.strip());
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("The time must look like 03:00.");
		}
	}

	private static int integer(String text, String name) {
		try {
			return Integer.parseInt(text == null ? "" : text.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + " must be a whole number.");
		}
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			Form form) throws IOException {
		NewsService news = housekeeper.news();
		String body = news == null ? "<p class=\"muted\">Not available.</p>"
				: list(news) + form(form) + settings(news.config()) + texts(news) + cleanup(news);
		Html.send(response, status, serverName + " – News", """
				<h1>News</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String list(NewsService news) {
		StringBuilder html = new StringBuilder("<p class=\"muted\">RSS and Atom feeds, collected for the AI (MCP tools "
				+ "<code>search_news</code>, <code>get_news_article</code> and <code>list_news_feeds</code>). ")
			.append(news.size())
			.append(" item(s) in the archive, database ")
			.append(megabytes(news.databaseBytes()))
			.append(".</p>\n<form method=\"post\" action=\"")
			.append(PATH)
			.append("\"><input type=\"hidden\" name=\"action\" value=\"fetch\"><button type=\"submit\" "
					+ "class=\"secondary outline\" style=\"width:auto\">Fetch now</button></form>\n");
		if (news.config().feeds().isEmpty()) {
			return html.append("<p class=\"muted\">No feeds yet.</p>\n").toString();
		}
		html.append("<div class=\"scroll\"><table><tr><th>Source</th><th>Section</th><th>State</th><th>Last success</th>"
				+ "<th>Last error</th><th>Items</th><th></th></tr>");
		for (NewsService.FeedStatus s : news.feeds()) {
			NewsFeed f = s.feed();
			html.append("<tr><td>").append(Html.escape(f.source()))
				.append("</td><td><a href=\"").append(Html.escape(f.url())).append("\" rel=\"noreferrer\">")
				.append(Html.escape(f.section()))
				.append("</a>").append(f.top() ? " <small class=\"muted\">Top</small>" : "")
				.append("</td><td>").append(state(s))
				.append("</td><td>").append(time(s.lastSuccess()))
				.append("</td><td>").append(s.lastError() == null ? ""
						: time(s.lastErrorAt()) + "<br>" + Html.escape(s.lastError()))
				.append("</td><td>").append(s.items())
				.append("</td><td><a href=\"").append(PATH).append("?edit=")
				.append(URLEncoder.encode(f.url(), StandardCharsets.UTF_8))
				.append("#feed\">Edit</a> <form class=\"inline\" method=\"post\" action=\"").append(PATH)
				.append("\"><input type=\"hidden\" name=\"action\" value=\"delete\"><input type=\"hidden\" name=\"url\" value=\"")
				.append(Html.escape(f.url()))
				.append("\"><button type=\"submit\" class=\"secondary outline\" style=\"padding:.1rem .5rem;width:auto\">"
						+ "Delete</button></form></td></tr>");
		}
		return html.append("</table></div>\n").toString();
	}

	private String state(NewsService.FeedStatus s) {
		if (!s.feed().active()) {
			return Html.dot("off") + "off";
		}
		if (s.failing()) {
			return Html.dot("warn") + "not readable";
		}
		if (s.lastSuccess() == null) {
			return Html.dot("off") + "not fetched yet";
		}
		return Html.dot("ok") + "ok" + (s.possibleGap() == null ? ""
				: "<br><small class=\"muted\">items may be missing before " + time(s.possibleGap()) + "</small>");
	}

	private String time(Instant t) {
		return t == null ? "" : TIME.format(t.atZone(housekeeper.zone()));
	}

	private static String form(Form f) {
		boolean edit = f != null && f.originalUrl() != null;
		return """
				<h2 id="feed">%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="feed">
				<input type="hidden" name="originalUrl" value="%s">
				<div class="row">
				<label>Source<input name="source" value="%s" maxlength="60" placeholder="Tagesschau" required></label>
				<label>Section<input name="section" value="%s" maxlength="60" placeholder="Ausland" required></label>
				</div>
				<label>Address<input name="url" type="url" value="%s" placeholder="https://" required></label>
				<label class="check"><input type="checkbox" name="active" value="true"%s> Active: fetch this feed</label>
				<label class="check"><input type="checkbox" name="top" value="true"%s> Top feed: its items are top news</label>
				<p class="muted">An item that appears in several feeds of the same source is stored once. Feeds that \
				need a login are not supported.</p>
				<button type="submit">%s</button>%s
				</form>""".formatted(edit ? "Edit feed" : "New feed", PATH, Html.escape(edit ? f.originalUrl() : ""),
				Html.escape(f == null ? "" : f.source()), Html.escape(f == null ? "" : f.section()),
				Html.escape(f == null ? "" : f.url()), Html.checked(f == null || f.active()),
				Html.checked(f != null && f.top()), edit ? "Save" : "Add",
				edit ? " <a href=\"" + PATH + "\">Cancel</a>" : "");
	}

	private static String settings(NewsConfig c) {
		return """
				<h2>Fetching</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="settings">
				<div class="row">
				<label>Fetch the feeds every … minutes<input name="intervalMinutes" value="%d" inputmode="numeric" required></label>
				<label>Pause between two articles of a source, in seconds<input name="pauseSeconds" value="%d" inputmode="numeric" required></label>
				</div>
				<p class="muted">Feeds hold only their newest items. If a feed says that items may be missing, a shorter \
				interval helps.</p>
				<button type="submit">Save</button>
				</form>
				""".formatted(PATH, c.intervalMinutes(), c.pauseSeconds());
	}

	private static String texts(NewsService news) {
		Map<String, Map<TextStatus, Long>> counts = news.textCounts();
		if (counts.isEmpty()) {
			return "";
		}
		StringBuilder html = new StringBuilder("<h2>Article texts</h2>\n<div class=\"scroll\"><table><tr><th>Source</th>"
				+ "<th>Complete</th><th>Paywall</th><th>Not allowed</th><th>Error</th><th>Pending</th><th>Deleted</th></tr>");
		counts.forEach((source, c) -> {
			html.append("<tr><td>").append(Html.escape(source)).append("</td>");
			for (TextStatus s : List.of(TextStatus.COMPLETE, TextStatus.PAYWALL, TextStatus.NOT_ALLOWED, TextStatus.ERROR,
					TextStatus.PENDING, TextStatus.DELETED)) {
				html.append("<td>").append(c.getOrDefault(s, 0L)).append("</td>");
			}
			html.append("</tr>");
		});
		return html.append("</table></div>\n<p class=\"muted\">Paywall: only the beginning is stored. Not allowed: the "
				+ "robots.txt of the site does not permit fetching the page.</p>\n").toString();
	}

	private String cleanup(NewsService news) {
		NewsConfig c = news.config();
		NewsService.CleanupPreview p = news.cleanupPreview();
		NewsService.CleanupResult last = news.lastCleanup();
		String run = news.cleaning() ? "<p>The cleanup is running.</p>" : """
				<p>With the saved settings a cleanup would now delete <strong>%d text(s)</strong> and <strong>%d \
				item(s)</strong>.</p>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="cleanup">
				<button type="submit" class="secondary">Clean up now</button>
				</form>""".formatted(p.texts(), p.items(), PATH);
		return """
				<h2 id="cleanup">Clean up the database</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="cleanupSettings">
				<div class="row">
				<label class="check"><input type="checkbox" name="deleteTexts" value="true"%s> Delete all article texts after</label>
				<label>Days<input name="deleteTextsAfterDays" value="%s" inputmode="numeric"></label>
				</div>
				<div class="row">
				<label class="check"><input type="checkbox" name="deleteAll" value="true"%s> Delete everything after</label>
				<label>Days<input name="deleteAllAfterDays" value="%s" inputmode="numeric"></label>
				</div>
				<label>Every night at<input name="cleanupTime" type="time" value="%s" required></label>
				<p class="muted">The time of publication counts, without one the time of the first fetch. If only the text is \
				deleted, title, summary and link stay.</p>
				<button type="submit">Save</button>
				</form>
				%s
				<p class="muted">%s</p>""".formatted(PATH, Html.checked(c.deleteTextsAfterDays() != null),
				c.deleteTextsAfterDays() == null ? "" : c.deleteTextsAfterDays().toString(),
				Html.checked(c.deleteAllAfterDays() != null),
				c.deleteAllAfterDays() == null ? "" : c.deleteAllAfterDays().toString(), c.cleanupTime(), run,
				last == null ? "No cleanup yet."
						: "Last cleanup " + time(last.at()) + ": " + last.texts() + " text(s) and " + last.items()
								+ " item(s) deleted, " + megabytes(last.freedBytes()) + " freed.");
	}

	private static String megabytes(long bytes) {
		return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

}
