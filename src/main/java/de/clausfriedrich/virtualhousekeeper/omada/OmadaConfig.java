package de.clausfriedrich.virtualhousekeeper.omada;

import java.net.URI;
import java.util.Map;

/**
 * Access to the Open API of the Omada controller (mode "Client"), read from environment variables:
 * <ul>
 * <li>{@code OMADA_URL}: address of the controller, e.g. {@code https://omada.example}; without it no
 * phones are looked for</li>
 * <li>{@code OMADA_ID}: Omada ID of the controller</li>
 * <li>{@code OMADA_CLIENT_ID}, {@code OMADA_CLIENT_SECRET}: the application created for the Open API</li>
 * <li>{@code OMADA_SITE}: name of the site; only needed if the controller has several</li>
 * </ul>
 *
 * @param url base address without trailing slash; {@code null} when disabled
 */
public record OmadaConfig(URI url, String omadaId, String clientId, String clientSecret, String site) {

	public static final String ENV_URL = "OMADA_URL";
	public static final String ENV_ID = "OMADA_ID";
	public static final String ENV_CLIENT_ID = "OMADA_CLIENT_ID";
	public static final String ENV_CLIENT_SECRET = "OMADA_CLIENT_SECRET";
	public static final String ENV_SITE = "OMADA_SITE";

	/** @throws IllegalArgumentException if the address is invalid or a value is missing */
	public static OmadaConfig fromEnvironment(Map<String, String> env) {
		String url = blankToNull(env.get(ENV_URL));
		if (url == null) {
			return new OmadaConfig(null, null, null, null, null);
		}
		URI uri;
		try {
			uri = URI.create(url.replaceAll("/+$", ""));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException(ENV_URL + " is not a valid address: " + url);
		}
		if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme()) || uri.getHost() == null) {
			throw new IllegalArgumentException(ENV_URL + " must start with http:// or https:// and name a host.");
		}
		return new OmadaConfig(uri, required(env, ENV_ID), required(env, ENV_CLIENT_ID),
				required(env, ENV_CLIENT_SECRET), blankToNull(env.get(ENV_SITE)));
	}

	public boolean enabled() {
		return url != null;
	}

	private static String required(Map<String, String> env, String name) {
		String value = blankToNull(env.get(name));
		if (value == null) {
			throw new IllegalArgumentException(name + " must be set together with " + ENV_URL + ".");
		}
		return value;
	}

	private static String blankToNull(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

	/** Never print the ids and the secret. */
	@Override
	public String toString() {
		return enabled() ? "OmadaConfig[url=" + url + ", site=" + (site == null ? "-" : site) + ", secret=***]"
				: "OmadaConfig[disabled]";
	}

}
