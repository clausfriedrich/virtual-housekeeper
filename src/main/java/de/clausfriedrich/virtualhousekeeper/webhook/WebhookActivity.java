package de.clausfriedrich.virtualhousekeeper.webhook;

import java.time.Instant;

/**
 * What the status endpoint needs to know about the webhook endpoint: whether its server runs and
 * when the last camera request arrived. Written by the webhook server, read by the status endpoint.
 */
public final class WebhookActivity {

	private volatile boolean running;

	private volatile Instant lastRequest;

	/** Whether the webhook server accepts requests. */
	public boolean running() {
		return running;
	}

	/** When the last request with a valid camera path arrived, {@code null} if none since the start. */
	public Instant lastRequest() {
		return lastRequest;
	}

	void running(boolean running) {
		this.running = running;
	}

	void requestReceived(Instant time) {
		lastRequest = time;
	}

}
