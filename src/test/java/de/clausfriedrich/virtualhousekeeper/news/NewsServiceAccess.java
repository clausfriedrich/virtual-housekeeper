package de.clausfriedrich.virtualhousekeeper.news;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

/** Gives the tests of other packages a newsreader that has read one feed and its articles without network. */
public final class NewsServiceAccess {

	private NewsServiceAccess() {
	}

	public static NewsService withFeed(Path dataDir, NewsFeed feed, String xml, Clock clock, ZoneId zone) {
		new NewsConfig(30, 5, LocalTime.of(3, 0), null, 365, List.of(feed)).save(dataDir);
		byte[] article = ("<article><p>Der Artikeltext" + " mit vielen Worten".repeat(10) + "</p></article>").getBytes();
		NewsService news = new NewsService(dataDir,
				(url, etag, modified) -> new FeedClient.Response(xml.getBytes(StandardCharsets.UTF_8), null, null),
				uri -> uri.getPath().equals("/robots.txt") ? new FeedClient.Page(404, new byte[0], null, null, null)
						: new FeedClient.Page(200, article, null, null, null),
				clock, zone);
		news.run();
		// A fetcher of its own without pauses
		NewsDatabase database = new NewsDatabase(dataDir, zone);
		NewsDatabase.Job job;
		while ((job = database.nextJob(clock.instant(), List.of())) != null) {
			ArticleExtractor.Article a = ArticleExtractor.extract(article, null, job.link());
			database.saveText(job.id(), a.status(), a.text(), a.modified());
		}
		database.close();
		return news;
	}

}
