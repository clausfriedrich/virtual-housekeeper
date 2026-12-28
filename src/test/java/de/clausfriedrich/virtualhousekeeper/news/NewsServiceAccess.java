package de.clausfriedrich.virtualhousekeeper.news;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;

/** Gives the tests of other packages a newsreader that has read one feed without network. */
public final class NewsServiceAccess {

	private NewsServiceAccess() {
	}

	public static NewsService withFeed(Path dataDir, NewsFeed feed, String xml, Clock clock, ZoneId zone) {
		new NewsConfig(30, 7, List.of(feed)).save(dataDir);
		NewsService news = new NewsService(dataDir,
				(url, etag, modified) -> new FeedClient.Response(xml.getBytes(StandardCharsets.UTF_8), null, null), clock,
				zone);
		news.run();
		return news;
	}

}
