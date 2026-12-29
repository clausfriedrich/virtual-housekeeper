package de.clausfriedrich.virtualhousekeeper.news;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.zip.GZIPInputStream;

/**
 * HTTP GET for feeds and article pages, without login and cookies. Feeds are fetched conditionally if the server gave
 * an ETag or a change time.
 */
public final class FeedClient implements AutoCloseable {

	/** Where the service gets the feeds from; replaced in tests. */
	interface Source {

		/**
		 * @param etag         of the last answer, {@code null} if unknown
		 * @param lastModified of the last answer, {@code null} if unknown
		 * @throws IllegalStateException with a short reason if the feed cannot be fetched
		 */
		Response fetch(String url, String etag, String lastModified);

	}

	/** Where the article fetcher gets pages from; replaced in tests. */
	interface Pages {

		/**
		 * One request; redirects are not followed, so that robots.txt can be asked for each address.
		 *
		 * @throws IllegalStateException with a short reason if there is no answer
		 */
		Page fetch(URI uri);

	}

	/** @param body {@code null} if the feed has not changed (HTTP 304) */
	public record Response(byte[] body, String etag, String lastModified) {
	}

	/**
	 * @param charset    from the header, {@code null} if it names none
	 * @param location   target of a redirect, else {@code null}
	 * @param retryAfter in seconds as sent by the server, else {@code null}
	 */
	record Page(int status, byte[] body, String charset, String location, String retryAfter) {
	}

	static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);

	/** For the whole answer: the timeout of the HTTP client ends with the headers. */
	static final Duration TIMEOUT = Duration.ofSeconds(30);

	static final int MAX_BYTES = 10 * 1024 * 1024;

	private final HttpClient feeds = client(HttpClient.Redirect.NORMAL);

	private final HttpClient pages = client(HttpClient.Redirect.NEVER);

	private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

	private final String userAgent;

	private final Duration timeout;

	/** Which addresses article links may lead to. */
	private final Predicate<String> publicHost;

	public FeedClient(String version) {
		this(version, TIMEOUT, FeedClient::isPublic);
	}

	FeedClient(String version, Duration timeout, Predicate<String> publicHost) {
		this.userAgent = RobotsRules.AGENT + "/" + version + " (feed reader)";
		this.timeout = timeout;
		this.publicHost = publicHost;
	}

	private static HttpClient client(HttpClient.Redirect redirect) {
		return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(redirect).build();
	}

	/** @throws IllegalStateException with a short reason if the feed cannot be fetched */
	public Response fetch(String url, String etag, String lastModified) {
		return limited(() -> {
			HttpRequest.Builder request = request(URI.create(url), "application/rss+xml, application/atom+xml, "
					+ "application/xml;q=0.9, text/xml;q=0.9, */*;q=0.5");
			if (etag != null) {
				request.header("If-None-Match", etag);
			}
			if (lastModified != null) {
				request.header("If-Modified-Since", lastModified);
			}
			HttpResponse<InputStream> r = feeds.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
			try (InputStream body = r.body()) {
				String newEtag = r.headers().firstValue("ETag").orElse(null);
				String newModified = r.headers().firstValue("Last-Modified").orElse(null);
				if (r.statusCode() == 304) {
					return new Response(null, newEtag == null ? etag : newEtag,
							newModified == null ? lastModified : newModified);
				}
				if (r.statusCode() != 200) {
					throw new IllegalStateException("HTTP " + r.statusCode());
				}
				return new Response(read(body, r.headers()), newEtag, newModified);
			}
		});
	}

	/**
	 * Fetches a page once, without following a redirect.
	 *
	 * @throws IllegalStateException with a short reason if there is no answer or the address is not public
	 */
	Page fetchPage(URI uri) {
		boolean http = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
		if (!http || uri.getHost() == null || uri.getUserInfo() != null) {
			throw new IllegalStateException("not a web address");
		}
		return limited(() -> {
			if (!publicHost.test(uri.getHost())) {
				throw new IllegalStateException("the address leads into the home network");
			}
			HttpResponse<InputStream> r = pages.send(request(uri, "text/html, application/xhtml+xml, */*;q=0.5").build(),
					HttpResponse.BodyHandlers.ofInputStream());
			try (InputStream body = r.body()) {
				HttpHeaders h = r.headers();
				return new Page(r.statusCode(), r.statusCode() == 200 ? read(body, h) : new byte[0],
						charset(h.firstValue("Content-Type").orElse("")), h.firstValue("Location").orElse(null),
						h.firstValue("Retry-After").orElse(null));
			}
		});
	}

	private HttpRequest.Builder request(URI uri, String accept) {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(timeout).GET();
		Map.of("User-Agent", userAgent, "Accept", accept).forEach(request::header);
		return request;
	}

	private static byte[] read(InputStream body, HttpHeaders headers) throws IOException {
		// Not asked for, but some servers compress anyway.
		boolean gzip = headers.firstValue("Content-Encoding").orElse("").equalsIgnoreCase("gzip");
		byte[] bytes = (gzip ? new GZIPInputStream(body) : body).readNBytes(MAX_BYTES + 1);
		if (bytes.length > MAX_BYTES) {
			throw new IllegalStateException("larger than " + MAX_BYTES / 1024 / 1024 + " MB");
		}
		return bytes;
	}

	private static String charset(String contentType) {
		for (String part : contentType.split(";")) {
			String p = part.strip().replace("\"", "");
			if (p.regionMatches(true, 0, "charset=", 0, 8)) {
				String name = p.substring(8).strip();
				try {
					return Charset.isSupported(name) ? name : null;
				}
				catch (IllegalArgumentException e) {
					return null;
				}
			}
		}
		return null;
	}

	/** Runs the request with a limit for the whole answer. */
	private <T> T limited(Callable<T> request) {
		Future<T> answer = threads.submit(request);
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

	/**
	 * Links come from the feeds. One that leads to a device in the home network is not opened, because even a GET can
	 * switch something there.
	 */
	static boolean isPublic(String host) {
		try {
			for (InetAddress a : InetAddress.getAllByName(host)) {
				boolean uniqueLocal = a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc;
				if (a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()
						|| a.isMulticastAddress() || uniqueLocal) {
					return false;
				}
			}
			return true;
		}
		catch (UnknownHostException e) {
			return true; // the request itself says what is wrong, or a proxy knows the name
		}
	}

	@Override
	public void close() {
		threads.shutdownNow();
		feeds.shutdownNow();
		pages.shutdownNow();
	}

}
