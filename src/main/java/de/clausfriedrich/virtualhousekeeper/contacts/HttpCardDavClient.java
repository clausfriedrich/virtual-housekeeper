package de.clausfriedrich.virtualhousekeeper.contacts;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * CardDAV (RFC 6352) over HTTPS with basic authentication, read only, enough for iCloud: finds all
 * address books (current-user-principal → addressbook-home-set → address books), lists their
 * contacts with PROPFIND and fetches them with addressbook-multiget. The addresses of the address
 * books are found once and found again after an error. Nothing of the contacts is logged.
 */
public final class HttpCardDavClient implements CardDavClient {

	private static final Logger log = LoggerFactory.getLogger(HttpCardDavClient.class);

	static final String DAV = "DAV:";

	static final String CARDDAV = "urn:ietf:params:xml:ns:carddav";

	/** Contacts fetched per multiget request. */
	static final int BATCH = 100;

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

	/** An answer and the address that gave it (after redirects). */
	private record Answer(URI uri, Element root) {
	}

	private final ContactsConfig config;

	private final Http http;

	private List<URI> addressBooks;

	public HttpCardDavClient(ContactsConfig config) {
		this(config, javaHttp());
	}

	HttpCardDavClient(ContactsConfig config, Http http) {
		this.config = config;
		this.http = http;
	}

	@Override
	public synchronized List<String> vCards() {
		List<String> result = new ArrayList<>();
		for (URI book : addressBooks()) {
			List<String> hrefs = new ArrayList<>();
			Answer list = propfind(book, "1", "<d:getetag/><d:resourcetype/>");
			for (Element response : elements(list.root(), DAV, "response")) {
				String href = text(response, DAV, "href");
				Element type = first(response, DAV, "resourcetype");
				if (href == null || type != null && !elements(type, DAV, "collection").isEmpty()) {
					continue;
				}
				hrefs.add(href);
			}
			for (int i = 0; i < hrefs.size(); i += BATCH) {
				result.addAll(multiget(list.uri(), hrefs.subList(i, Math.min(i + BATCH, hrefs.size()))));
			}
		}
		return result;
	}

	private List<String> multiget(URI book, List<String> hrefs) {
		StringBuilder body = new StringBuilder("""
				<?xml version="1.0" encoding="utf-8"?>
				<card:addressbook-multiget xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
				<d:prop><d:getetag/><card:address-data/></d:prop>
				""");
		for (String href : hrefs) {
			body.append("<d:href>").append(xml(href)).append("</d:href>\n");
		}
		body.append("</card:addressbook-multiget>");
		Answer a = request("REPORT", book, Map.of("Depth", "1"), body.toString(), 207);
		List<String> cards = new ArrayList<>();
		for (Element response : elements(a.root(), DAV, "response")) {
			String data = text(response, CARDDAV, "address-data");
			if (data != null && !data.isEmpty()) {
				cards.add(data);
			}
		}
		return cards;
	}

	/** The addresses of all address books of the account. */
	private List<URI> addressBooks() {
		if (addressBooks != null) {
			return addressBooks;
		}
		Answer principal = propfind(URI.create(config.url() + "/"), "0", "<d:current-user-principal/>");
		String principalHref = text(first(principal.root(), DAV, "current-user-principal"), DAV, "href");
		if (principalHref == null) {
			throw new ContactsException("The CardDAV server names no user principal.");
		}
		Answer home = propfind(principal.uri().resolve(principalHref), "0", "<card:addressbook-home-set/>");
		String homeHref = text(first(home.root(), CARDDAV, "addressbook-home-set"), DAV, "href");
		if (homeHref == null) {
			throw new ContactsException("The CardDAV server names no address book home.");
		}
		Answer list = propfind(home.uri().resolve(homeHref), "1", "<d:resourcetype/>");
		List<URI> books = new ArrayList<>();
		for (Element response : elements(list.root(), DAV, "response")) {
			Element type = first(response, DAV, "resourcetype");
			String href = text(response, DAV, "href");
			if (type == null || href == null || elements(type, CARDDAV, "addressbook").isEmpty()) {
				continue;
			}
			books.add(list.uri().resolve(href.endsWith("/") ? href : href + "/"));
		}
		if (books.isEmpty()) {
			throw new ContactsException("The CardDAV server names no address book.");
		}
		log.info("{} address book(s) found.", books.size());
		addressBooks = List.copyOf(books);
		return addressBooks;
	}

	private Answer propfind(URI uri, String depth, String props) {
		String body = """
				<?xml version="1.0" encoding="utf-8"?>
				<d:propfind xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav"><d:prop>%s</d:prop></d:propfind>"""
			.formatted(props);
		return request("PROPFIND", uri, Map.of("Depth", depth), body, 207);
	}

	/** Sends with basic authentication; follows up to three redirects with the same method. */
	private Answer request(String method, URI uri, Map<String, String> headers, String body, int expected) {
		Map<String, String> all = new LinkedHashMap<>(headers);
		all.put("Authorization", "Basic " + Base64.getEncoder()
			.encodeToString((config.user() + ":" + config.password()).getBytes(StandardCharsets.UTF_8)));
		all.put("Content-Type", "application/xml; charset=utf-8");
		URI target = uri;
		for (int hop = 0; hop < 4; hop++) {
			Http.Response r = http.send(method, target, all, body);
			if (r.status() >= 300 && r.status() < 400 && r.header("Location").isPresent()) {
				target = target.resolve(r.header("Location").get());
				continue;
			}
			if (r.status() == expected) {
				return new Answer(target, parse(r.body()));
			}
			addressBooks = null;
			if (r.status() == 401 || r.status() == 403) {
				throw new ContactsException("The contacts server refuses the login (HTTP " + r.status()
						+ "); for iCloud an app-specific password is needed.");
			}
			throw new ContactsException(method + " on the contacts server answered HTTP " + r.status() + ".");
		}
		addressBooks = null;
		throw new ContactsException("Too many redirects.");
	}

	private static Element parse(String xml) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setNamespaceAware(true);
			f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setExpandEntityReferences(false);
			return f.newDocumentBuilder().parse(new InputSource(new StringReader(xml))).getDocumentElement();
		}
		catch (ParserConfigurationException | SAXException | IOException e) {
			throw new ContactsException("The CardDAV answer cannot be read: " + e.getMessage(), e);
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

	private static String xml(String s) {
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static Http javaHttp() {
		HttpClient client = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(15))
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		return (method, uri, headers, body) -> {
			HttpRequest.Builder b = HttpRequest.newBuilder(uri)
				.timeout(Duration.ofSeconds(60))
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
				throw new ContactsException("The contacts server is not reachable: " + e.getMessage(), e);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new ContactsException("Interrupted.", e);
			}
		};
	}

}
