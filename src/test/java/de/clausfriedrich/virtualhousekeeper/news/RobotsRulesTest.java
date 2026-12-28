package de.clausfriedrich.virtualhousekeeper.news;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Duration;

import org.junit.jupiter.api.Test;

class RobotsRulesTest {

	private static boolean allows(String robots, String path) {
		return RobotsRules.parse(robots).allows(URI.create("https://a.example" + path));
	}

	@Test
	void takesTheRulesForAll() {
		String robots = """
				# comment
				Sitemap: https://a.example/sitemap

				User-agent: Feedly
				User-agent: bingbot
				Allow: /

				User-agent: *
				Disallow: /suche/   # comment
				Allow: /suche/hilfe
				Disallow: /*.pdf$
				Disallow:
				Crawl-delay: 3
				""";
		assertTrue(allows(robots, "/artikel"));
		assertFalse(allows(robots, "/suche/?q=x"));
		assertTrue(allows(robots, "/suche/hilfe"), "the longer rule counts");
		assertFalse(allows(robots, "/a/b.pdf"));
		assertTrue(allows(robots, "/a/b.pdf?x"));
		assertEquals(Duration.ofSeconds(3), RobotsRules.parse(robots).crawlDelay());
	}

	@Test
	void onlyListedProgramsAllowed() {
		String robots = "User-agent: Feedly\nAllow: /\n\nUser-agent: *\nDisallow: /\nAllow: /llms.txt\n";
		assertFalse(allows(robots, "/politik/artikel"));
		assertTrue(allows(robots, "/llms.txt"));
	}

	@Test
	void ownRulesReplaceThoseForAll() {
		assertTrue(allows("User-agent: *\nDisallow: /\nUser-Agent: Virtual-Housekeeper\nDisallow: /x\n", "/artikel"));
		assertFalse(allows("User-agent: virtual-housekeeper\nDisallow: /\nUser-agent: *\nAllow: /\n", "/artikel"));
	}

	@Test
	void withoutRulesEverythingIsAllowed() {
		assertTrue(allows("", "/artikel"));
		assertTrue(allows("<html>no robots</html>", ""));
	}

}
