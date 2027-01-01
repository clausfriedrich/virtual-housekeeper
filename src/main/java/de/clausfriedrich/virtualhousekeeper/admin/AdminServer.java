package de.clausfriedrich.virtualhousekeeper.admin;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.jetty.ee11.servlet.FilterHolder;
import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.ee11.servlet.SessionHandler;
import org.eclipse.jetty.http.HttpCookie;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.server.Connector;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.SecuredRedirectHandler;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.climate.ClimateService;
import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.http.TokenLockout;
import de.clausfriedrich.virtualhousekeeper.status.StatusServlet;
import de.clausfriedrich.virtualhousekeeper.status.StatusThresholds;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraPictures;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatch;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarFeeds;
import de.clausfriedrich.virtualhousekeeper.calendar.CalendarService;
import de.clausfriedrich.virtualhousekeeper.historian.HistorianStatistics;
import de.clausfriedrich.virtualhousekeeper.presence.PresenceService;
import de.clausfriedrich.virtualhousekeeper.status.SystemStatus;
import de.clausfriedrich.virtualhousekeeper.weather.WeatherService;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.DispatcherType;

/**
 * Admin web interface for configuring the housekeeper, served by its own embedded Jetty,
 * separate from the MCP endpoint:
 * <ul>
 * <li>HTTPS port: overview without login ({@code /}), login ({@code /login}), start page ({@code /admin}), variables ({@code /variables}),
 * global settings ({@code /settings}), change log ({@code /changes}), logout ({@code /logout}),
 * status for monitoring without login ({@code /status})</li>
 * <li>HTTP port: only redirects to the HTTPS port, so the password never travels unencrypted</li>
 * </ul>
 * The session cookie is {@code HttpOnly}, {@code Secure} and {@code SameSite=Strict}; the
 * latter keeps other web pages from sending forms with the session (CSRF).
 */
public final class AdminServer implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(AdminServer.class);

	private static final Duration LOGIN_FAILURE_DELAY = Duration.ofSeconds(1);

	private static final int SESSION_TIMEOUT_SECONDS = 30 * 60;

	private final Server jetty;

	private final ServerConnector httpConnector;

	private final ServerConnector httpsConnector;

	private AdminServer(Server jetty, ServerConnector httpConnector, ServerConnector httpsConnector) {
		this.jetty = jetty;
		this.httpConnector = httpConnector;
		this.httpsConnector = httpsConnector;
	}

	/**
	 * Loads (or creates) the TLS certificate and starts Jetty.
	 *
	 * @param config     ports, login and data directory; must be enabled
	 * @param serverName shown on the pages
	 * @param version    shown on the start page
	 * @param housekeeper the variables, settings and triggers shown and edited
	 * @throws Exception if the certificate cannot be loaded or a port is in use
	 */
	public static AdminServer start(AdminConfig config, String serverName, String version, Housekeeper housekeeper)
			throws Exception {
		return start(config, serverName, version, housekeeper, null);
	}

	/**
	 * As above, with a lockout of addresses after failed logins.
	 *
	 * @param loginLockout locks addresses after failed logins, {@code null} for none
	 */
	public static AdminServer start(AdminConfig config, String serverName, String version, Housekeeper housekeeper,
			TokenLockout loginLockout) throws Exception {
		VariableRegistry registry = housekeeper.registry();
		if (!config.enabled()) {
			throw new IllegalArgumentException("The admin interface is disabled.");
		}
		TlsCertificates.Loaded tls = TlsCertificates.load(config.tlsDirectory());
		SslContextFactory.Server ssl = new SslContextFactory.Server();
		ssl.setKeyStore(tls.keyStore());
		ssl.setKeyStorePassword(tls.password());
		ssl.setKeyManagerPassword(tls.password());

		Server jetty = new Server();

		HttpConfiguration httpConfig = new HttpConfiguration();
		httpConfig.setSendServerVersion(false);
		// Target of the redirect from HTTP to HTTPS
		httpConfig.setSecureScheme("https");
		httpConfig.setSecurePort(config.publicHttpsPort());
		ServerConnector http = new ServerConnector(jetty, new HttpConnectionFactory(httpConfig));
		http.setHost(config.bindAddress());
		http.setPort(config.httpPort());

		HttpConfiguration httpsConfig = new HttpConfiguration(httpConfig);
		SecureRequestCustomizer secure = new SecureRequestCustomizer();
		// The interface is usually opened by IP address, which the certificate does not name.
		secure.setSniHostCheck(false);
		httpsConfig.addCustomizer(secure);
		ServerConnector https = new ServerConnector(jetty,
				new SslConnectionFactory(ssl, HttpVersion.HTTP_1_1.asString()), new HttpConnectionFactory(httpsConfig));
		https.setHost(config.bindAddress());
		https.setPort(config.httpsPort());

		jetty.setConnectors(new Connector[] { http, https });

		ServletContextHandler context = new ServletContextHandler(ServletContextHandler.SESSIONS);
		context.setContextPath("/");
		SessionHandler sessions = context.getSessionHandler();
		sessions.setHttpOnly(true);
		sessions.setSecureRequestOnly(true);
		sessions.setSameSite(HttpCookie.SameSite.STRICT);
		sessions.setMaxInactiveInterval(SESSION_TIMEOUT_SECONDS);

		context.addFilter(new FilterHolder(new AdminFilter()), "/*", EnumSet.of(DispatcherType.REQUEST));
		SystemStatus status = new SystemStatus(Clock.systemUTC(), version, housekeeper.ccu(),
				() -> registry.list()
					.stream()
					.filter(v -> v.settings().sendToCcu())
					.map(v -> v.definition().key())
					.toList(),
				housekeeper.scheduler()::lastTick, housekeeper.webhookActivity(), config.dataDir(),
				StatusThresholds.DEFAULT);
		if (housekeeper.historian() != null) {
			status.withCheck(() -> historianCheck(housekeeper.historian().status()));
		}
		if (housekeeper.calendar() != null) {
			status.withCheck(() -> calendarCheck(housekeeper.calendar().status()));
		}
		if (housekeeper.weather() != null) {
			status.withCheck(() -> weatherCheck(housekeeper.weather().status()));
		}
		if (housekeeper.presence() != null) {
			status.withCheck(() -> presenceCheck(housekeeper.presence().status()));
		}
		if (housekeeper.climate() != null) {
			status.withCheck(() -> climateCheck(housekeeper.climate().status()));
		}
		if (housekeeper.calendarFeeds() != null) {
			status.withCheck(() -> calendarFeedsCheck(housekeeper.calendarFeeds()));
		}
		if (housekeeper.cameraWatch() != null) {
			status.withCheck(() -> cameraWatchCheck(housekeeper.cameraWatch().status()));
		}
		if (housekeeper.cameraPictures() != null) {
			status.withCheck(() -> cameraPicturesCheck(housekeeper.cameraPictures()));
		}
		Credentials credentials = new Credentials(config.user(), config.password());
		context.addServlet(new ServletHolder(new LoginServlet(credentials, serverName, LOGIN_FAILURE_DELAY, loginLockout)),
				AdminFilter.LOGIN_PATH);
		context.addServlet(new ServletHolder(new LogoutServlet()), "/logout");
		// "" maps exactly the root "/"; any other path is answered with 404
		context.addServlet(new ServletHolder(new OverviewServlet(serverName, housekeeper, status)), "");
		context.addServlet(new ServletHolder(new OverviewTriggerServlet(registry, housekeeper.triggers())),
				OverviewTriggerServlet.PATH);
		context.addServlet(new ServletHolder(new StartPageServlet(serverName, version, registry, housekeeper.ccu())),
				StartPageServlet.PATH);
		context.addServlet(new ServletHolder(new VariablesServlet(serverName, registry, housekeeper.ccu())), VariablesServlet.PATH);
		context.addServlet(new ServletHolder(new SettingsServlet(serverName, registry, housekeeper.zone(), housekeeper.calendar(),
				housekeeper.phone())), SettingsServlet.PATH);
		context.addServlet(new ServletHolder(new EventLogServlet(serverName, housekeeper.logDirectory(),
				housekeeper.zone())), EventLogServlet.PATH);
		context.addServlet(new ServletHolder(new TriggersServlet(serverName, housekeeper)), TriggersServlet.PATH);
		context.addServlet(new ServletHolder(new CalendarServlet(serverName, housekeeper)), CalendarServlet.PATH);
		context.addServlet(new ServletHolder(new CalendarFeedsServlet(serverName, housekeeper)), CalendarFeedsServlet.PATH);
		context.addServlet(new ServletHolder(new WeatherServlet(serverName, housekeeper)), WeatherServlet.PATH);
		context.addServlet(new ServletHolder(new TrendsServlet(serverName, housekeeper)), TrendsServlet.PATH);
		context.addServlet(new ServletHolder(new NewsServlet(serverName, housekeeper)), NewsServlet.PATH);
		context.addServlet(new ServletHolder(new RadioServlet(serverName, housekeeper)), RadioServlet.PATH);
		context.addServlet(new ServletHolder(new PresenceServlet(serverName, housekeeper)), PresenceServlet.PATH);
		context.addServlet(new ServletHolder(new CamerasServlet(serverName, housekeeper)), CamerasServlet.PATH);
		context.addServlet(new ServletHolder(new StatusServlet(status, housekeeper.zone())), StatusServlet.PATH);
		context.addServlet(new ServletHolder(new AssetServlet()), AssetServlet.PATH);
		context.addServlet(new ServletHolder(new HelpServlet(serverName)), HelpServlet.PATH + "/*");
		Html.useStatus(status);

		// Requests on the HTTP connector (not secure) are redirected to HTTPS before reaching the context.
		jetty.setHandler(new SecuredRedirectHandler(context));
		try {
			jetty.start();
		}
		catch (Exception e) {
			jetty.stop();
			throw e;
		}
		log.info("Admin interface on https://{}:{}/ (http://{}:{} redirects to HTTPS port {})",
				config.bindAddress(), https.getLocalPort(), config.bindAddress(), http.getLocalPort(),
				config.publicHttpsPort());
		return new AdminServer(jetty, http, https);
	}

	static SystemStatus.Check historianCheck(HistorianStatistics.Status s) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", s.enabled());
		details.put("lastSuccess", s.lastSuccess());
		if (!s.enabled()) {
			return new SystemStatus.Check("historian", SystemStatus.Level.OK, "not configured", details);
		}
		if (s.error() != null) {
			return new SystemStatus.Check("historian", SystemStatus.Level.WARN, "not readable: " + s.error(), details);
		}
		return new SystemStatus.Check("historian", SystemStatus.Level.OK,
				s.lastSuccess() == null ? "nothing to read yet" : "readable", details);
	}

	static SystemStatus.Check weatherCheck(WeatherService.Status s) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("configured", s.configured());
		details.put("lastFetch", s.forecast() == null ? null : s.forecast().fetchedAt());
		details.put("rainLogic", s.settings().active());
		if (!s.configured()) {
			return new SystemStatus.Check("openMeteo", SystemStatus.Level.OK, "no location configured", details);
		}
		if (s.error() != null) {
			return new SystemStatus.Check("openMeteo", SystemStatus.Level.WARN, "not readable: " + s.error(), details);
		}
		return new SystemStatus.Check("openMeteo", SystemStatus.Level.OK,
				s.forecast() == null ? "not read yet" : "readable", details);
	}

	/** Names no room, because {@code /status} is readable without login. */
	static SystemStatus.Check climateCheck(ClimateService.Status s) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", s.configured());
		details.put("lastSuccess", s.lastSuccess());
		if (!s.configured()) {
			return new SystemStatus.Check("sensibo", SystemStatus.Level.OK, "not configured", details);
		}
		if (s.error() != null) {
			return new SystemStatus.Check("sensibo", SystemStatus.Level.WARN, "not readable: " + s.error(), details);
		}
		long offline = s.devices().stream().filter(d -> !d.online()).count();
		details.put("devicesOffline", offline);
		if (offline > 0) {
			return new SystemStatus.Check("sensibo", SystemStatus.Level.WARN, offline + " device(s) offline", details);
		}
		return new SystemStatus.Check("sensibo", SystemStatus.Level.OK,
				s.lastSuccess() == null ? "not read yet" : "readable", details);
	}

	/** Names no calendar, address or reason, because {@code /status} is readable without login. */
	static SystemStatus.Check calendarFeedsCheck(CalendarFeeds feeds) {
		int count = feeds.feeds().size();
		long failing = feeds.failingLong();
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("feeds", count);
		details.put("notReadable", failing);
		if (count == 0) {
			return new SystemStatus.Check("calendarFeeds", SystemStatus.Level.OK, "not configured", details);
		}
		if (failing > 0) {
			return new SystemStatus.Check("calendarFeeds", SystemStatus.Level.WARN,
					failing + " feed(s) not readable for more than a day", details);
		}
		return new SystemStatus.Check("calendarFeeds", SystemStatus.Level.OK, "readable", details);
	}

	/** Names no phone, address or reason, because {@code /status} is readable without login. */
	static SystemStatus.Check presenceCheck(PresenceService.Status s) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", s.active());
		details.put("lastPhoneQuery", s.phones().lastSuccess());
		details.put("lastSensorQuery", s.sensors().lastSuccess());
		if (!s.active()) {
			return new SystemStatus.Check("presence", SystemStatus.Level.OK, "not configured", details);
		}
		List<String> problems = new ArrayList<>();
		sourceProblem("Omada controller", s.phones(), problems);
		sourceProblem("CCU-Historian", s.sensors(), problems);
		if (s.problem() != null) {
			problems.add(s.problem());
		}
		return problems.isEmpty() ? new SystemStatus.Check("presence", SystemStatus.Level.OK, "running", details)
				: new SystemStatus.Check("presence", SystemStatus.Level.WARN, String.join(" · ", problems), details);
	}

	/** Names no camera or address, because {@code /status} is readable without login. */
	static SystemStatus.Check cameraWatchCheck(CameraWatch.Status s) {
		int watched = s.cameras().size();
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", watched > 0);
		details.put("watched", watched);
		details.put("offline", s.offline());
		details.put("lastCheck", s.lastCheck());
		if (watched == 0) {
			return new SystemStatus.Check("cameraWatch", SystemStatus.Level.OK, "not configured", details);
		}
		List<String> problems = new ArrayList<>();
		if (s.offline() > 0) {
			problems.add(s.offline() + " of " + watched + " camera(s) not reachable");
		}
		if (s.omadaError() != null) {
			problems.add("Omada controller not readable");
		}
		return problems.isEmpty()
				? new SystemStatus.Check("cameraWatch", SystemStatus.Level.OK, watched + " camera(s) watched", details)
				: new SystemStatus.Check("cameraWatch", SystemStatus.Level.WARN, String.join(" · ", problems), details);
	}

	/** Names no camera, because {@code /status} is readable without login. */
	static SystemStatus.Check cameraPicturesCheck(CameraPictures pictures) {
		List<CameraPictures.CameraStatus> cameras = pictures.status();
		long covered = cameras.stream().filter(c -> c.coveredSince() != null).count();
		long failed = cameras.stream().filter(c -> c.error() != null).count();
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", pictures.configured() && !cameras.isEmpty());
		details.put("checked", cameras.size());
		details.put("covered", covered);
		details.put("withoutPicture", failed);
		if (cameras.isEmpty()) {
			return new SystemStatus.Check("cameraPictures", SystemStatus.Level.OK, "not configured", details);
		}
		List<String> problems = new ArrayList<>();
		if (!pictures.configured()) {
			problems.add("login for the cameras missing");
		}
		if (covered > 0) {
			problems.add(covered + " of " + cameras.size() + " camera(s) probably covered");
		}
		if (failed > 0) {
			problems.add("no picture of " + failed + " camera(s)");
		}
		return problems.isEmpty()
				? new SystemStatus.Check("cameraPictures", SystemStatus.Level.OK, cameras.size() + " camera(s) checked", details)
				: new SystemStatus.Check("cameraPictures", SystemStatus.Level.WARN, String.join(" · ", problems), details);
	}

	private static void sourceProblem(String name, PresenceService.SourceStatus source, List<String> problems) {
		if (source.inUse() && !source.configured()) {
			problems.add(name + " not configured");
		}
		else if (source.inUse() && source.error() != null) {
			problems.add(name + " not readable, the last state stays");
		}
	}

	static SystemStatus.Check calendarCheck(CalendarService.Status s) {
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("enabled", s.enabled());
		details.put("lastSuccess", s.lastSuccess());
		details.put("warnings", s.warnings());
		if (!s.enabled()) {
			return new SystemStatus.Check("calendar", SystemStatus.Level.OK, "not configured", details);
		}
		if (!s.warnings().isEmpty()) {
			return new SystemStatus.Check("calendar", SystemStatus.Level.WARN, String.join(" · ", s.warnings()),
					details);
		}
		return new SystemStatus.Check("calendar", SystemStatus.Level.OK,
				s.lastSuccess() == null ? "not read yet" : "readable", details);
	}

	/** The HTTP port actually used (relevant when started with port 0). */
	public int httpPort() {
		return httpConnector.getLocalPort();
	}

	/** The HTTPS port actually used (relevant when started with port 0). */
	public int httpsPort() {
		return httpsConnector.getLocalPort();
	}

	@Override
	public void close() throws Exception {
		jetty.stop();
	}

}
