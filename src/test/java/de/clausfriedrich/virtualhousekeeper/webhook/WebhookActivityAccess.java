package de.clausfriedrich.virtualhousekeeper.webhook;

import java.time.Instant;

/** Lets tests of other packages set what the webhook server would set. */
public final class WebhookActivityAccess {

	private final WebhookActivity activity = new WebhookActivity();

	private WebhookActivityAccess() {
	}

	public static WebhookActivityAccess create() {
		return new WebhookActivityAccess();
	}

	public WebhookActivity activity() {
		return activity;
	}

	public void running(boolean running) {
		activity.running(running);
	}

	public void requestReceived(Instant time) {
		activity.requestReceived(time);
	}

}
