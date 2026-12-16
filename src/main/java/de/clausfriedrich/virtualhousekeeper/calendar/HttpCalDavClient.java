package de.clausfriedrich.virtualhousekeeper.calendar;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * CalDAV (RFC 4791) over HTTPS with basic authentication, enough for iCloud: finds the calendar by
 * its display name (current-user-principal → calendar-home-set → calendars), reads entries with a
 * calendar-query REPORT and writes them with PUT and DELETE. The address of the calendar is found
 * once and found again after an error.
 */
public final class HttpCalDavClient implements ExtraCalendarClient {

	private static final Logger log = LoggerFactory.getLogger(HttpCalDavClient.class);

	static final String DAV = "DAV:";

	static final String CALDAV = "urn:ietf:params:xml:ns:caldav";

	private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

	/** One HTTP exchange; replaced in tests. */
	interface Http {

		record Response(int status, Map<String, String> headers, String body) {

			Optional<String> header(String name) {
				return headers.entrySet()
					.stream()
					.filter(e -> e.getKey().equalsIgnoreCase(name))
					.map(Map.Entry::getValue)
					.findFirst();
			}

		}

		Response send(String method, URI uri, Map<String, String> headers, String body);

	}

	private final CalendarConfig config;

	private final Http http;

	private final ZoneId zone;

	private final Clock clock;

	private URI calendar;

	public HttpCalDavClient(CalendarConfig config, ZoneId zone) {
		this(config, javaHttp(), zone, Clock.systemUTC());
	}

	HttpCalDavClient(CalendarConfig config, Http http, ZoneId zone, Clock clock) {
		this.config = config;
		this.http = http;
		this.zone = zone;
		this.clock = clock;
	}

	@Override
	public synchronized List<CalendarEntry> entries(Instant from, Instant to) {
		URI cal = calendar();
		String body = """
				<?xml version="1.0" encoding="utf-8"?>
				<c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
				<d:prop><d:getetag/><c:calendar-data><c:expand start="%1$s" end="%2$s"/></c:calendar-data></d:prop>
				<c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT">\
				<c:time-range start="%1$s" end="%2$s"/></c:comp-filter></c:comp-filter></c:filter>
				</c:calendar-query>""".formatted(utc(from), utc(to));
		Http.Response r = request("REPORT", cal, Map.of("Depth", "1"), body, 207);
		List<CalendarEntry> result = new ArrayList<>();
		for (Element response : elements(parse(r.body()).getDocumentElement(), DAV, "response")) {
			String href = text(response, DAV, "href");
			String etag = text(response, DAV, "getetag");
			String data = text(response, CALDAV, "calendar-data");
			if (href == null || data == null) {
				continue;
			}
			try {
				result.addAll(ICal.parse(data, cal.resolve(href).toString(), etag, zone));
			}
			catch (RuntimeException e) {
				log.warn("Calendar entry {} cannot be read and is skipped: {}", href, e.getMessage());
			}
		}
		return result;
	}

	@Override
	public synchronized CalendarEntry create(CalendarEntry entry) {
		URI target = calendar().resolve(entry.uid() + ".ics");
		Http.Response r = request("PUT", target,
				Map.of("Content-Type", "text/calendar; charset=utf-8", "If-None-Match", "*"),
				ICal.write(entry, clock.instant(), zone), 201, 204);
		return entry.withLocation(target.toString(), r.header("ETag").orElse(null));
	}

	@Override
	public synchronized CalendarEntry update(CalendarEntry entry) {
		if (entry.href() == null || entry.recurring()) {
			throw new CalendarException("Only saved entries that do not repeat can be changed.");
		}
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "text/calendar; charset=utf-8");
		if (entry.etag() != null) {
			headers.put("If-Match", entry.etag());
		}
		Http.Response r = request("PUT", URI.create(entry.href()), headers, ICal.write(entry, clock.instant(), zone), 201,
				204);
		return entry.withLocation(entry.href(), r.header("ETag").orElse(null));
	}

	@Override
	public synchronized void delete(CalendarEntry entry) {
		if (entry.href() == null || entry.recurring()) {
			throw new CalendarException("Only saved entries that do not repeat can be deleted.");
		}
		Map<String, String> headers = entry.etag() == null ? Map.of() : Map.of("If-Match", entry.etag());
		request("DELETE", URI.create(entry.href()), headers, null, 200, 204, 404);
	}

	@Override
	public synchronized Raw get(String href) {
		Http.Response r = request("GET", URI.create(href), Map.of(), null, 200);
		return new Raw(r.body(), r.header("ETag").orElse(null));
	}

	@Override
	public synchronized String replace(String href, String text, String etag) {
		Map<String, String> headers = new LinkedHashMap<>();
		headers.put("Content-Type", "text/calendar; charset=utf-8");
		if (etag != null) {
			headers.put("If-Match", etag);
		}
		return request("PUT", URI.create(href), headers, text, 200, 201, 204).header("ETag").orElse(null);
	}

	/** The address of the configured calendar, found by its display name. */
	private URI calendar() {
		if (calendar != null) {
			return calendar;
		}
		URI base = URI.create(config.url() + "/");
		Element principal = propfind(base, "0", "<d:current-user-principal/>");
		String principalHref = text(first(principal, DAV, "current-user-principal"), DAV, "href");
		if (principalHref == null) {
			throw new CalendarException("The CalDAV server names no user principal.");
		}
		URI principalUri = base.resolve(principalHref);
		Element home = propfind(principalUri, "0", "<c:calendar-home-set/>");
		String homeHref = text(first(home, CALDAV, "calendar-home-set"), DAV, "href");
		if (homeHref == null) {
			throw new CalendarException("The CalDAV server names no calendar home.");
		}
		URI homeUri = principalUri.resolve(homeHref);
		Element list = propfind(homeUri, "1", "<d:displayname/><d:resourcetype/>");
		List<String> names = new ArrayList<>();
		URI found = null;
		for (Element response : elements(list, DAV, "response")) {
			Element type = first(response, DAV, "resourcetype");
			if (type == null || elements(type, CALDAV, "calendar").isEmpty()) {
				continue;
			}
			String name = text(response, DAV, "displayname");
			String href = text(response, DAV, "href");
			if (name == null || href == null) {
				continue;
			}
			names.add(name);
			if (name.equals(config.name()) || found == null && name.equalsIgnoreCase(config.name())) {
				found = homeUri.resolve(href.endsWith("/") ? href : href + "/");
			}
		}
		if (found == null) {
			throw new CalendarException("No calendar named '" + config.name() + "'; found: " + names + ".");
		}
		log.info("Calendar '{}' found.", config.name());
		calendar = found;
		return calendar;
	}

	private Element propfind(URI uri, String depth, String props) {
		String body = """
				<?xml version="1.0" encoding="utf-8"?>
				<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop>%s</d:prop></d:propfind>"""
			.formatted(props);
		return parse(request("PROPFIND", uri, Map.of("Depth", depth), body, 207).body()).getDocumentElement();
	}

	/** Sends with basic authentication; follows up to three redirects with the same method. */
	private Http.Response request(String method, URI uri, Map<String, String> headers, String body,
			int... expected) {
		Map<String, String> all = new LinkedHashMap<>(headers);
		all.put("Authorization", "Basic " + Base64.getEncoder()
			.encodeToString((config.user() + ":" + config.password()).getBytes(StandardCharsets.UTF_8)));
		if (body != null && !all.containsKey("Content-Type")) {
			all.put("Content-Type", "application/xml; charset=utf-8");
		}
		URI target = uri;
		for (int hop = 0; hop < 4; hop++) {
			Http.Response r = http.send(method, target, all, body);
			if (r.status() >= 300 && r.status() < 400 && r.header("Location").isPresent()) {
				target = target.resolve(r.header("Location").get());
				continue;
			}
			for (int e : expected) {
				if (r.status() == e) {
					return r;
				}
			}
			if (r.status() == 401 || r.status() == 403) {
				throw new CalendarException("The calendar refuses the login (HTTP " + r.status()
						+ "); for iCloud an app-specific password is needed.");
			}
			if (r.status() == 412) {
				throw new CalendarException("The entry was changed meanwhile; read the calendar again.");
			}
			calendar = null;
			throw new CalendarException(method + " answered HTTP " + r.status() + ".");
		}
		throw new CalendarException("Too many redirects.");
	}

	static Document parse(String xml) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setNamespaceAware(true);
			f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setExpandEntityReferences(false);
			DocumentBuilder b = f.newDocumentBuilder();
			return b.parse(new InputSource(new StringReader(xml)));
		}
		catch (ParserConfigurationException | SAXException | IOException e) {
			throw new CalendarException("The CalDAV answer cannot be read: " + e.getMessage(), e);
		}
	}

	private static List<Element> elements(Element parent, String ns, String name) {
		List<Element> result = new ArrayList<>();
		if (parent == null) {
			return result;
		}
		NodeList list = parent.getElementsByTagNameNS(ns, name);
		for (int i = 0; i < list.getLength(); i++) {
			if (list.item(i).getNodeType() == Node.ELEMENT_NODE) {
				result.add((Element) list.item(i));
			}
		}
		return result;
	}

	private static Element first(Element parent, String ns, String name) {
		List<Element> list = elements(parent, ns, name);
		return list.isEmpty() ? null : list.getFirst();
	}

	private static String text(Element parent, String ns, String name) {
		Element e = first(parent, ns, name);
		return e == null ? null : e.getTextContent().strip();
	}

	private static String utc(Instant i) {
		return UTC.format(LocalDateTime.ofInstant(i, ZoneOffset.UTC));
	}

	private static Http javaHttp() {
		HttpClient client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return (method, uri, headers, body) -> {
			HttpRequest.Builder b = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofSeconds(30))
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
			headers.forEach(b::header);
			try {
				HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
				Map<String, String> h = new LinkedHashMap<>();
				r.headers().map().forEach((k, v) -> h.put(k, v.isEmpty() ? "" : v.getFirst()));
				return new Http.Response(r.statusCode(), h, r.body());
			}
			catch (IOException e) {
				throw new CalendarException("The calendar is not reachable: " + e.getMessage(), e);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new CalendarException("Interrupted.", e);
			}
		};
	}

}
