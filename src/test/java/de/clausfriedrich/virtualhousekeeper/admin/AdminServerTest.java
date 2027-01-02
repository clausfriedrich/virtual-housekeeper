package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeeds;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeedsAccess;
import de.clausfriedrich.virtualhousekeeper.climate.AirConditioner;
import de.clausfriedrich.virtualhousekeeper.climate.ClimateService;
import de.clausfriedrich.virtualhousekeeper.climate.SensiboDevice;
import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.astro.Location;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.events.EventLogReader;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSync;
import de.clausfriedrich.virtualhousekeeper.ccu.CcuSystemVariable;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerScheduler;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraRepository;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraPictures;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatch;
import de.clausfriedrich.virtualhousekeeper.cameras.ReolinkConfig;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceService;
import de.clausfriedrich.virtualhousekeeper.radio.FakeSonos;
import de.clausfriedrich.virtualhousekeeper.variables.ChangeSource;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import de.clausfriedrich.virtualhousekeeper.weather.WeatherService;

/**
 * Starts the real admin server on free local ports with a self-signed certificate and talks
 * to it like a browser: HTTPS (trusting exactly that certificate), cookies, no automatic redirects.
 */
class AdminServerTest {

	private static final String USER = "admin";

	private static final String PASSWORD = "correct-horse-battery";

	@TempDir
	static Path dataDir;

	private static AdminServer server;

	private static VariableRegistry registry;

	private static CalendarFeeds calendarFeeds;

	private static SSLContext trustServerCertificate;

	private static String httpsBase;

	/** What {@link #CCU} reports as system variables. */
	private static volatile List<CcuSystemVariable> ccuVariables = List.of();

	/** A CCU that cannot be reached, with one variable in error and one warning. */
	private static final CcuStatus CCU = new CcuStatus() {

		@Override
		public boolean enabled() {
			return true;
		}

		@Override
		public boolean reachable() {
			return false;
		}

		@Override
		public Instant lastContact() {
			return null;
		}

		@Override
		public Optional<CcuSync.Status> status(String key) {
			return "presence.away".equals(key)
					? Optional.of(new CcuSync.Status(CcuSync.State.ERROR,
							"System variable 'Abwesend' does not exist in the CCU.", Instant.now()))
					: Optional.empty();
		}

		@Override
		public List<CcuSync.Warning> warnings() {
			return List.of(new CcuSync.Warning(Instant.now(), "presence.away", "Change to true dropped <late>."));
		}

		@Override
		public List<CcuSystemVariable> systemVariables() {
			return ccuVariables;
		}

	};

	/** A CCU-Historian with two motion sensors, one of them silent, a door contact and a light. */
	private static final HistorianClient SENSORS = new HistorianClient() {

		@Override
		public Map<Long, Statistics> statistics(List<Long> ids, int hours) {
			return Map.of();
		}

		@Override
		public List<LatestValue> presenceSensors() {
			Instant now = Instant.now();
			return List.of(latest(136, "X:1.MOTION", "BW Kueche", now),
					latest(903, "Y:1.MOTION", "Flur EG", now.minusSeconds(300L * 86400)),
					latest(94, "Z:1.STATE", "TK Haustuer:1", now), latest(58, "L:1.STATE", "Licht vorn", now));
		}

		private LatestValue latest(long id, String iseName, String name, Instant time) {
			return new LatestValue(new DataPoint(id, "BidCos-RF." + iseName, name, null, null, null, "BOOL"), time,
					java.math.BigDecimal.ONE);
		}

		@Override
		public void close() {
		}

	};

	private static FakeSonos sonos;

	private static final ZoneId ZONE = ZoneId.of("Europe/Berlin");

	/** Stands in for Logback: appends the event to today's file, as the server's configuration does. */
	private static synchronized void appendEvent(String line) {
		try {
			Path file = EventLogReader.file(dataDir.resolve("logs"), LocalDate.now(ZONE));
			Files.createDirectories(file.getParent());
			Files.writeString(file, line + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE,
					StandardOpenOption.APPEND);
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@BeforeAll
	static void start() throws Exception {
		sonos = new FakeSonos("Büro <1>");
		AdminConfig config = new AdminConfig(true, "127.0.0.1", 0, 0, 443, USER, PASSWORD, dataDir);
		registry = VariableRegistry.open(dataDir, List.of(
				new VariableDefinition("presence.away", "Presence", VariableType.BOOLEAN, null, true,
						Visibility.PUBLIC, "false", "Nobody is at home"),
				new VariableDefinition("secret.token", "Secrets", VariableType.STRING, null, true,
						Visibility.SECRET, null, "A secret"),
				new VariableDefinition("astro.sunset", "Astro", VariableType.STRING, null, false,
						Visibility.PUBLIC, null, "Read-only")),
				Clock.systemUTC(), new EventLog(Clock.systemUTC(), ZONE, AdminServerTest::appendEvent));
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		ZoneId zone = ZONE;
		ClimateService climate = new ClimateService(() -> List.of(
				new AirConditioner("a", "Büro <1>", true, true, "cool", new BigDecimal("22"), "C", "auto",
						new BigDecimal("24.5"), new BigDecimal("48"),
						new SensiboDevice(Map.of(), Map.of(
								"cool", new SensiboDevice.Mode(List.of(18, 19, 20), List.of("low", "auto"), Map.of()),
								"fan", new SensiboDevice.Mode(List.of(), List.of("low"), Map.of())))),
				new AirConditioner("b", "Bad", false, true, null, null, null, null, null, null)), Clock.systemUTC());
		climate.start();
		while (climate.status().lastSuccess() == null) {
			Thread.sleep(5);
		}
		climate.close();
		calendarFeeds = CalendarFeedsAccess.open(dataDir,
				url -> CalendarFeedsAccess.file("Restmüll <1>", LocalDate.now(ZONE).plusDays(1).toString()), null,
				Clock.systemUTC(), ZONE);
		TriggerScheduler scheduler = new TriggerScheduler(registry, triggers, date -> Optional.empty(),
				Clock.systemUTC(), zone, new Random(1));
		PresenceService presence = new PresenceService(() -> java.util.Set.of("AA-BB-CC-DD-EE-01"), SENSORS, registry,
				dataDir, Clock.systemUTC());
		new de.clausfriedrich.virtualhousekeeper.presence.AutomaticSimulation(presence, scheduler, registry, null, dataDir,
				Clock.systemUTC(), zone);
		server = AdminServer.start(config, "virtual-housekeeper", "1.2.3", new Housekeeper(registry, triggers, scheduler,
				zone, CCU, dataDir.resolve("logs"), CameraRepository.open(dataDir, registry), null, false, null, null, null, null, null, null, null, null,
				null, new Location(52.52, 13.405), null, presence, climate,
				de.clausfriedrich.virtualhousekeeper.news.NewsServiceAccess.withFeed(dataDir,
						new de.clausfriedrich.virtualhousekeeper.news.NewsFeed("Test <1>", "Inland", "https://a.example/rss",
								true, true),
						"<rss><channel><item><link>https://a.example/1</link></item></channel></rss>", Clock.systemUTC(),
						zone),
				sonos.service(dataDir, registry.events(), Clock.systemUTC(), zone), calendarFeeds));
		httpsBase = "https://127.0.0.1:" + server.httpsPort();

		KeyStore trustStore = KeyStore.getInstance("PKCS12");
		trustStore.load(null, null);
		try (InputStream in = Files
			.newInputStream(config.tlsDirectory().resolve(TlsCertificates.SELF_SIGNED_CERT_FILE))) {
			trustStore.setCertificateEntry("admin", CertificateFactory.getInstance("X.509").generateCertificate(in));
		}
		TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		tmf.init(trustStore);
		trustServerCertificate = SSLContext.getInstance("TLS");
		trustServerCertificate.init(null, tmf.getTrustManagers(), null);
	}

	@AfterAll
	static void stop() throws Exception {
		server.close();
		sonos.close();
	}

	/** A "browser" with its own cookies. */
	private static HttpClient browser() {
		return HttpClient.newBuilder()
			.sslContext(trustServerCertificate)
			.cookieHandler(new CookieManager())
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
	}

	private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
		return client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
	}

	@Test
	void failedLoginsLockTheAddress() throws Exception {
		AdminConfig config = new AdminConfig(true, "127.0.0.1", 0, 0, 443, USER, PASSWORD, dataDir);
		List<String> events = new java.util.concurrent.CopyOnWriteArrayList<>();
		de.clausfriedrich.virtualhousekeeper.http.TokenLockout lockout = new de.clausfriedrich.virtualhousekeeper.http.TokenLockout(
				new de.clausfriedrich.virtualhousekeeper.http.LockoutConfig(2, java.time.Duration.ofMinutes(10),
						java.time.Duration.ofMinutes(30)),
				Clock.systemUTC(), new EventLog(Clock.systemUTC(), ZONE, events::add),
				de.clausfriedrich.virtualhousekeeper.http.TokenLockout.Kind.ADMIN_LOGIN);
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		try (AdminServer locking = AdminServer.start(config, "virtual-housekeeper", "1.2.3", new Housekeeper(registry,
				triggers, new TriggerScheduler(registry, triggers, date -> Optional.empty(), Clock.systemUTC(), ZONE,
						new Random(1)),
				ZONE, CCU, dataDir.resolve("logs")), lockout)) {
			String url = "https://127.0.0.1:" + locking.httpsPort() + "/login";
			HttpClient client = browser();
			String wrong = "user=" + USER + "&password=wrong-password-123";
			String right = "user=" + URLEncoder.encode(USER, StandardCharsets.UTF_8) + "&password="
					+ URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8);

			assertEquals(401, post(client, url, wrong).statusCode());
			assertEquals(401, post(client, url, wrong).statusCode(), "the second failure locks");
			HttpResponse<String> locked = post(client, url, right);
			assertEquals(429, locked.statusCode(), "locked: even the right password is refused");
			assertTrue(locked.body().contains("Too many failed logins"), locked.body());
			assertTrue(locked.headers().firstValue("Retry-After").isPresent());
			assertEquals(2, events.stream().filter(e -> e.contains("admin_login_failed")).count(), events.toString());
			assertTrue(events.stream().anyMatch(e -> e.contains("admin_login_locked")), events.toString());
		}
	}

	@Test
	void aSuccessfulLoginClearsTheFailures() throws Exception {
		AdminConfig config = new AdminConfig(true, "127.0.0.1", 0, 0, 443, USER, PASSWORD, dataDir);
		de.clausfriedrich.virtualhousekeeper.http.TokenLockout lockout = new de.clausfriedrich.virtualhousekeeper.http.TokenLockout(
				new de.clausfriedrich.virtualhousekeeper.http.LockoutConfig(2, java.time.Duration.ofMinutes(10),
						java.time.Duration.ofMinutes(30)),
				Clock.systemUTC(), EventLog.discarding(),
				de.clausfriedrich.virtualhousekeeper.http.TokenLockout.Kind.ADMIN_LOGIN);
		TriggerRepository triggers = TriggerRepository.open(dataDir, registry);
		try (AdminServer locking = AdminServer.start(config, "virtual-housekeeper", "1.2.3", new Housekeeper(registry,
				triggers, new TriggerScheduler(registry, triggers, date -> Optional.empty(), Clock.systemUTC(), ZONE,
						new Random(1)),
				ZONE, CCU, dataDir.resolve("logs")), lockout)) {
			String url = "https://127.0.0.1:" + locking.httpsPort() + "/login";
			String wrong = "user=" + USER + "&password=wrong-password-123";
			String right = "user=" + URLEncoder.encode(USER, StandardCharsets.UTF_8) + "&password="
					+ URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8);

			assertEquals(401, post(browser(), url, wrong).statusCode());
			assertEquals(303, post(browser(), url, right).statusCode());
			assertEquals(401, post(browser(), url, wrong).statusCode(), "the count started again: not locked");
		}
	}

	private static HttpResponse<String> post(HttpClient client, String url, String form) throws Exception {
		return client.send(HttpRequest.newBuilder(URI.create(url))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(form))
			.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static HttpResponse<String> login(HttpClient client, String user, String password) throws Exception {
		return post(client, httpsBase + "/login", "user=" + URLEncoder.encode(user, StandardCharsets.UTF_8)
				+ "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8));
	}

	private static String location(HttpResponse<?> response) {
		return response.headers().firstValue("Location").orElse("");
	}

	/**
	 * A reverse proxy or Cloudflare Tunnel connects with a host name (SNI) the self-signed
	 * certificate does not name, e.g. the Docker service name. The handshake must still succeed.
	 */
	@Test
	void tlsHandshakeAcceptsUnknownSniHostName() throws Exception {
		try (SSLSocket socket = (SSLSocket) trustServerCertificate.getSocketFactory()
			.createSocket("127.0.0.1", server.httpsPort())) {
			SSLParameters parameters = socket.getSSLParameters();
			parameters.setServerNames(List.of(new SNIHostName("housekeeper.example.org")));
			socket.setSSLParameters(parameters);
			socket.setSoTimeout(10_000);

			socket.startHandshake();

			socket.getOutputStream()
				.write("GET /login HTTP/1.1\r\nHost: housekeeper.example.org\r\nConnection: close\r\n\r\n"
					.getBytes(StandardCharsets.US_ASCII));
			String statusLine = new String(socket.getInputStream().readNBytes(12), StandardCharsets.US_ASCII);
			assertEquals("HTTP/1.1 200", statusLine);
		}
	}

	@Test
	void statusIsReadableWithoutLoginAsJson() throws Exception {
		HttpResponse<String> response = get(browser(), httpsBase + "/status");
		assertEquals(200, response.statusCode());
		assertEquals("application/json;charset=utf-8",
				response.headers().firstValue("Content-Type").orElse("").toLowerCase().replace(" ", ""));
		String body = response.body();
		assertTrue(body.startsWith("{\"status\":\"warn\",\"version\":\"1.2.3\""), body);
		assertTrue(body.contains("\"ccu\":{\"status\":\"warn\""), body);
		assertTrue(body.contains("\"scheduler\":{\"status\":\"ok\""), body);
		assertTrue(body.contains("\"dataDirectory\":{\"status\":\"ok\""), body);
		assertFalse(body.contains("presence.away"), "no variable names: " + body);
	}

	@Test
	void overviewShowsSystemSection() throws Exception {
		String body = get(browser(), httpsBase + "/").body();
		assertTrue(body.contains("<h2>System</h2>"), body);
		assertTrue(body.contains("Overall: <strong>warn</strong>"), body);
		assertTrue(body.contains("<td>Trigger scheduler</td><td><span class=\"dot ok\"></span>ok</td>"), body);
	}

	@Test
	void overviewShowsTilesPlanAndHelpLink() throws Exception {
		String body = get(browser(), httpsBase + "/").body();
		assertTrue(body.contains("<h3><span>Presence</span>"), body);
		assertTrue(body.contains("<h3><span>Simulation</span>"), body);
		assertTrue(body.contains("<h3><span>Weather forecast</span>"), body);
		assertTrue(body.contains("<h3><span>Weather station</span>"), body);
		assertTrue(body.contains("<div class=\"astro\"><small class=\"muted\">Sun <span title=\"rise\">↑ "), body);
		assertTrue(body.contains("<small class=\"muted\">Moon <span title=\"rise\">↑ "), body);
		assertTrue(body.matches("(?s).*(New moon|Waxing crescent|First quarter|Waxing gibbous|Full moon|Waning gibbous"
				+ "|Last quarter|Waning crescent) · \\d{1,3}&nbsp;%</small>.*"), body);
		assertTrue(body.contains("<h2>Today's plan</h2>"), body);
		assertTrue(body.contains("<h2>Warnings</h2>"), body);
		assertTrue(body.contains("href=\"/help\""), body);
		assertTrue(body.contains("<link rel=\"stylesheet\" href=\"/assets/pico.min.css\">"), body);
		assertFalse(body.contains("class=\"layout\""), "no admin menu without login");
	}

	@Test
	void overviewShowsTheAirConditionersAndTheStatusNoRoom() throws Exception {
		String body = get(browser(), httpsBase + "/").body();
		assertTrue(body.contains("<h3><span>Büro &lt;1&gt;</span>"), body);
		assertTrue(body.contains("<span class=\"dot ok\"></span>24.5°</span><small class=\"muted\">"
				+ "On · cool to 22 °C · 48 % humidity</small>"), body);
		assertTrue(body.contains("<small class=\"muted\">Offline</small>"), body);
		String status = get(browser(), httpsBase + "/status").body();
		assertTrue(status.contains("1 device(s) offline"), status);
		assertFalse(status.contains("Büro"), status);
	}

	@Test
	void picoCssIsServedWithoutLogin() throws Exception {
		HttpResponse<String> css = get(browser(), httpsBase + "/assets/pico.min.css");
		assertEquals(200, css.statusCode());
		assertTrue(css.body().contains("Pico CSS"), "the shipped file");
		assertEquals("text/css;charset=utf-8", css.headers().firstValue("Content-Type").orElse("").toLowerCase());
		assertEquals(404, get(browser(), httpsBase + "/assets/other.css").statusCode());
		assertNotEquals(200, get(browser(), httpsBase + "/assets/../docs/en/index.md").statusCode());
	}

	@Test
	void helpIsReadableWithoutLoginAndShowsTheMenuAfterLogin() throws Exception {
		HttpResponse<String> index = get(browser(), httpsBase + "/help");
		assertEquals(200, index.statusCode());
		assertTrue(index.body().contains("<h1>Help</h1>"), index.body());
		assertTrue(index.body().contains("href=\"/help/calendar\""), "links between the pages: " + index.body());
		assertTrue(index.body().contains("<table>"), "tables are rendered");
		HttpResponse<String> page = get(browser(), httpsBase + "/help/calendar");
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("<h1>Calendar</h1>"), page.body());
		assertEquals(404, get(browser(), httpsBase + "/help/nothing").statusCode());
		assertNotEquals(200, get(browser(), httpsBase + "/help/..%2Fpom").statusCode());

		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String body = get(client, httpsBase + "/help/calendar").body();
		assertTrue(body.contains("class=\"layout\""), body);
		assertTrue(body.contains("<a href=\"/help\" aria-current=\"page\"><svg class=\"icon\""), body);
		assertFalse(body.contains("<a href=\"/calendar\" aria-current"), body);
	}

	@Test
	void adminPagesHaveSidebarAndTopBar() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String body = get(client, httpsBase + "/variables").body();
		assertTrue(body.contains("<a href=\"/variables\" aria-current=\"page\"><svg class=\"icon\""), body);
		assertTrue(body.contains("<label for=\"menu-toggle\""), "menu button for phones");
		assertTrue(body.contains("<header class=\"topbar\">"), body);
		assertTrue(body.contains("CCU</span>"), body);
		assertTrue(body.contains("Log out"), body);
		String start = get(client, httpsBase + "/admin").body();
		assertTrue(start.contains("<a href=\"/admin\" aria-current=\"page\"><svg class=\"icon\""), start);
	}

	@Test
	void httpRedirectsToPublicHttpsPort() throws Exception {
		HttpResponse<String> response = get(browser(), "http://127.0.0.1:" + server.httpPort() + "/login");

		assertTrue(response.statusCode() >= 300 && response.statusCode() < 400, "status " + response.statusCode());
		assertTrue(location(response).startsWith("https://127.0.0.1"), location(response));
		assertFalse(location(response).contains(":" + server.httpPort()), location(response));
		assertTrue(location(response).endsWith("/login"), location(response));
	}

	@Test
	void startPageRequiresLogin() throws Exception {
		HttpResponse<String> response = get(browser(), httpsBase + "/admin");

		assertEquals(303, response.statusCode());
		assertTrue(location(response).endsWith("/login"), location(response));
	}

	@Test
	void loginPageIsShownWithSecurityHeaders() throws Exception {
		HttpResponse<String> response = get(browser(), httpsBase + "/login");

		assertEquals(200, response.statusCode());
		assertTrue(response.body().contains("type=\"password\""), response.body());
		assertEquals("DENY", response.headers().firstValue("X-Frame-Options").orElse(""));
		assertTrue(response.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'none'"));
		assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""));
	}

	@Test
	void wrongPasswordIsRejected() throws Exception {
		HttpClient client = browser();

		HttpResponse<String> response = login(client, USER, "wrong-password-123");

		assertEquals(401, response.statusCode());
		assertTrue(response.body().contains("Wrong user name or password"), response.body());
		assertEquals(303, get(client, httpsBase + "/admin").statusCode(), "still not logged in");
	}

	@Test
	void loginShowsStartPageAndLogoutEndsSession() throws Exception {
		HttpClient client = browser();

		HttpResponse<String> login = login(client, USER, PASSWORD);
		assertEquals(303, login.statusCode());
		assertTrue(location(login).endsWith("/admin"), location(login));
		String cookie = login.headers().firstValue("Set-Cookie").orElse("");
		assertTrue(cookie.contains("HttpOnly"), cookie);
		assertTrue(cookie.contains("Secure"), cookie);
		assertTrue(cookie.contains("SameSite=Strict"), cookie);

		HttpResponse<String> start = get(client, httpsBase + "/admin");
		assertEquals(200, start.statusCode());
		assertTrue(start.body().contains("Version 1.2.3"), start.body());
		assertTrue(start.body().contains("Logged in as admin"), start.body());

		HttpResponse<String> logout = post(client, httpsBase + "/logout", "");
		assertEquals(303, logout.statusCode());
		assertTrue(location(logout).endsWith("/"), "back to the overview: " + location(logout));
		assertEquals(303, get(client, httpsBase + "/admin").statusCode(), "session ended");
	}

	@Test
	void trendsPageNeedsLoginAndIsInTheMenu() throws Exception {
		HttpClient client = browser();
		assertEquals(303, get(client, httpsBase + "/trends").statusCode(), "needs a login");
		login(client, USER, PASSWORD);
		HttpResponse<String> page = get(client, httpsBase + "/trends");
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("Not available."), page.body());
		assertTrue(page.body().contains("href=\"/trends\" aria-current=\"page\"><svg class=\"icon\""), page.body());
	}

	@Test
	void newsPageEditsTheFeeds() throws Exception {
		HttpClient client = browser();
		assertEquals(303, get(client, httpsBase + "/news").statusCode(), "needs a login");
		login(client, USER, PASSWORD);
		HttpResponse<String> page = get(client, httpsBase + "/news");
		assertTrue(page.body().contains("href=\"/news\" aria-current=\"page\"><svg class=\"icon\""), page.body());
		assertTrue(page.body().contains("Test &lt;1&gt;"), page.body());
		assertTrue(page.body().contains("1 item(s) in the archive") && page.body().contains(">Top</small>"), page.body());

		String url = httpsBase + "/news";
		String second = "source=FAZ&section=Politik&active=true&url=";
		HttpResponse<String> wrong = post(client, url, second + "ftp%3A%2F%2Fb.example%2F");
		assertEquals(400, wrong.statusCode());
		assertTrue(wrong.body().contains("Not saved") && wrong.body().contains("value=\"FAZ\""), wrong.body());
		assertEquals(303, post(client, url, second + "https%3A%2F%2Fb.example%2F").statusCode());
		page = get(client, url + "?edit=https%3A%2F%2Fb.example%2F");
		assertTrue(page.body().contains("Edit feed") && page.body().contains("not fetched yet"), page.body());

		// Without the check box the feed is switched off
		assertEquals(303, post(client, url, "originalUrl=https%3A%2F%2Fb.example%2F&source=FAZ&section=Politik"
				+ "&url=https%3A%2F%2Fb.example%2F").statusCode());
		assertTrue(get(client, url).body().contains("dot off\"></span>off"));
		assertEquals(303, post(client, url, "action=delete&url=https%3A%2F%2Fb.example%2F").statusCode());
		assertFalse(get(client, url).body().contains("b.example"));

		assertEquals(400, post(client, url, "action=settings&intervalMinutes=1&pauseSeconds=5").statusCode());
		assertEquals(303, post(client, url, "action=settings&intervalMinutes=15&pauseSeconds=7").statusCode());
		assertTrue(get(client, url).body().contains("name=\"intervalMinutes\" value=\"15\""));
		assertEquals(303, post(client, url, "action=fetch").statusCode());

		assertTrue(get(client, url).body().contains("would now delete <strong>0 text(s)</strong> and <strong>0 item(s)"));
		assertEquals(400, post(client, url, "action=cleanupSettings&cleanupTime=04%3A15&deleteTexts=true").statusCode());
		assertEquals(303, post(client, url, "action=cleanupSettings&cleanupTime=04%3A15&deleteTexts=true"
				+ "&deleteTextsAfterDays=30&deleteAllAfterDays=365").statusCode());
		String settings = get(client, url).body();
		assertTrue(settings.contains("type=\"time\" value=\"04:15\""), settings);
		assertTrue(settings.contains("name=\"deleteTexts\" value=\"true\" checked"), settings);
		assertFalse(settings.contains("name=\"deleteAll\" value=\"true\" checked"), "not ticked: never");
		assertEquals(303, post(client, url, "action=cleanup").statusCode());
		assertTrue(get(client, url).body().contains("The cleanup is running"));
	}

	@Test
	void calendarFeedsPageDecidesWhatTheOverviewShows() throws Exception {
		HttpClient client = browser();
		String url = httpsBase + "/calendar-feeds";
		assertEquals(303, get(client, url).statusCode(), "needs a login");
		login(client, USER, PASSWORD);
		String page = get(client, url).body();
		assertTrue(page.contains("href=\"/calendar-feeds\" aria-current=\"page\"") && page.contains("No calendars yet."), page);
		assertFalse(get(client, httpsBase + "/").body().contains("Upcoming dates"));

		String feed = "name=Abfall+%3C2%3E&remindDaysBefore=1&remindTime=18%3A00&url=";
		HttpResponse<String> wrong = post(client, url, feed + "ftp%3A%2F%2Fcal.example");
		assertEquals(400, wrong.statusCode());
		assertTrue(wrong.body().contains("Not saved") && wrong.body().contains("value=\"Abfall &lt;2&gt;\""), wrong.body());
		assertEquals(303, post(client, url, feed + "webcal%3A%2F%2Fcal.example%2Fsecret&onOverview=true").statusCode());
		CalendarFeedsAccess.tick(calendarFeeds);
		page = get(client, url).body();
		assertTrue(page.contains("Abfall &lt;2&gt;") && page.contains("1 entry<br>") && page.contains("<td>overview</td>"), page);
		assertFalse(page.contains("/secret"), "the list shows only the server");

		String open = get(browser(), httpsBase + "/").body();
		assertTrue(open.contains("<td>Tomorrow</td><td>Restmüll &lt;1&gt;</td><td>Abfall &lt;2&gt;</td>"), open);
		String status = get(browser(), httpsBase + "/status").body();
		assertTrue(status.contains("calendarFeeds") && !status.contains("Abfall") && !status.contains("cal.example"), status);

		String id = calendarFeeds.feeds().getFirst().id();
		assertTrue(get(client, url + "?edit=" + id).body().contains("value=\"https://cal.example/secret\""));
		assertEquals(303, post(client, url, feed + "https%3A%2F%2Fcal.example%2Fsecret&id=" + id).statusCode());
		assertFalse(get(client, httpsBase + "/").body().contains("Restmüll"), "not ticked any more");
		assertEquals(303, post(client, url, "action=delete&id=" + id).statusCode());
		assertEquals(400, post(client, url, "action=delete&id=" + id).statusCode());
		assertTrue(calendarFeeds.feeds().isEmpty());
	}

	@Test
	void radioPageEditsSpeakersAndStationsAndPlays() throws Exception {
		HttpClient client = browser();
		assertEquals(303, get(client, httpsBase + "/radio").statusCode(), "needs a login");
		login(client, USER, PASSWORD);
		String url = httpsBase + "/radio";
		assertTrue(get(client, url).body().contains("No speakers yet."));

		HttpResponse<String> wrong = post(client, url, "action=speaker&room=B%C3%BCro&address=8.8.8.8&volume=15");
		assertEquals(400, wrong.statusCode());
		assertTrue(wrong.body().contains("Not saved") && wrong.body().contains("value=\"8.8.8.8\""), wrong.body());
		assertEquals(303, post(client, url, "action=speaker&room=B%C3%BCro&address=127.0.0.1&volume=15").statusCode());
		assertEquals(303, post(client, url, "action=station&name=Talk&url=http%3A%2F%2Fa.example%2Fx").statusCode());
		String page = get(client, url).body();
		assertTrue(page.contains("Sonos Play:1") && page.contains("Büro &lt;1&gt;"), page);
		assertTrue(page.contains("href=\"/radio\" aria-current=\"page\"><svg class=\"icon\""), page);
		assertTrue(page.contains("dot off\"></span>off"), "not ticked: not active");
		assertTrue(get(client, url + "?station=talk").body().contains("Edit station"));

		// No quiet hours, so that the test runs at night too
		assertEquals(303, post(client, url, "action=limits&quietFrom=&quietTo=&maxVolume=12&maxMinutes=60").statusCode());
		assertEquals(303, post(client, url, "action=listen&id=talk&speaker=buero").statusCode());
		assertEquals("PLAYING", sonos.boxes.getFirst().state());
		assertEquals(12, sonos.boxes.getFirst().volume());
		assertTrue(get(client, url).body().contains("The housekeeper plays Talk in Büro until"));
		assertEquals(400, post(client, url, "action=listen&id=talk&speaker=buero").statusCode(), "plays already");
		assertEquals(303, post(client, url, "action=stop&id=RINCON_127_0_0_1").statusCode());
		assertEquals("STOPPED", sonos.boxes.getFirst().state());
		assertEquals(40, sonos.boxes.getFirst().volume());

		// A trigger that plays it
		String triggers = httpsBase + "/triggers";
		String form = get(client, triggers).body();
		assertTrue(form.contains("name=\"targetSonos\""), form);
		String fields = "action=save&name=Radio+am+Morgen&active=on&targets=1&targetSonos=on&day:MONDAY=on&startKind=time"
				+ "&startTime=08:00&startRandom=60&endKind=duration&endDuration=45&endRandom=15&radioVolume:buero=11"
				+ "&radioStation:talk=on&radioPercent=60";
		HttpResponse<String> noSpeaker = post(client, triggers, fields);
		assertEquals(400, noSpeaker.statusCode());
		assertTrue(noSpeaker.body().contains("At least one speaker is required."), noSpeaker.body());
		assertEquals(303, post(client, triggers, fields + "&radioSpeaker:buero=on").statusCode());
		form = get(client, triggers + "?edit=radio-am-morgen").body();
		assertTrue(form.contains("radio in Büro (11): Talk (off); on 60 % of the days"), form);
		assertTrue(form.contains("name=\"radioSpeaker:buero\" checked"), form);
		assertTrue(form.contains("name=\"radioVolume:buero\" value=\"11\""), form);
		HttpResponse<String> used = post(client, url, "action=deleteSpeaker&id=buero");
		assertEquals(400, used.statusCode());
		assertTrue(used.body().contains("used by these triggers: Radio am Morgen"), used.body());
		assertEquals(303, post(client, triggers, "action=delete&id=radio-am-morgen").statusCode());

		assertEquals(303, post(client, url, "action=deleteSpeaker&id=buero").statusCode());
		assertEquals(400, post(client, url, "action=deleteSpeaker&id=buero").statusCode());
	}

	@Test
	void weatherPageWithoutWeatherSaysNotAvailable() throws Exception {
		HttpClient client = browser();
		assertEquals(303, get(client, httpsBase + "/weather").statusCode(), "needs a login");
		login(client, USER, PASSWORD);
		HttpResponse<String> page = get(client, httpsBase + "/weather");
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("Not available."), page.body());
	}

	@Test
	void weatherPageSavesBothStationVariablesAndShowsWhatWasMeasured() throws Exception {
		Path dir = Files.createDirectory(dataDir.resolve("weather-page"));
		VariableRegistry variables = VariableRegistry.open(dir, List.of(
				new VariableDefinition("rain.enough", "Garden", VariableType.BOOLEAN, null, true, Visibility.PUBLIC,
						"false", null),
				new VariableDefinition("rain.today", "Garden", VariableType.NUMBER, "mm", true, Visibility.PUBLIC,
						"0.3", null),
				new VariableDefinition("rain.yesterday", "Garden", VariableType.NUMBER, "mm", true,
						Visibility.PUBLIC, "0.6", null)),
				Clock.systemUTC(), EventLog.discarding());
		TriggerRepository triggers = TriggerRepository.open(dir, variables);
		// The certificate the test client trusts is in the shared directory.
		AdminConfig config = new AdminConfig(true, "127.0.0.1", 0, 0, 443, USER, PASSWORD, dataDir);
		try (WeatherService weather = new WeatherService(null, variables, dir, Clock.systemUTC(), ZONE);
				AdminServer admin = AdminServer.start(config, "virtual-housekeeper", "1.2.3", new Housekeeper(variables,
						triggers, new TriggerScheduler(variables, triggers, date -> Optional.empty(),
								Clock.systemUTC(), ZONE, new Random(1)),
						ZONE, CCU, dir.resolve("logs"), CameraRepository.open(dir, variables), null, false, null, null,
						null, weather, null, null, null, null, null, new Location(52.52, 13.405)))) {
			String base = "https://127.0.0.1:" + admin.httpsPort();
			HttpClient client = browser();
			post(client, base + "/login", "user=" + URLEncoder.encode(USER, StandardCharsets.UTF_8) + "&password="
					+ URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8));
			assertEquals(303, post(client, base + "/weather", "action=save&rainVariable=rain.enough&thresholdMm=12"
					+ "&stationVariable=rain.today&stationYesterdayVariable=rain.yesterday").statusCode());
			assertEquals("rain.today", weather.settings().stationVariable());
			assertEquals("rain.yesterday", weather.settings().stationYesterdayVariable());
			String page = get(client, base + "/weather").body();
			assertTrue(page.contains("<td>Rain yesterday (measured)</td><td>0.6 mm</td>"), page);
			assertTrue(page.contains("<td>Rain today until now (measured)</td><td>0.3 mm</td>"), page);
			assertTrue(page.contains("<td>Sum</td><td>0.9 mm</td>"), page);
			assertTrue(page.contains("<option value=\"rain.yesterday\" selected>"), page);
		}
	}

	@Test
	void unknownPathAfterLoginIsNotFound() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);

		assertEquals(404, get(client, httpsBase + "/does-not-exist").statusCode());
	}


	@Test
	void adminPagesRequireLogin() throws Exception {
		HttpClient client = browser();
		for (String path : List.of("/admin", "/variables", "/triggers", "/settings", "/changes", "/unknown")) {
			assertEquals(303, get(client, httpsBase + path).statusCode(), path);
		}
		assertEquals(303, post(client, httpsBase + "/settings", "mcpEnabled=on").statusCode());
		assertFalse(registry.global().mcpEnabled(), "not changed without login");
	}

	@Test
	void variablesPageShowsAndSavesSettings() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);

		HttpResponse<String> page = get(client, httpsBase + "/variables");
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("presence.away"), page.body());
		assertTrue(page.body().contains("name=\"ai:secret.token\" aria-label=\"AI may set secret.token\" disabled"),
				"secret variables cannot be released to the AI");
		assertTrue(page.body().contains("name=\"ai:astro.sunset\" aria-label=\"AI may set astro.sunset\" disabled"),
				"read-only variables cannot be released to the AI");

		HttpResponse<String> saved = post(client, httpsBase + "/variables",
				"ai%3Apresence.away=on&ccu%3Apresence.away=on&ccuName%3Apresence.away=Abwesend"
						+ "&fallbackMinutes%3Apresence.away=30&fallbackValue%3Apresence.away=FALSE");
		assertEquals(303, saved.statusCode(), saved.body());
		var settings = registry.get("presence.away").orElseThrow().settings();
		assertTrue(settings.aiMaySet());
		assertTrue(settings.sendToCcu());
		assertEquals("Abwesend", settings.ccuName());
		assertEquals(30, settings.fallbackMinutes());
		assertEquals("false", settings.fallbackValue());

		HttpResponse<String> invalid = post(client, httpsBase + "/variables",
				"fallbackMinutes%3Apresence.away=abc");
		assertEquals(400, invalid.statusCode());
		assertTrue(invalid.body().contains("whole number of minutes"), invalid.body());
		assertTrue(registry.get("presence.away").orElseThrow().settings().aiMaySet(), "nothing saved");
	}

	@Test
	void ccuSystemVariablesCanBeChosen() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		assertTrue(get(client, httpsBase + "/variables").body().contains("<input name=\"newCcuName\""),
				"a text field while the CCU has reported nothing");

		ccuVariables = List.of(new CcuSystemVariable("Alarm <1>", "ALARM", "false"),
				new CcuSystemVariable("Licht <1>", "LOGIC", "true"),
				new CcuSystemVariable("svHmIPRainCounterToday_1", "NUMBER", "1.200000"));
		try {
			HttpResponse<String> created = post(client, httpsBase + "/variables",
					"action=create&key=rain.today&type=boolean&visibility=public&newCcuName=svHmIPRainCounterToday_1");
			assertEquals(303, created.statusCode(), created.body());
			var rain = registry.get("rain.today").orElseThrow();
			assertEquals(VariableType.NUMBER, rain.definition().type(), "the type comes from the CCU");
			assertTrue(rain.settings().sendToCcu());
			assertEquals("svHmIPRainCounterToday_1", rain.settings().ccuName());

			HttpResponse<String> alarm = post(client, httpsBase + "/variables",
					"action=create&key=alarm.one&type=boolean&visibility=public&newCcuName=Alarm+%3C1%3E");
			assertEquals(400, alarm.statusCode());
			assertTrue(registry.get("alarm.one").isEmpty());

			registry.updateSettings(Map.of("presence.away", new VariableSettings(false, true, "Gone", null, null, null)));
			String body = get(client, httpsBase + "/variables").body();
			String away = select(body, "ccuName:presence.away");
			assertTrue(away.contains("<option value=\"Licht &lt;1&gt;\">"), away);
			assertFalse(away.contains("svHmIPRainCounterToday_1"), "only system variables of the same type: " + away);
			assertTrue(away.contains("<option value=\"Gone\" selected>"), "a missing name is kept: " + away);
			assertTrue(select(body, "ccuName:rain.today").contains("<option value=\"svHmIPRainCounterToday_1\" selected>"));
			String create = select(body, "newCcuName");
			assertTrue(create.contains("svHmIPRainCounterToday_1") && create.contains("Licht &lt;1&gt;"), create);
			assertFalse(create.contains("Alarm"), create);
		}
		finally {
			ccuVariables = List.of();
			if (registry.isCustom("rain.today")) {
				registry.removeCustom("rain.today");
			}
		}
	}

	private static String select(String body, String name) {
		int start = body.indexOf("<select name=\"" + name + "\"");
		assertTrue(start >= 0, "no selection " + name);
		return body.substring(start, body.indexOf("</select>", start));
	}

	@Test
	void settingsPageSwitchesMcpAccess() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		assertTrue(get(client, httpsBase + "/settings").body().contains("name=\"mcpEnabled\""));

		assertEquals(303, post(client, httpsBase + "/settings", "mcpEnabled=on").statusCode());
		assertTrue(registry.global().mcpEnabled());
		assertFalse(registry.global().mcpMayChangeConfiguration());

		assertEquals(303, post(client, httpsBase + "/settings", "").statusCode());
		assertFalse(registry.global().mcpEnabled());
	}

	@Test
	void settingsPageSwitchesWriteAccessForTheAi() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		assertEquals(303, post(client, httpsBase + "/settings", "mcpEnabled=on").statusCode());
		assertTrue(get(client, httpsBase + "/settings").body().contains("Switch on for 24 hours"));

		assertEquals(303, post(client, httpsBase + "/settings", "aiWrite=on").statusCode());
		assertTrue(registry.aiMayWrite());
		assertTrue(registry.global().mcpEnabled(), "the other settings stay");
		assertTrue(get(client, httpsBase + "/settings").body().contains("Switch off now"));

		assertEquals(303, post(client, httpsBase + "/settings", "mcpEnabled=on&mcpMayReadLogs=on").statusCode());
		assertTrue(registry.aiMayWrite(), "saving the other settings keeps the write access");

		assertEquals(303, post(client, httpsBase + "/settings", "aiWrite=off").statusCode());
		assertFalse(registry.aiMayWrite());

		assertEquals(303, post(client, httpsBase + "/settings", "aiWrite=on").statusCode());
		assertEquals(303, post(client, httpsBase + "/settings", "").statusCode());
		assertNull(registry.global().aiWriteUntil(), "switching MCP off ends the write access");
	}

	@Test
	void eventLogPageShowsTheChosenDayAndMasksSecrets() throws Exception {
		registry.set("secret.token", "very-secret-value", ChangeSource.ADMIN);
		Files.writeString(EventLogReader.file(dataDir.resolve("logs"), LocalDate.of(2026, 1, 2)),
				"{\"v\":1,\"time\":\"2026-01-02T03:04:05+01:00\",\"group\":\"variable\",\"type\":\"changed\","
						+ "\"by\":\"trigger\",\"trigger\":\"Old <trigger>\",\"variable\":\"presence.away\"}\n"
						+ "broken line\n");
		HttpClient client = browser();
		assertEquals(303, get(client, httpsBase + "/changes").statusCode(), "nothing without login");
		login(client, USER, PASSWORD);

		HttpResponse<String> today = get(client, httpsBase + "/changes");
		assertEquals(200, today.statusCode());
		assertTrue(today.body().contains("secret.token"), today.body());
		assertTrue(today.body().contains("type=\"date\""), today.body());
		assertFalse(today.body().contains("very-secret-value"), today.body());
		assertTrue(today.body().contains("&larr; 2026-01-02"), "link to the previous day with a file");

		HttpResponse<String> old = get(client, httpsBase + "/changes?day=2026-01-02");
		assertTrue(old.body().contains("03:04:05"), old.body());
		assertTrue(old.body().contains("Old &lt;trigger&gt;"), old.body());
		assertTrue(old.body().contains("1 line(s) skipped"), old.body());
		assertFalse(old.body().contains("secret.token"), old.body());

		HttpResponse<String> filtered = get(client, httpsBase + "/changes?day=2026-01-02&group=admin");
		assertTrue(filtered.body().contains("No events."), filtered.body());

		HttpResponse<String> missing = get(client, httpsBase + "/changes?day=2025-05-05");
		assertTrue(missing.body().contains("No event log for 2025-05-05."), missing.body());

		HttpResponse<String> invalid = get(client, httpsBase + "/changes?day=yesterday&page=x");
		assertEquals(200, invalid.statusCode());
		assertTrue(invalid.body().contains("Invalid date"), invalid.body());
	}

	@Test
	void timeZoneCanBeSetAndTakesEffectAfterARestart() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		try {
			HttpResponse<String> invalid = post(client, httpsBase + "/settings", "timeZone=Mars%2FOlympus");
			assertEquals(400, invalid.statusCode());
			assertTrue(invalid.body().contains("Unknown time zone"), invalid.body());

			assertEquals(303, post(client, httpsBase + "/settings", "timeZone=+America%2FNew_York+").statusCode());
			assertEquals("America/New_York", registry.global().timeZone());
			HttpResponse<String> page = get(client, httpsBase + "/settings");
			assertTrue(page.body().contains("In effect now: Europe/Berlin"), page.body());
			assertTrue(page.body().contains("After the next restart: America/New_York"), page.body());

			String events = Files.readString(EventLogReader.file(dataDir.resolve("logs"), LocalDate.now(ZONE)));
			assertTrue(events.contains("\"type\":\"time_zone_changed\",\"by\":\"admin\",\"new\":\"America/New_York\""),
					events);
		}
		finally {
			post(client, httpsBase + "/settings", "");
		}
		assertEquals(null, registry.global().timeZone());
	}

	@Test
	void ownVariablesAndTriggersCanBeCreated() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);

		HttpResponse<String> created = post(client, httpsBase + "/variables",
				"action=create&key=light.terrace&group=Light&type=boolean&visibility=public&description=Terrace");
		assertEquals(303, created.statusCode(), created.body());
		assertTrue(registry.isCustom("light.terrace"));
		HttpResponse<String> duplicate = post(client, httpsBase + "/variables",
				"action=create&key=light.terrace&type=boolean&visibility=public");
		assertEquals(400, duplicate.statusCode());

		HttpResponse<String> page = get(client, httpsBase + "/triggers");
		assertEquals(200, page.statusCode());
		assertTrue(page.body().contains("<option value=\"light.terrace\">"), page.body());

		String form = "action=save&id=&name=Terrace+evening&active=on&onlyDuringSimulation=on"
				+ "&day%3AMONDAY=on&day%3AFRIDAY=on&variable=light.terrace&value=true&endValue="
				+ "&startKind=time&startTime=18%3A00&startOffset=0&startRandom=15"
				+ "&endKind=time&endTime=22%3A30&endOffset=0&endRandom=10"
				+ "&pauses=on&minOn=20&maxOn=60&minPause=5&maxPause=15";
		HttpResponse<String> saved = post(client, httpsBase + "/triggers", form);
		assertEquals(303, saved.statusCode(), saved.body());
		page = get(client, httpsBase + "/triggers");
		assertTrue(page.body().contains("Terrace evening"), page.body());
		assertTrue(page.body().contains("18:00 \u00b115 min"), page.body());
		assertTrue(page.body().contains("Mon, Fri"), page.body());

		assertTrue(page.body().contains("Add a CCU-Historian condition"), page.body());
		HttpResponse<String> withHistorian = post(client, httpsBase + "/triggers", form.replace("id=&", "id=terrace-evening&")
				+ "&conditions=&hcPoint=30+%E2%80%93+Aussen+%28TEMPERATURE%29&hcStatistic=min&hcHours=24&hcOperator=%3C&hcValue=5");
		assertEquals(303, withHistorian.statusCode(), withHistorian.body());
		assertTrue(get(client, httpsBase + "/triggers?edit=terrace-evening").body().contains("historian:30 min 24h &lt; 5"));

		HttpResponse<String> withSymbol = post(client, httpsBase + "/triggers", form.replace("id=&", "id=terrace-evening&")
				+ "&symbol=WATER");
		assertEquals(303, withSymbol.statusCode(), withSymbol.body());
		assertTrue(get(client, httpsBase + "/triggers?edit=terrace-evening").body()
			.contains("<option value=\"WATER\" selected>💧 Irrigation</option>"));

		HttpResponse<String> withDuration = post(client, httpsBase + "/triggers", form.replace("id=&", "id=terrace-evening&")
				.replace("endKind=time", "endKind=duration&endDuration=45"));
		assertEquals(303, withDuration.statusCode(), withDuration.body());
		assertTrue(get(client, httpsBase + "/triggers").body().contains("45 min after start \u00b110 min"));
		String edit = get(client, httpsBase + "/triggers?edit=terrace-evening").body();
		assertTrue(edit.contains("<option value=\"duration\" selected>"), edit);
		assertTrue(edit.contains("name=\"endDuration\" value=\"45\""), edit);
		assertFalse(edit.contains("name=\"startDuration\""), edit);
		assertTrue(edit.contains("name=\"byTemperature\"> "), "off by default");
		String byTemperature = form.replace("id=&", "id=terrace-evening&")
				+ "&byTemperature=on&tempBase=20&tempPercent=2%2C5&tempMin=45&tempMax=150";
		HttpResponse<String> notCalendar = post(client, httpsBase + "/triggers", byTemperature);
		assertEquals(400, notCalendar.statusCode());
		assertTrue(notCalendar.body().contains("Only a calendar trigger"), notCalendar.body());
		String calendarForm = byTemperature + "&calendar=on&conditions=presence.away+on";
		HttpResponse<String> noMinimum = post(client, httpsBase + "/triggers", calendarForm.replace("tempMin=45", "tempMin="));
		assertEquals(400, noMinimum.statusCode());
		assertTrue(noMinimum.body().contains("shortest duration must be between 1 and 1440"), noMinimum.body());
		HttpResponse<String> withTemperature = post(client, httpsBase + "/triggers", calendarForm);
		assertEquals(303, withTemperature.statusCode(), withTemperature.body());
		assertTrue(get(client, httpsBase + "/triggers").body()
			.contains("duration by temperature: 2.5 % per degree from 20 °C, 45–150 min"));
		edit = get(client, httpsBase + "/triggers?edit=terrace-evening").body();
		assertTrue(edit.contains("name=\"byTemperature\" checked>"), edit);
		assertFalse(edit.contains("name=\"notifyPhone\" checked>"), edit);
		assertEquals(303, post(client, httpsBase + "/triggers", calendarForm + "&notifyPhone=on").statusCode());
		assertTrue(get(client, httpsBase + "/triggers?edit=terrace-evening").body()
			.contains("name=\"notifyPhone\" checked>"));
		assertTrue(edit.contains("name=\"tempMax\" value=\"150\""), edit);

		HttpResponse<String> noDuration = post(client, httpsBase + "/triggers",
				form.replace("endKind=time", "endKind=duration&endDuration=0"));
		assertEquals(400, noDuration.statusCode());
		assertTrue(noDuration.body().contains("duration must be between 1 and 1440"), noDuration.body());

		HttpResponse<String> invalid = post(client, httpsBase + "/triggers",
				form.replace("startTime=18%3A00", "startTime=six"));
		assertEquals(400, invalid.statusCode());
		assertTrue(invalid.body().contains("must look like 22:30"), invalid.body());
		assertTrue(invalid.body().contains("value=\"six\""), "the form keeps what was entered");

		HttpResponse<String> deleted = post(client, httpsBase + "/triggers", "action=delete&id=terrace-evening");
		assertEquals(303, deleted.statusCode());
		assertFalse(get(client, httpsBase + "/triggers").body().contains("Terrace evening"));
	}

	@Test
	void aTriggerIsEditedRightBelowItsRowInTheList() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String url = httpsBase + "/triggers";
		String form = "action=save&id=&name=Row+one&active=on&day%3AMONDAY=on&variable=presence.away&value=true"
				+ "&endValue=&startKind=time&startTime=18%3A00&endKind=time&endTime=22%3A30";
		HttpResponse<String> created = post(client, url, form);
		assertEquals("/triggers?saved=row-one#trigger-row-one", location(created));
		post(client, url, form.replace("Row+one", "Row+two"));
		try {
			String list = get(client, url + "?saved=row-one").body();
			assertTrue(list.contains("aria-label=\"Edit Row one\">Edit</a> <span class=\"ok\">Saved.</span>"), list);
			assertTrue(list.contains("href=\"/triggers?edit=row-one#trigger-row-one\""), list);
			assertTrue(list.contains("<h2>New trigger</h2>"), list);
			assertFalse(list.contains("class=\"panel\""), list);

			assertFormBetweenTheRows(get(client, url + "?edit=row-one").body());

			String changed = form.replace("id=&", "id=row-one&");
			HttpResponse<String> invalid = post(client, url, changed.replace("18%3A00", "six"));
			assertEquals(400, invalid.statusCode());
			assertFormBetweenTheRows(invalid.body());
			assertTrue(invalid.body().indexOf("must look like 22:30") > invalid.body().indexOf("class=\"panel\""),
					"the error stands in the form");
			assertTrue(invalid.body().contains("value=\"six\""), "the form keeps what was entered");

			HttpResponse<String> saved = post(client, url, changed.replace("18%3A00", "19%3A00"));
			assertEquals("/triggers?saved=row-one#trigger-row-one", location(saved));
			assertTrue(get(client, url).body().contains("<td>19:00</td>"));

			String invalidNew = post(client, url, form.replace("18%3A00", "six")).body();
			assertFalse(invalidNew.contains("class=\"panel\""), "a new trigger has no row yet");
			assertTrue(invalidNew.indexOf("must look like 22:30") > invalidNew.indexOf("<h2>New trigger</h2>"));
		}
		finally {
			assertEquals("/triggers?deleted=", location(post(client, url, "action=delete&id=row-one")));
			post(client, url, "action=delete&id=row-two");
		}
	}

	@Test
	void triggersAreListedInGroupsSortedByName() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String url = httpsBase + "/triggers";
		String form = "action=save&id=&name=NAME&group=GROUP&day%3AMONDAY=on&variable=presence.away&value=true"
				+ "&endValue=&startKind=time&startTime=18%3A00&endKind=time&endTime=22%3A30";
		post(client, url, form.replace("NAME", "Zimmer").replace("GROUP", ""));
		post(client, url, form.replace("NAME", "Anbau").replace("GROUP", ""));
		try {
			String flat = get(client, url).body();
			assertFalse(flat.contains("<details class=\"group\""), "no sections without groups");
			assertTrue(flat.indexOf("trigger-anbau") < flat.indexOf("trigger-zimmer"), "by name");

			post(client, url, form.replace("NAME", "Ofen").replace("GROUP", "Licht+%3C1%3E") + "&active=on");
			post(client, url, form.replace("NAME", "%C3%96l").replace("GROUP", "licht+%3C1%3E"));
			post(client, url, form.replace("NAME", "Pumpe").replace("GROUP", "Garten"));
			String page = get(client, url).body();
			String licht = "<summary>Licht &lt;1&gt; <span class=\"muted\">1 of 2 active</span></summary>";
			assertOrder(page, "<details class=\"group\"><summary>Garten", "id=\"trigger-pumpe\"",
					"<details class=\"group\">" + licht, "id=\"trigger-ofen\"", "id=\"trigger-oel\"",
					"<details class=\"group\"><summary>Other", "id=\"trigger-anbau\"", "id=\"trigger-zimmer\"");
			assertTrue(page.contains("<option value=\"Garten\"></option>"), page);

			for (String query : List.of("?edit=ofen", "?saved=ofen", "?show=ofen", "?deleted=Licht+%3C1%3E")) {
				String open = get(client, url + query).body();
				assertTrue(open.contains("<details class=\"group\" open>" + licht), query);
				assertEquals(open.indexOf("class=\"group\" open"), open.lastIndexOf("class=\"group\" open"), query);
			}
			assertTrue(get(client, url + "?show=anbau").body().contains("open><summary>Other"));
			String edit = get(client, url + "?edit=ofen").body();
			assertTrue(edit.contains("name=\"group\" value=\"Licht &lt;1&gt;\""), edit);
			assertTrue(edit.contains("href=\"/triggers?show=ofen#trigger-ofen\""), edit);
			assertEquals("/triggers?deleted=Garten", location(post(client, url, "action=delete&id=pumpe")));
		}
		finally {
			for (String id : List.of("zimmer", "anbau", "ofen", "oel", "pumpe")) {
				post(client, url, "action=delete&id=" + id);
			}
		}
	}

	private static void assertOrder(String page, String... parts) {
		int from = 0;
		for (String part : parts) {
			int i = page.indexOf(part, from);
			assertTrue(i >= 0, "'" + part + "' is missing or in the wrong place: " + page);
			from = i + part.length();
		}
	}

	/** The form of row one stands between the rows, and there is only this form. */
	private static void assertFormBetweenTheRows(String page) {
		int row = page.indexOf("<tr id=\"trigger-row-one\" class=\"editing\">");
		int form = page.indexOf("<form method=\"post\" action=\"/triggers#trigger-row-one\">");
		int next = page.indexOf("<tr id=\"trigger-row-two\">");
		assertTrue(row >= 0 && row < form && form < next, page);
		assertEquals(page.indexOf("name=\"startKind\""), page.lastIndexOf("name=\"startKind\""), "only one form");
	}

	@Test
	void aTriggerCanSwitchAnAirConditioner() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String url = httpsBase + "/triggers";
		String page = get(client, url).body();
		assertTrue(page.contains("<td>cool</td><td>18 to 20</td><td>low, auto</td>"), page);
		String form = "action=save&id=&name=Cool+office&active=on&day%3AMONDAY=on&targets=1&variable=presence.away"
				+ "&value=true&endValue=&startKind=time&startTime=14%3A00&endKind=time&endTime=18%3A00";
		String cool = "&targetSensibo=on&acDevice=a&acMode=cool&acFanLevel=auto&acTemperature=19&acEnd=runOn&acRunOn=15";

		assertTrue(post(client, url, form).body().contains("Choose at least one target."));
		String hot = post(client, url, form + cool.replace("=19", "=25")).body();
		assertTrue(hot.contains("offers these target temperatures in mode cool: 18 to 20."), hot);
		assertTrue(hot.contains("name=\"acTemperature\" value=\"25\""), "the form keeps what was entered");
		assertTrue(post(client, url, form + cool.replace("=cool", "=fan")).body().contains("offers these fan levels"));
		assertTrue(post(client, url, form + cool.replace("acRunOn=15", "acRunOn=0")).body().contains("run-on time must"));
		assertEquals(400, post(client, url, form + cool + "&pauses=on&minOn=20&maxOn=60&minPause=5&maxPause=15")
			.statusCode());

		HttpResponse<String> saved = post(client, url, form + cool);
		assertEquals(303, saved.statusCode(), saved.body());
		assertTrue(get(client, url).body()
			.contains("<td>Büro &lt;1&gt;: cool, 19 °, fan auto; at the end fan only for 15 min, then off</td><td></td>"));
		String edit = get(client, url + "?edit=cool-office").body();
		assertTrue(edit.contains("name=\"targetCcu\">CCU"), edit);
		assertTrue(edit.contains("name=\"targetSensibo\" checked>Sensibo"), edit);
		assertTrue(edit.contains("name=\"acRunOn\" value=\"15\""), edit);

		saved = post(client, url, form.replace("id=&", "id=cool-office&") + cool + "&targetCcu=on");
		assertEquals(303, saved.statusCode(), saved.body());
		assertTrue(get(client, url).body().contains("<td>presence.away<br>Büro"));
		post(client, url, "action=delete&id=cool-office");
	}

	@Test
	void settingsShowThatTheMessagesToThePhoneAreNotConfigured() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		assertTrue(get(client, httpsBase + "/settings").body().contains("<code>PUSHOVER_TOKEN</code>"));
		HttpResponse<String> test = post(client, httpsBase + "/settings", "phoneTest=1");
		assertEquals(502, test.statusCode());
		assertTrue(test.body().contains("Pushover is not configured."), test.body());
	}

	@Test
	void triggersMarkedForTheOverviewCanBeSwitchedThereWhenAllowed() throws Exception {
		HttpClient anonymous = browser();
		assertEquals(303, post(anonymous, httpsBase + OverviewTriggerServlet.PATH, "id=hall&active=false").statusCode());
		assertEquals("/login", location(post(anonymous, httpsBase + OverviewTriggerServlet.PATH, "id=hall&active=false")));

		HttpClient client = browser();
		login(client, USER, PASSWORD);
		if (!registry.isCustom("light.hall")) {
			assertEquals(303, post(client, httpsBase + "/variables",
					"action=create&key=light.hall&group=Light&type=boolean&visibility=public").statusCode());
		}
		String form = "action=save&id=&name=Hall+basic&active=on&day%3AMONDAY=on&variable=light.hall&value=true"
				+ "&endValue=&startKind=time&startTime=18%3A00&startOffset=0&startRandom=0"
				+ "&endKind=time&endTime=22%3A30&endOffset=0&endRandom=0&minOn=20&maxOn=60&minPause=5&maxPause=15";
		assertEquals(303, post(client, httpsBase + "/triggers", form + "&onOverview=on").statusCode());
		assertTrue(get(client, httpsBase + "/triggers?edit=hall-basic").body()
			.contains("name=\"onOverview\" checked"));
		assertEquals(303, post(client, httpsBase + "/triggers", form.replace("Hall+basic", "Hall+other")).statusCode());
		try {
			// switched off in the settings: no section, no switching
			assertFalse(get(client, httpsBase + "/").body().contains("<h2>Triggers</h2>"));
			assertEquals(403, post(client, httpsBase + OverviewTriggerServlet.PATH, "id=hall-basic&active=false")
				.statusCode());

			assertEquals(303, post(client, httpsBase + "/settings", "overviewTriggerSwitches=on").statusCode());
			assertTrue(registry.global().overviewTriggerSwitches());
			assertTrue(get(client, httpsBase + "/settings").body().contains("name=\"overviewTriggerSwitches\" checked"));
			String body = get(client, httpsBase + "/").body();
			assertTrue(body.contains("<h2>Triggers</h2>"), body);
			assertTrue(body.contains("Hall basic"), body);
			assertFalse(body.contains("Hall other"), "only marked triggers");
			assertTrue(body.contains("Switch off"), body);
			assertFalse(get(browser(), httpsBase + "/").body().contains("<h2>Triggers</h2>"), "not without login");

			HttpResponse<String> off = post(client, httpsBase + OverviewTriggerServlet.PATH, "id=hall-basic&active=false");
			assertEquals(303, off.statusCode());
			assertEquals("/", location(off));
			body = get(client, httpsBase + "/").body();
			assertTrue(body.contains("Inactive") && body.contains("Switch on"), body);
			assertTrue(get(client, httpsBase + "/triggers").body().contains("Hall basic</a> <span class=\"muted\">(inactive)"));

			assertEquals(303, post(client, httpsBase + OverviewTriggerServlet.PATH, "id=hall-basic&active=true").statusCode());
			assertTrue(get(client, httpsBase + "/").body().contains("Switch off"));

			assertEquals(404, post(client, httpsBase + OverviewTriggerServlet.PATH, "id=hall-other&active=false")
				.statusCode(), "not marked for the overview");
			assertEquals(404, post(client, httpsBase + OverviewTriggerServlet.PATH, "id=unknown&active=false")
				.statusCode());
			assertEquals(400, post(client, httpsBase + OverviewTriggerServlet.PATH, "id=hall-basic&active=maybe")
				.statusCode());
		}
		finally {
			post(client, httpsBase + "/settings", "");
			post(client, httpsBase + "/triggers", "action=delete&id=hall-basic");
			post(client, httpsBase + "/triggers", "action=delete&id=hall-other");
		}
	}

	@Test
	void pagesShowTheCcuState() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		registry.updateSettings(Map.of("presence.away", new VariableSettings(false, true, "Abwesend", null, null, null)));

		String variables = get(client, httpsBase + "/variables").body();
		assertTrue(variables.contains("<th>CCU</th>"), variables);
		assertTrue(variables.contains("error: System variable &#39;Abwesend&#39; does not exist in the CCU."), variables);

		String start = get(client, httpsBase + "/admin").body();
		assertTrue(start.contains("<h2>CCU</h2>"), start);
		assertTrue(start.contains("not reached yet"), start);
		assertTrue(start.contains("Change to true dropped &lt;late&gt;."), start);
	}

	@Test
	void overviewIsReadableWithoutLoginAndShowsOnlyPublicVariables() throws Exception {
		registry.set("secret.token", "very-secret-value", ChangeSource.ADMIN);
		registry.addCustom(VariableDefinition.custom("light.hidden", "Light", VariableType.BOOLEAN,
				Visibility.ADMIN, "Only for the admin"));

		HttpResponse<String> page = get(browser(), httpsBase + "/");

		assertEquals(200, page.statusCode());
		String body = page.body();
		assertTrue(body.contains("<meta http-equiv=\"refresh\" content=\"10\">"), body);
		assertTrue(body.contains("<a href=\"/login\">Sign in</a>"), body);
		assertTrue(body.contains("<h2>Presence</h2>"), body);
		assertTrue(body.contains("presence.away"), body);
		assertTrue(body.contains("astro.sunset"), body);
		assertFalse(body.contains("secret.token"), body);
		assertFalse(body.contains("very-secret-value"), body);
		assertFalse(body.contains("light.hidden"), body);
		assertFalse(body.contains("Logged in as"), body);
		assertFalse(body.contains("Version 1.2.3"), "admin details stay behind the login");
		assertTrue(page.headers().firstValue("Content-Security-Policy").orElse("").contains("default-src 'none'"));
		registry.removeCustom("light.hidden");
	}

	@Test
	void overviewShowsCcuOutageAndOnlyWarningsOfPublicVariables() throws Exception {
		registry.updateSettings(Map.of("presence.away", new VariableSettings(false, true, "Abwesend", null, null, null)));

		String body = get(browser(), httpsBase + "/").body();

		assertTrue(body.contains("The CCU is not reachable."), body);
		assertTrue(body.contains("Change to true dropped &lt;late&gt;."), body);
		assertTrue(body.contains("<td>error</td>"), body);
		assertFalse(body.contains("does not exist in the CCU"), "error details stay behind the login");
	}

	@Test
	void overviewLinksToAdminWhenLoggedIn() throws Exception {
		HttpClient client = browser();
		login(client, USER, PASSWORD);

		String body = get(client, httpsBase + "/").body();

		assertTrue(body.contains("Logged in as admin"), body);
		assertTrue(body.contains("<a href=\"/admin\">Admin</a>"), body);
		assertFalse(body.contains("Sign in"), body);
		assertEquals(303, get(client, httpsBase + "/login").statusCode(), "already logged in");
	}

	@Test
	void aCameraAndCategoryCanSetSeveralVariables() throws Exception {
		for (String key : List.of("light.camera_a", "light.camera_b")) {
			registry.addCustom(VariableDefinition.custom(key, "Lights", VariableType.BOOLEAN, Visibility.PUBLIC, null));
		}
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String url = httpsBase + "/cameras";
		assertEquals(303, post(client, url, "action=addCamera&camera=keller").statusCode());
		String pair = "&camera=keller&category=PERSON&variable=";
		String save = "action=saveAssignment&counterVariable=&switchTime=ALWAYS" + pair;
		assertEquals(303, post(client, url, save + "light.camera_a&holdSeconds=301").statusCode());
		assertEquals(303, post(client, url, save + "light.camera_b&holdSeconds=121").statusCode());
		String body = get(client, url).body();
		assertTrue(body.contains("<td>301 s</td>") && body.contains("<td>121 s</td>"), body);

		// The same variable again replaces only its own assignment.
		assertEquals(303, post(client, url, save + "light.camera_b&holdSeconds=122").statusCode());
		body = get(client, url).body();
		assertTrue(body.contains("<td>301 s</td>") && body.contains("<td>122 s</td>"), body);
		assertFalse(body.contains("<td>121 s</td>"), body);

		assertEquals(303,
				post(client, url, "action=setSwitchTime&switchTime=DARK" + pair + "light.camera_b").statusCode());
		assertEquals(303, post(client, url, "action=deleteAssignment" + pair + "light.camera_a").statusCode());
		body = get(client, url).body();
		assertFalse(body.contains("<td>301 s</td>"), body);
		assertTrue(body.contains("<td>122 s</td>"), body);
		assertTrue(body.contains("<option value=\"DARK\" selected>"), "the change hit the second assignment");

		assertEquals(303, post(client, url, "action=deleteCamera&camera=keller").statusCode());
		registry.removeCustom("light.camera_a");
		registry.removeCustom("light.camera_b");
	}

	@Test
	void camerasCanBeWatched() throws Exception {
		Path dir = Files.createDirectory(dataDir.resolve("camera-watch"));
		VariableRegistry variables = VariableRegistry.open(dir, List.of(), Clock.systemUTC(), EventLog.discarding());
		TriggerRepository triggers = TriggerRepository.open(dir, variables);
		CameraRepository cameras = CameraRepository.open(dir, variables);
		AdminConfig config = new AdminConfig(true, "127.0.0.1", 0, 0, 443, USER, PASSWORD, dataDir);
		try (CameraWatch watch = CameraWatch.open(cameras, variables, null, null, dir, Clock.systemUTC(), ZONE);
				CameraPictures pictures = CameraPictures.open(cameras, watch, new ReolinkConfig("housekeeper", "geheim"),
						null, variables, date -> Optional.empty(), dir, Clock.systemUTC(), ZONE);
				AdminServer admin = AdminServer.start(config, "virtual-housekeeper", "1.2.3", new Housekeeper(variables,
						triggers, new TriggerScheduler(variables, triggers, date -> Optional.empty(),
								Clock.systemUTC(), ZONE, new Random(1)),
						ZONE, CCU, dir.resolve("logs"), cameras, null, false, null, null, null, null, null, null, null,
						null, null, null, null, null, null, null, null, null, watch, pictures))) {
			String base = "https://127.0.0.1:" + admin.httpsPort();
			HttpClient client = browser();
			post(client, base + "/login", "user=" + URLEncoder.encode(USER, StandardCharsets.UTF_8) + "&password="
					+ URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8));
			String url = base + "/cameras";
			assertEquals(303, post(client, url, "action=addCamera&camera=keller").statusCode());
			String save = "action=saveWatch&camera=keller&variable=&address=";
			assertEquals(400, post(client, url, save + "keller.example&mac=").statusCode());
			assertEquals(400, post(client, url, save + "192.0.2.7&mac=xyz").statusCode());
			assertEquals(303, post(client, url, save + "192.0.2.7&mac=aa:bb:cc:dd:ee:07").statusCode());
			assertEquals(303, post(client, url, "action=watchWait&waitMinutes=5").statusCode());
			assertEquals(5, watch.settings().waitMinutes());
			String page = get(client, url).body();
			assertTrue(page.contains("<td>192.0.2.7</td><td>AA-BB-CC-DD-EE-07</td>"), page);
			// Readable without login: neither the name nor the address.
			String status = get(browser(), base + "/status").body();
			assertTrue(status.contains("cameraWatch"), status);
			assertFalse(status.contains("keller") || status.contains("192.0.2.7"), status);
			// Plain HTTP, because HTTPS would ask the camera for its certificate right away.
			String check = "action=savePictures&camera=keller&access=http&nightLimit=&dayLimit=";
			assertEquals(400, post(client, url, check + "viel").statusCode());
			assertEquals(303, post(client, url, check + "90").statusCode());
			page = get(client, url).body();
			assertTrue(page.contains("<td>90 %</td><td><span class=\"muted\">only measured</span></td><td><span class=\"muted\">none</span></td><td>HTTP</td>"), page);
			assertFalse(page.contains("geheim"), page);
			assertEquals(502, post(client, url, "action=sendPicture&camera=keller").statusCode(), "Pushover is not configured");
			status = get(browser(), base + "/status").body();
			assertTrue(status.contains("cameraPictures") && !status.contains("keller"), status);
			for (String key : List.of("camera.gone", "camera.covered")) {
				variables.addCustom(VariableDefinition.custom(key, "Cameras", VariableType.BOOLEAN, Visibility.ADMIN, null));
			}
			assertEquals(303, post(client, url, "action=saveWatch&camera=keller&address=192.0.2.7&mac=&variable=camera.gone").statusCode());
			assertEquals(400, post(client, url, check + "90&variable=camera.gone").statusCode(), "shows the outage");
			assertEquals(303, post(client, url, check + "90&variable=camera.covered").statusCode());
			assertTrue(get(client, url).body().contains("covered:</span> camera.covered</td>"));
			assertEquals(400, post(client, url, "action=saveWatch&camera=keller&address=192.0.2.7&mac=&variable=camera.covered")
				.statusCode(), "shows the covered lens");
			assertEquals(400, post(client, url, "action=saveAssignment&camera=keller&category=PERSON&variable=camera.covered"
					+ "&holdSeconds=90&counterVariable=&switchTime=ALWAYS").statusCode());
			variables.addCustom(VariableDefinition.custom("camera.empty", "Cameras", VariableType.NUMBER, Visibility.ADMIN, null));
			assertEquals(400, post(client, url, check + "90&emptyVariable=camera.covered").statusCode(), "not a number");
			assertEquals(303, post(client, url, check + "90&variable=camera.covered&emptyVariable=camera.empty").statusCode());
			assertTrue(get(client, url).body().contains("covered:</span> camera.covered<br><span class=\"muted\">empty %:</span> camera.empty</td>"));
			assertEquals(400, post(client, url, "action=saveAssignment&camera=keller&category=PERSON&variable=camera.gone2"
					+ "&holdSeconds=90&counterVariable=camera.empty&switchTime=ALWAYS").statusCode());
			assertEquals(303, post(client, url, "action=deletePictures&camera=keller").statusCode());
			assertTrue(pictures.status().isEmpty());
			assertEquals(303, post(client, url, "action=deleteWatch&camera=keller").statusCode());
			assertTrue(watch.settings().cameras().isEmpty());
		}
	}

	@Test
	void switchTimeOfACameraAssignmentCanBeChangedInTheTable() throws Exception {
		registry.addCustom(VariableDefinition.custom("light.camera_test", "Lights", VariableType.BOOLEAN,
				Visibility.PUBLIC, null));
		HttpClient client = browser();
		login(client, USER, PASSWORD);
		String url = httpsBase + "/cameras";
		assertEquals(303, post(client, url, "action=addCamera&camera=terrasse").statusCode());
		assertEquals(303, post(client, url, "action=saveAssignment&camera=terrasse&category=PERSON"
				+ "&variable=light.camera_test&holdSeconds=90&counterVariable=&switchTime=ALWAYS").statusCode());
		assertTrue(get(client, url).body().contains("<option value=\"ALWAYS\" selected>Always</option>"));

		String change = "action=setSwitchTime&camera=terrasse&category=PERSON"
				+ "&variable=light.camera_test&switchTime=";
		assertEquals(303, post(client, url, change + "DARK").statusCode());
		assertEquals(400, post(client, url, change + "NIGHT").statusCode());

		String body = get(client, url).body();
		assertTrue(body.contains("<option value=\"DARK\" selected>Only in the dark</option>"), body);
		assertTrue(body.contains("<td>90 s</td>"), "the rest of the assignment stays");
		assertEquals(303, post(client, url, "action=deleteCamera&camera=terrasse").statusCode());
		registry.removeCustom("light.camera_test");
	}

	@Test
	void presencePageKeepsPhonesAndSensorsBehindTheLogin() throws Exception {
		HttpClient client = browser();
		String url = httpsBase + "/presence";
		assertEquals(303, get(client, url).statusCode());
		login(client, USER, PASSWORD);
		String page = get(client, url).body();
		assertTrue(page.contains("BW Kueche"), page);
		assertTrue(page.contains("TK Haustuer:1"), page);
		assertFalse(page.contains("Licht vorn"), "a light is no door");
		assertEquals(1, page.split("silent for more than", -1).length - 1);

		assertEquals(400, post(client, url, "action=addPhone&name=A&macs=nonsense").statusCode());
		assertEquals(303, post(client, url, "action=addPhone&name=Test%20%3Cphone%3E&macs=aa:bb:cc:dd:ee:01").statusCode());
		assertEquals(400, post(client, url, "action=sensors&motion=136").statusCode());
		assertEquals(303, post(client, url, "action=sensors&motion=136&door=94").statusCode());
		assertEquals(303, post(client, url, "action=times&interval=60&phoneAway=20&quiet=30").statusCode());
		page = get(client, url).body();
		assertTrue(page.contains("Test &lt;phone&gt;"), page);
		assertTrue(page.contains("AA-BB-CC-DD-EE-01"), page);
		assertTrue(page.contains("presence.phone_test_phone"), page);

		assertTrue(page.contains("<h2>Automatic simulation</h2>"), page);
		assertTrue(page.contains("name=\"waitHours\" value=\"2\""), page);
		assertEquals(400, post(client, url, "action=automatic&enabled=on&waitHours=0.1").statusCode());
		assertEquals(400, post(client, url, "action=automatic&enabled=on&waitHours=x").statusCode());
		assertEquals(303, post(client, url, "action=automatic&enabled=on&waitHours=1,5").statusCode());
		page = get(client, url).body();
		assertTrue(page.contains("name=\"waitHours\" value=\"1.5\""), page);
		assertTrue(page.contains("name=\"enabled\" checked"), page);
		assertTrue(page.contains("name=\"notifyPhone\"> Message"), page);

		for (String open : List.of("/", "/status")) {
			String body = get(browser(), httpsBase + open).body();
			assertFalse(body.contains("AA-BB-CC-DD-EE-01") || body.contains("phone_test") || body.contains("Test &lt;"),
					open);
		}

		assertEquals(303, post(client, url, "action=deletePhone&variable=presence.phone_test_phone").statusCode());
		assertEquals(303, post(client, url, "action=sensors").statusCode());
		assertTrue(registry.get("presence.phone_test_phone").isEmpty());
	}

}
