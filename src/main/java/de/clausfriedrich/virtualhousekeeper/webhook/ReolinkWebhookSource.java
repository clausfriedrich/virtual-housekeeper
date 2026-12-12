package de.clausfriedrich.virtualhousekeeper.webhook;

import java.time.Clock;
import java.time.ZoneId;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import de.clausfriedrich.virtualhousekeeper.cameras.CameraDetection;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraEventSource;

/** The Reolink webhook as a {@link CameraEventSource}: starts the {@link WebhookServer}. */
public final class ReolinkWebhookSource implements CameraEventSource {

	private final WebhookConfig config;

	private final Clock clock;

	private final ZoneId zone;

	private final BooleanSupplier rawLogEnabled;

	private WebhookServer server;

	/**
	 * @param rawLogEnabled asked for every request: whether it goes to the raw log
	 */
	public ReolinkWebhookSource(WebhookConfig config, Clock clock, ZoneId zone, BooleanSupplier rawLogEnabled) {
		this.config = config;
		this.clock = clock;
		this.zone = zone;
		this.rawLogEnabled = rawLogEnabled;
	}

	@Override
	public void start(Consumer<CameraDetection> sink) throws Exception {
		server = WebhookServer.start(config, clock, zone, sink, rawLogEnabled);
	}

	@Override
	public void close() throws Exception {
		if (server != null) {
			server.close();
		}
	}

}
