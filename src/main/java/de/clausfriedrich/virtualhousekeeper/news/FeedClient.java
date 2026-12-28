package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.zip.GZIPInputStream;

/** Fetches a feed with HTTP GET, without login; conditionally if the server gave an ETag or a change time. */
final class FeedClient implements AutoCloseable {

	/** Where the service gets the feeds from; replaced in tests. */
	interface Source {

		/**
		 * @param etag         of the last answer, {@code null} if unknown
		 * @param lastModified of the last answer, {@code null} if unknown
		 * @throws IllegalStateException with a short reason if the feed cannot be fetched
		 */
		Response fetch(String url, String etag, String lastModified);

	}

	/** @param body {@code null} if the feed has not changed (HTTP 304) */
	record Response(byte[] body, String etag, String lastModified) {
	}

	static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);

	/** For the whole answer: the timeout of the HTTP client ends with the headers. */
	static final Duration TIMEOUT = Duration.ofSeconds(30);

	static final int MAX_BYTES = 10 * 1024 * 1024;

	private final HttpClient http = HttpClient.newBuilder()
		.connectTimeout(CONNECT_TIMEOUT)
		.followRedirects(HttpClient.Redirect.NORMAL)
		.build();

	private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

	private final String userAgent;

	private final Duration timeout;

	FeedClient(String version) {
		this(version, TIMEOUT);
	}

	FeedClient(String version, Duration timeout) {
		this.userAgent = "virtual-housekeeper/" + version + " (feed reader)";
		this.timeout = timeout;
	}

	/** @throws IllegalStateException with a short reason if the feed cannot be fetched */
	Response fetch(String url, String etag, String lastModified) {
		Future<Response> answer = threads.submit(() -> get(url, etag, lastModified));
		try {
			return answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (TimeoutException e) {
			throw new IllegalStateException("no complete answer within " + timeout.toSeconds() + " s", e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted", e);
		}
		catch (ExecutionException e) {
			Throwable cause = e.getCause();
			if (cause instanceof IllegalStateException s) {
				throw s;
			}
			throw new IllegalStateException("not reachable (" + cause.getClass().getSimpleName()
					+ (cause.getMessage() == null ? "" : ": " + cause.getMessage()) + ")", cause);
		}
		finally {
			answer.cancel(true);
		}
	}

	private Response get(String url, String etag, String lastModified) throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
			.timeout(timeout)
			.header("User-Agent", userAgent)
			.header("Accept", "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.9, */*;q=0.5");
		if (etag != null) {
			request.header("If-None-Match", etag);
		}
		if (lastModified != null) {
			request.header("If-Modified-Since", lastModified);
		}
		HttpResponse<InputStream> r = http.send(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
		try (InputStream body = r.body()) {
			String newEtag = r.headers().firstValue("ETag").orElse(null);
			String newModified = r.headers().firstValue("Last-Modified").orElse(null);
			if (r.statusCode() == 304) {
				return new Response(null, newEtag == null ? etag : newEtag, newModified == null ? lastModified : newModified);
			}
			if (r.statusCode() != 200) {
				throw new IllegalStateException("HTTP " + r.statusCode());
			}
			// Not asked for, but some servers compress anyway.
			boolean gzip = r.headers().firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
			byte[] bytes = (gzip ? new GZIPInputStream(body) : body).readNBytes(MAX_BYTES + 1);
			if (bytes.length > MAX_BYTES) {
				throw new IllegalStateException("larger than " + MAX_BYTES / 1024 / 1024 + " MB");
			}
			return new Response(bytes, newEtag, newModified);
		}
	}

	@Override
	public void close() {
		threads.shutdownNow();
		http.shutdownNow();
	}

}
