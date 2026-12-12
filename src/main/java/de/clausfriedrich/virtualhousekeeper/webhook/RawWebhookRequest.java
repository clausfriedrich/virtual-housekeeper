package de.clausfriedrich.virtualhousekeeper.webhook;

import java.time.Instant;
import java.util.List;

/**
 * One webhook request exactly as it arrived, before any interpretation.
 *
 * @param receivedAt    when the housekeeper received it
 * @param camera        camera name from the path ({@code /hooks/reolink/<camera>})
 * @param remoteAddress IP address of the sender
 * @param method        HTTP method
 * @param path          request path
 * @param query         query string, {@code null} if there is none
 * @param headers       all headers in the order received, each as {@code [name, value]}
 * @param body          the body, at most {@link ReolinkWebhookServlet#MAX_BODY_BYTES} bytes
 * @param bodyBytes     total size of the body in bytes, also when it was cut off
 */
public record RawWebhookRequest(Instant receivedAt, String camera, String remoteAddress, String method, String path,
		String query, List<List<String>> headers, byte[] body, long bodyBytes) {

	/** Whether the body was longer than what was kept. */
	public boolean truncated() {
		return bodyBytes > body.length;
	}

}
