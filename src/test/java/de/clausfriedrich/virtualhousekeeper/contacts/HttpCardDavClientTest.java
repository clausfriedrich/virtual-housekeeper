package de.clausfriedrich.virtualhousekeeper.contacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class HttpCardDavClientTest {

	private static final ContactsConfig CONFIG = new ContactsConfig(URI.create("https://contacts.example"), "me",
			"secret");

	private final List<String> requests = new ArrayList<>();

	private int status = 207;

	private HttpCardDavClient.Http.Response answer(String method, URI uri, Map<String, String> headers, String body) {
		requests.add(method + " " + uri + " " + headers.get("Depth"));
		assertTrue(headers.get("Authorization").startsWith("Basic "));
		if (status != 207) {
			return new HttpCardDavClient.Http.Response(status, Map.of(), "");
		}
		String path = uri.getPath();
		if (method.equals("PROPFIND") && path.equals("/")) {
			return xml("""
					<d:multistatus xmlns:d="DAV:"><d:response><d:href>/</d:href><d:propstat><d:prop>
					<d:current-user-principal><d:href>/123/principal/</d:href></d:current-user-principal>
					</d:prop></d:propstat></d:response></d:multistatus>""");
		}
		if (method.equals("PROPFIND") && path.equals("/123/principal/")) {
			assertTrue(body.contains("addressbook-home-set"));
			return xml("""
					<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav"><d:response>
					<d:href>/123/principal/</d:href><d:propstat><d:prop><c:addressbook-home-set>
					<d:href>https://p01-contacts.example:443/123/carddavhome/</d:href></c:addressbook-home-set>
					</d:prop></d:propstat></d:response></d:multistatus>""");
		}
		if (method.equals("PROPFIND") && path.equals("/123/carddavhome/")) {
			assertEquals("p01-contacts.example", uri.getHost());
			return xml("""
					<d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:carddav">
					<d:response><d:href>/123/carddavhome/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/>
					</d:resourcetype></d:prop></d:propstat></d:response>
					<d:response><d:href>/123/carddavhome/card/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/>
					<c:addressbook/></d:resourcetype></d:prop></d:propstat></d:response>
					</d:multistatus>""");
		}
		if (method.equals("PROPFIND") && path.equals("/123/carddavhome/card/")) {
			StringBuilder b = new StringBuilder("""
					<d:multistatus xmlns:d="DAV:"><d:response><d:href>/123/carddavhome/card/</d:href><d:propstat>
					<d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>""");
			for (int i = 0; i < 150; i++) {
				b.append("<d:response><d:href>/123/carddavhome/card/c").append(i)
					.append(".vcf</d:href><d:propstat><d:prop><d:getetag>\"1\"</d:getetag><d:resourcetype/></d:prop>"
							+ "</d:propstat></d:response>");
			}
			return xml(b.append("</d:multistatus>").toString());
		}
		if (method.equals("REPORT") && path.equals("/123/carddavhome/card/")) {
			assertTrue(body.contains("addressbook-multiget"));
			StringBuilder b = new StringBuilder("<d:multistatus xmlns:d=\"DAV:\" xmlns:c=\"urn:ietf:params:xml:ns:carddav\">");
			int n = body.split("<d:href>", -1).length - 1;
			for (int i = 0; i < n; i++) {
				b.append("<d:response><d:href>x</d:href><d:propstat><d:prop><c:address-data>BEGIN:VCARD&#13;\nFN:A &amp; B")
					.append("&#13;\nBDAY:2000-01-01&#13;\nEND:VCARD&#13;\n</c:address-data></d:prop></d:propstat></d:response>");
			}
			return xml(b.append("</d:multistatus>").toString());
		}
		return new HttpCardDavClient.Http.Response(404, Map.of(), "");
	}

	private static HttpCardDavClient.Http.Response xml(String body) {
		return new HttpCardDavClient.Http.Response(207, Map.of(), body);
	}

	@Test
	void findsTheAddressBooksAndReadsAllContactsInBatches() {
		HttpCardDavClient client = new HttpCardDavClient(CONFIG, this::answer);
		List<String> cards = client.vCards();
		assertEquals(150, cards.size());
		assertEquals("A & B", VCardDates.parse(cards.getFirst()).getFirst().name());
		assertEquals(2, requests.stream().filter(r -> r.startsWith("REPORT")).count());
		requests.clear();
		client.vCards();
		assertTrue(requests.stream().noneMatch(r -> r.contains("principal")), requests::toString);
	}

	@Test
	void refusedLoginNamesTheAppSpecificPassword() {
		status = 401;
		ContactsException e = assertThrows(ContactsException.class,
				() -> new HttpCardDavClient(CONFIG, this::answer).vCards());
		assertTrue(e.getMessage().contains("app-specific password"));
		assertTrue(!e.getMessage().contains("secret"));
	}

}
