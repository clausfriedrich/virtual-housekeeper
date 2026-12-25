package de.clausfriedrich.virtualhousekeeper.phone;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends messages over <a href="https://pushover.net/api">Pushover</a> from a thread of its own, one
 * after the other. If Pushover cannot be reached or reports a fault of its own, a message is tried
 * {@value #ATTEMPTS} times, then dropped with a warning in the log; a message that Pushover rejects
 * is not repeated. Messages still waiting when the housekeeper stops are lost.
 */
public final class Pushover implements PhoneMessages, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(Pushover.class);

	private static final URI API = URI.create("https://api.pushover.net/1/messages.json");

	static final int ATTEMPTS = 5;

	private static final Duration RETRY_AFTER = Duration.ofMinutes(1);

	/** Longest message Pushover accepts, in characters. */
	static final int MAX_LENGTH = 1024;

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final PushoverConfig config;

	private final URI api;

	private final Duration retryAfter;

	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

	private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread thread = new Thread(r, "pushover");
		thread.setDaemon(true);
		return thread;
	});

	public Pushover(PushoverConfig config) {
		this(config, API, RETRY_AFTER);
	}

	Pushover(PushoverConfig config, URI api, Duration retryAfter) {
		this.config = config;
		this.api = api;
		this.retryAfter = retryAfter;
	}

	@Override
	public void send(Instant time, String text) {
		schedule(time, text, 1, Duration.ZERO);
	}

	/**
	 * Sends a message at once and waits for the answer, for the test button.
	 *
	 * @throws IOException with a message for the admin if it was not accepted
	 */
	public void sendNow(Instant time, String text) throws IOException {
		post(time, text);
	}

	private void schedule(Instant time, String text, int attempt, Duration delay) {
		try {
			executor.schedule(() -> attempt(time, text, attempt), delay.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (RejectedExecutionException e) {
			log.debug("Message to the phone not sent, the housekeeper is stopping");
		}
	}

	private void attempt(Instant time, String text, int attempt) {
		try {
			post(time, text);
			log.debug("Message sent to the phone: {}", text);
		}
		catch (RejectedException e) {
			log.warn("Message to the phone '{}' not sent: {}", text, e.getMessage());
		}
		catch (IOException e) {
			if (attempt < ATTEMPTS) {
				log.info("Message to the phone not sent yet (attempt {} of {}): {}", attempt, ATTEMPTS, e.getMessage());
				schedule(time, text, attempt + 1, retryAfter);
			}
			else {
				log.warn("Message to the phone '{}' given up after {} attempts: {}", text, ATTEMPTS, e.getMessage());
			}
		}
		catch (RuntimeException e) {
			log.warn("Message to the phone '{}' not sent", text, e);
		}
	}

	private void post(Instant time, String text) throws IOException {
		String message = text.codePointCount(0, text.length()) <= MAX_LENGTH ? text
				: text.substring(0, text.offsetByCodePoints(0, MAX_LENGTH));
		String body = "token=" + encode(config.token()) + "&user=" + encode(config.user()) + "&message="
				+ encode(message) + "&timestamp=" + time.getEpochSecond();
		HttpRequest request = HttpRequest.newBuilder(api)
			.timeout(Duration.ofSeconds(20))
			.header("Content-Type", "application/x-www-form-urlencoded")
			.POST(HttpRequest.BodyPublishers.ofString(body))
			.build();
		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RejectedException("interrupted");
		}
		catch (IOException e) {
			throw new IOException("Pushover cannot be reached (" + e.getClass().getSimpleName()
					+ (e.getMessage() == null ? "" : ": " + e.getMessage()) + ")", e);
		}
		int status = response.statusCode();
		if (status == 200) {
			return;
		}
		if (status >= 400 && status < 500) {
			throw new RejectedException("Pushover rejected it (HTTP " + status + ")" + errors(response.body()));
		}
		throw new IOException("Pushover answered with HTTP " + status);
	}

	/** The reasons in the answer, e.g. {@code : application token is invalid}. */
	private static String errors(String body) {
		List<String> errors = new ArrayList<>();
		try {
			for (JsonNode error : JSON.readTree(body).path("errors")) {
				errors.add(error.asString(""));
			}
		}
		catch (JacksonException e) {
			return "";
		}
		return errors.isEmpty() ? "" : ": " + String.join(", ", errors);
	}

	private static String encode(String s) {
		return URLEncoder.encode(s, StandardCharsets.UTF_8);
	}

	@Override
	public void close() {
		executor.shutdownNow();
		http.shutdownNow();
	}

	/** Sending the same message again would not help. */
	private static final class RejectedException extends IOException {

		private static final long serialVersionUID = 1L;

		RejectedException(String message) {
			super(message);
		}

	}

}
