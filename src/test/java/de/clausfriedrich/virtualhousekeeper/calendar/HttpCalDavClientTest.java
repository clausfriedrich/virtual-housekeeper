package de.clausfriedrich.virtualhousekeeper.calendar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Discovery, reading and writing against answers shaped like those of iCloud. */
class HttpCalDavClientTest {

	private final List<String> requests = new ArrayList<>();

	private final CalendarConfig config = CalendarConfig.fromEnvironment(
			Map.of("CALENDAR_USER", "me@example.com", "CALENDAR_PASSWORD", "abcd-efgh", "CALENDAR_NAME", "Family"));

	private HttpCalDavClient.Http.Response answer(String method, URI uri, Map<String, String> headers, String body) {
		requests.add(method + " " + uri);
		assertTrue(headers.get("Authorization").startsWith("Basic "));
		String path = uri.toString();
		if (method.equals("PROPFIND") && path.equals("https://caldav.icloud.com/")) {
			return xml("""
					<multistatus xmlns="DAV:"><response><href>/</href><propstat><prop><current-user-principal>\
					<href>/123/principal/</href></current-user-principal></prop></propstat></response></multistatus>""");
		}
		if (method.equals("PROPFIND") && path.equals("https://caldav.icloud.com/123/principal/")) {
			return xml("""
					<multistatus xmlns="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav"><response><href>/123/principal/</href>\
					<propstat><prop><C:calendar-home-set><href>https://p42-caldav.icloud.com:443/123/calendars/</href>\
					</C:calendar-home-set></prop></propstat></response></multistatus>""");
		}
		if (method.equals("PROPFIND") && path.equals("https://p42-caldav.icloud.com:443/123/calendars/")) {
			return xml("""
					<multistatus xmlns="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav">\
					<response><href>/123/calendars/</href><propstat><prop><resourcetype><collection/></resourcetype>\
					</prop></propstat></response>\
					<response><href>/123/calendars/home/</href><propstat><prop><displayname>Home</displayname>\
					<resourcetype><collection/><C:calendar/></resourcetype></prop></propstat></response>\
					<response><href>/123/calendars/abc/</href><propstat><prop><displayname>Family</displayname>\
					<resourcetype><collection/><C:calendar/></resourcetype></prop></propstat></response>\
					</multistatus>""");
		}
		if (method.equals("REPORT")) {
			assertTrue(body.contains("<c:expand start=\"20261212T230000Z\""), body);
			return xml("""
					<multistatus xmlns="DAV:" xmlns:C="urn:ietf:params:xml:ns:caldav"><response>\
					<href>/123/calendars/abc/x.ics</href><propstat><prop><getetag>"e1"</getetag>\
					<C:calendar-data>BEGIN:VCALENDAR
					BEGIN:VEVENT
					UID:X
					DTSTART:20261213T180000Z
					DTEND:20261213T200000Z
					SUMMARY:TR: Wohnen
					END:VEVENT
					END:VCALENDAR
					</C:calendar-data></prop></propstat></response></multistatus>""");
		}
		if (method.equals("PUT")) {
			assertEquals("*", headers.get("If-None-Match"));
			assertTrue(body.contains("DTSTART;TZID=Europe/Berlin:20261214T190000"), body);
			return new HttpCalDavClient.Http.Response(201, Map.of("ETag", "\"e2\""), "");
		}
		if (method.equals("DELETE")) {
			return new HttpCalDavClient.Http.Response(204, Map.of(), "");
		}
		return new HttpCalDavClient.Http.Response(404, Map.of(), "");
	}

	private static HttpCalDavClient.Http.Response xml(String body) {
		return new HttpCalDavClient.Http.Response(207, Map.of(), body);
	}

	private HttpCalDavClient client() {
		return new HttpCalDavClient(config, this::answer, ZoneId.of("Europe/Berlin"),
				Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC));
	}

	@Test
	void findsTheCalendarAndReadsItsEntries() {
		HttpCalDavClient c = client();
		List<CalendarEntry> entries = c.entries(Instant.parse("2026-12-12T23:00:00Z"),
				Instant.parse("2026-12-15T23:00:00Z"));
		assertEquals(1, entries.size());
		assertEquals("TR: Wohnen", entries.getFirst().title());
		assertEquals("https://p42-caldav.icloud.com:443/123/calendars/abc/x.ics", entries.getFirst().href());
		assertEquals("\"e1\"", entries.getFirst().etag());
		c.entries(Instant.parse("2026-12-12T23:00:00Z"), Instant.parse("2026-12-15T23:00:00Z"));
		assertEquals(5, requests.size(), "the calendar is found once: " + requests);
	}

	@Test
	void createsAndDeletes() {
		HttpCalDavClient c = client();
		CalendarEntry saved = c.create(CalendarEntry.timed("NEW", "TR: Wohnen", "",
				Instant.parse("2026-12-14T18:00:00Z"), Instant.parse("2026-12-14T20:00:00Z")));
		assertEquals("https://p42-caldav.icloud.com:443/123/calendars/abc/NEW.ics", saved.href());
		assertEquals("\"e2\"", saved.etag());
		c.delete(saved);
		assertEquals("DELETE https://p42-caldav.icloud.com:443/123/calendars/abc/NEW.ics", requests.getLast());
	}

	@Test
	void namesTheCalendarsFoundWhenTheNameIsWrong() {
		HttpCalDavClient c = new HttpCalDavClient(
				CalendarConfig.fromEnvironment(Map.of("CALENDAR_USER", "me", "CALENDAR_PASSWORD", "x",
						"CALENDAR_NAME", "Work")),
				this::answer, ZoneId.of("Europe/Berlin"), Clock.systemUTC());
		CalendarException e = assertThrows(CalendarException.class, () -> c.entries(Instant.EPOCH, Instant.EPOCH));
		assertTrue(e.getMessage().contains("[Home, Family]"), e.getMessage());
	}

	@Test
	void configNeedsAllParts() {
		assertThrows(IllegalArgumentException.class,
				() -> CalendarConfig.fromEnvironment(Map.of("CALENDAR_USER", "me")));
		assertEquals("https://caldav.icloud.com", config.url().toString());
	}

}
