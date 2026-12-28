package de.clausfriedrich.virtualhousekeeper.news;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The rules of a {@code robots.txt} for the housekeeper (RFC 9309): those of the groups that name it, else those
 * for all ({@code *}). The longest matching rule counts, at equal length the allowing one.
 *
 * @param crawlDelay pause that the site asks for, {@code null} if none
 */
record RobotsRules(List<Rule> rules, Duration crawlDelay) {

	/** Name of the housekeeper in robots.txt, the first part of its User-Agent. */
	static final String AGENT = "virtual-housekeeper";

	static final RobotsRules ALLOW_ALL = new RobotsRules(List.of(), null);

	/** @param length of the path in the file: the longer, the more specific */
	record Rule(boolean allow, Pattern path, int length) {
	}

	static RobotsRules parse(String text) {
		List<Rule> own = new ArrayList<>();
		List<Rule> all = new ArrayList<>();
		Duration ownDelay = null;
		Duration allDelay = null;
		boolean named = false;
		boolean inOwn = false;
		boolean inAll = false;
		boolean agentsBefore = false;
		for (String raw : text.split("\\R")) {
			String line = raw.replaceFirst("#.*", "").replace("\uFEFF", "").strip();
			int colon = line.indexOf(':');
			if (colon < 0) {
				continue;
			}
			String key = line.substring(0, colon).strip().toLowerCase(Locale.ROOT);
			String value = line.substring(colon + 1).strip();
			switch (key) {
				case "user-agent" -> {
					if (!agentsBefore) {
						inOwn = false;
						inAll = false;
					}
					agentsBefore = true;
					inAll |= value.equals("*");
					boolean own1 = value.equalsIgnoreCase(AGENT)
							|| value.toLowerCase(Locale.ROOT).startsWith(AGENT + "/");
					inOwn |= own1;
					named |= own1;
				}
				case "allow", "disallow" -> {
					agentsBefore = false;
					if (!value.isEmpty()) {
						Rule rule = new Rule(key.equals("allow"), pattern(value), value.length());
						if (inOwn) {
							own.add(rule);
						}
						if (inAll) {
							all.add(rule);
						}
					}
				}
				case "crawl-delay" -> {
					agentsBefore = false;
					Duration delay = seconds(value);
					ownDelay = inOwn ? delay : ownDelay;
					allDelay = inAll ? delay : allDelay;
				}
				default -> {
					// e.g. Sitemap, belongs to no group
				}
			}
		}
		return named ? new RobotsRules(own, ownDelay) : new RobotsRules(all, allDelay);
	}

	boolean allows(URI uri) {
		String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
		if (uri.getRawQuery() != null) {
			path += "?" + uri.getRawQuery();
		}
		Rule best = null;
		for (Rule r : rules) {
			if (r.path().matcher(path).lookingAt()
					&& (best == null || r.length() > best.length() || r.length() == best.length() && r.allow())) {
				best = r;
			}
		}
		return best == null || best.allow();
	}

	/** {@code *} stands for any text, {@code $} at the end for the end of the address. */
	private static Pattern pattern(String path) {
		boolean end = path.endsWith("$");
		String p = end ? path.substring(0, path.length() - 1) : path;
		StringBuilder regex = new StringBuilder();
		for (String part : p.split("\\*+", -1)) {
			regex.append(regex.isEmpty() ? "" : ".*?").append(part.isEmpty() ? "(?:)" : Pattern.quote(part));
		}
		return Pattern.compile(regex + (end ? "$" : ""));
	}

	private static Duration seconds(String value) {
		try {
			return Duration.ofMillis((long) (Math.clamp(Double.parseDouble(value), 0, 3600) * 1000));
		}
		catch (NumberFormatException e) {
			return null;
		}
	}

}
