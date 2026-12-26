package de.clausfriedrich.virtualhousekeeper.omada;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import de.clausfriedrich.virtualhousekeeper.presence.ConnectedDevices;
import de.clausfriedrich.virtualhousekeeper.presence.MacAddress;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the connected devices of a site over the Open API of the Omada controller; it only reads.
 * The paths are those of the "Online API Document" of controller version 6.2.14:
 * {@code GET /openapi/v1/{omadacId}/sites} and {@code GET /openapi/v1/{omadacId}/sites/{siteId}/clients}.
 * <p>
 * The access token is fetched again {@link #RENEW_BEFORE} before it ends, and once more if the
 * controller rejects a call. TLS certificates are checked, redirects are not followed, so that the
 * secret never goes to another host. Not thread-safe: use it from one thread.
 */
public final class OmadaClient implements ConnectedDevices {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final Duration TIMEOUT = Duration.ofSeconds(15);

	/** Validity of a token if the answer does not name it. */
	static final Duration DEFAULT_VALIDITY = Duration.ofHours(2);

	static final Duration RENEW_BEFORE = Duration.ofMinutes(10);

	/** Largest page the API gives. */
	static final int PAGE_SIZE = 1000;

	/** Ends a paging that never reaches the total. */
	private static final int MAX_PAGES = 20;

	private final OmadaConfig config;

	private final Clock clock;

	private final HttpClient http;

	private String token;

	private Instant renewAt;

	private String siteId;

	public OmadaClient(OmadaConfig config, Clock clock) {
		if (!config.enabled()) {
			throw new IllegalArgumentException("The Omada controller is not configured.");
		}
		this.config = config;
		this.clock = clock;
		this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
	}

	@Override
	public Set<String> macs() {
		if (siteId == null) {
			siteId = findSite();
		}
		List<JsonNode> clients;
		try {
			clients = pages("/sites/" + encode(siteId) + "/clients");
		}
		catch (OmadaException e) {
			// The site may have been created anew: look it up again next time.
			siteId = null;
			throw e;
		}
		Set<String> macs = new LinkedHashSet<>();
		for (JsonNode c : clients) {
			// "active": whether the client is online; without the field being in the list counts.
			if (c.path("mac").isString() && c.path("active").asBoolean(true)) {
				MacAddress.parse(c.path("mac").asString()).ifPresent(macs::add);
			}
		}
		return macs;
	}

	private String findSite() {
		List<JsonNode> sites = pages("/sites");
		List<String> names = new ArrayList<>();
		for (JsonNode s : sites) {
			String name = s.path("name").asString("");
			names.add(name);
			if (config.site() != null && config.site().equalsIgnoreCase(name)) {
				return id(s);
			}
		}
		if (config.site() == null && sites.size() == 1) {
			return id(sites.get(0));
		}
		throw new OmadaException(sites.isEmpty() ? "the application may see no site"
				: OmadaConfig.ENV_SITE + " must name one of the sites " + names);
	}

	private static String id(JsonNode site) {
		String id = site.path("siteId").asString("");
		if (id.isEmpty()) {
			throw new OmadaException("the site has no siteId");
		}
		return id;
	}

	/** All entries of a paged list. An answer without the list is an error, never "nobody there". */
	private List<JsonNode> pages(String path) {
		List<JsonNode> all = new ArrayList<>();
		for (int page = 1; page <= MAX_PAGES; page++) {
			JsonNode result = get(path + "?page=" + page + "&pageSize=" + PAGE_SIZE);
			JsonNode data = result.path("data");
			if (!data.isArray()) {
				throw new OmadaException("answer without a list");
			}
			data.forEach(all::add);
			if (data.isEmpty() || all.size() >= result.path("totalRows").asLong(0)) {
				return all;
			}
		}
		throw new OmadaException("the list does not end");
	}

	private JsonNode get(String path) {
		boolean fresh = token == null || !clock.instant().isBefore(renewAt);
		if (fresh) {
			login();
		}
		try {
			return result(call(path));
		}
		catch (Rejected e) {
			token = null;
			if (fresh) {
				throw e;
			}
			login();
			return result(call(path));
		}
	}

	private HttpRequest call(String path) {
		return HttpRequest.newBuilder(URI.create(config.url() + "/openapi/v1/" + encode(config.omadaId()) + path))
			.timeout(TIMEOUT)
			.header("Authorization", "AccessToken=" + token)
			.GET()
			.build();
	}

	private void login() {
		token = null;
		Map<String, String> body = new LinkedHashMap<>();
		body.put("omadacId", config.omadaId());
		body.put("client_id", config.clientId());
		body.put("client_secret", config.clientSecret());
		JsonNode result = result(HttpRequest
			.newBuilder(URI.create(config.url() + "/openapi/authorize/token?grant_type=client_credentials"))
			.timeout(TIMEOUT)
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8))
			.build());
		String value = result.path("accessToken").asString("");
		if (value.isEmpty()) {
			throw new OmadaException("no access token in the answer");
		}
		long seconds = result.path("expiresIn").asLong(0);
		Duration validity = seconds > 0 ? Duration.ofSeconds(seconds) : DEFAULT_VALIDITY;
		renewAt = clock.instant().plus(validity.compareTo(RENEW_BEFORE.multipliedBy(2)) > 0
				? validity.minus(RENEW_BEFORE) : validity.dividedBy(2));
		token = value;
	}

	/** Sends the request and returns {@code result} of the answer. */
	private JsonNode result(HttpRequest request) {
		HttpResponse<String> response;
		try {
			response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		catch (IOException e) {
			// The message of the exception can hold the address; it is only kept as cause.
			throw new OmadaException("not reachable (" + e.getClass().getSimpleName() + ")", e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new OmadaException("interrupted", e);
		}
		int status = response.statusCode();
		if (status == 401 || status == 403) {
			throw new Rejected("access denied (HTTP " + status + ")");
		}
		if (status != 200) {
			throw new OmadaException("HTTP " + status + (status / 100 == 3
					? ", a redirect: set " + OmadaConfig.ENV_URL + " to the final address" : ""));
		}
		JsonNode root;
		try {
			root = JSON.readTree(response.body());
		}
		catch (JacksonException e) {
			throw new OmadaException("answer is not JSON");
		}
		if (!root.path("errorCode").isNumber()) {
			throw new OmadaException("answer without errorCode");
		}
		int code = root.path("errorCode").asInt();
		if (code != 0) {
			throw new Rejected(String.format(Locale.ROOT, "error %d: %s", code, root.path("msg").asString("")));
		}
		return root.path("result");
	}

	private static String encode(String part) {
		return URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/** The controller answered, but refused the call, e.g. because the token ended. */
	private static final class Rejected extends OmadaException {

		private static final long serialVersionUID = 1L;

		Rejected(String message) {
			super(message);
		}

	}

}
