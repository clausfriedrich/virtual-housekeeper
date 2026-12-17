package de.clausfriedrich.virtualhousekeeper.webhook;

import java.time.Clock;
import java.time.ZoneId;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.eclipse.jetty.ee11.servlet.ServletContextHandler;
import org.eclipse.jetty.ee11.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraDetection;

/**
 * Plain HTTP server for camera webhooks on its own port (see {@link WebhookConfig}).
 * <ul>
 * <li>{@code POST /hooks/reolink/<camera>}: see {@link ReolinkWebhookServlet}</li>
 * </ul>
 * Every request must carry the camera's key in the URL (see {@link ReolinkWebhookServlet}). The
 * endpoint is plain HTTP for the home network only and must not be published through the Cloudflare
 * Tunnel or a reverse proxy.
 */
public final class WebhookServer implements AutoCloseable {

	public static final String REOLINK_PATH = "/hooks/reolink";

	private static final Logger log = LoggerFactory.getLogger(WebhookServer.class);

	private final Server jetty;

	private final ServerConnector connector;

	private final RawWebhookLog rawLog;

	private final WebhookActivity activity;

	private WebhookServer(Server jetty, ServerConnector connector, RawWebhookLog rawLog, WebhookActivity activity) {
		this.jetty = jetty;
		this.connector = connector;
		this.rawLog = rawLog;
		this.activity = activity;
	}

	/**
	 * Opens the raw log and starts Jetty.
	 *
	 * @param activity notes whether the server runs and when the last request arrived
	 * @param keys     checks the key of each request
	 * @throws Exception if the log cannot be opened or Jetty cannot start, e.g. because the port is in use
	 */
	public static WebhookServer start(WebhookConfig config, Clock clock, ZoneId zone, Consumer<CameraDetection> sink,
			BooleanSupplier rawLogEnabled, WebhookActivity activity, WebhookKeys keys) throws Exception {
		RawWebhookLog rawLog = new RawWebhookLog(config.logFile(), RawWebhookLog.DEFAULT_LIMIT_BYTES,
				RawWebhookLog.DEFAULT_FILE_COUNT, zone);

		Server jetty = new Server();
		ServerConnector connector = new ServerConnector(jetty);
		connector.setHost(config.bindAddress());
		connector.setPort(config.port());
		jetty.addConnector(connector);

		ServletContextHandler context = new ServletContextHandler();
		context.setContextPath("/");
		context.addServlet(new ServletHolder(new ReolinkWebhookServlet(rawLog, clock, sink, rawLogEnabled, activity, keys)), REOLINK_PATH + "/*");
		jetty.setHandler(context);
		try {
			jetty.start();
		}
		catch (Exception e) {
			jetty.stop();
			rawLog.close();
			throw e;
		}
		activity.running(true);
		log.info("Webhook endpoint listening on http://{}:{}{}/<camera>?key=<key>, raw log {}", config.bindAddress(),
				connector.getLocalPort(), REOLINK_PATH, config.logFile());
		return new WebhookServer(jetty, connector, rawLog, activity);
	}

	/** The port actually used (relevant when started with port 0). */
	public int port() {
		return connector.getLocalPort();
	}

	/** Stops accepting requests, then writes what is still queued and closes the log. */
	@Override
	public void close() throws Exception {
		activity.running(false);
		try {
			jetty.stop();
		}
		finally {
			rawLog.close();
		}
	}

}
