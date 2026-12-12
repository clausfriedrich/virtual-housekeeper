package de.clausfriedrich.virtualhousekeeper.ccu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Manual test of the event registration ("push") at a real CCU over XML-RPC. It starts a small
 * XML-RPC server as callback, registers it with {@code init} at each interface, prints the events
 * that arrive and always deregisters again. It only runs when {@code CCU_XMLRPC_HOST} is set.
 *
 * <p>Environment variables:
 * <ul>
 * <li>{@code CCU_XMLRPC_HOST}: host name or IP of the CCU itself, not of a proxy in front of it</li>
 * <li>{@code CCU_USER}, {@code CCU_PASSWORD}: CCU user (sent as HTTP Basic authentication)</li>
 * <li>{@code CCU_CALLBACK_HOST}: IP of this computer as the CCU can reach it</li>
 * <li>{@code CCU_CALLBACK_PORT}: optional, port of the callback server, default 8767</li>
 * <li>{@code CCU_EVENT_SECONDS}: optional, how long to wait for events, default 60</li>
 * <li>{@code CCU_INTERFACES}: optional, default {@code BidCos-RF:2001,HmIP-RF:2010}</li>
 * </ul>
 *
 * <p>Run: {@code mvn test -Dtest=CcuXmlRpcEventTest}, and switch a light while it waits.
 */
@EnabledIfEnvironmentVariable(named = "CCU_XMLRPC_HOST", matches = ".+")
class CcuXmlRpcEventTest {

	private static final String INTERFACE_ID_PREFIX = "vh-test-";

	/** Events per interface id, counted by the callback server. */
	private final Map<String, AtomicInteger> events = new ConcurrentHashMap<>();
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

	@Test
	void receivesEventsFromEachInterface() throws Exception {
		String host = System.getenv("CCU_XMLRPC_HOST");
		String callbackHost = require("CCU_CALLBACK_HOST");
		int callbackPort = Integer.parseInt(env("CCU_CALLBACK_PORT", "8767"));
		int seconds = Integer.parseInt(env("CCU_EVENT_SECONDS", "60"));
		String callbackUrl = "http://" + callbackHost + ":" + callbackPort;

		Map<String, Integer> interfaces = new LinkedHashMap<>();
		for (String entry : env("CCU_INTERFACES", "BidCos-RF:2001,HmIP-RF:2010").split(",")) {
			String[] parts = entry.trim().split(":");
			interfaces.put(parts[0], Integer.parseInt(parts[1]));
		}

		HttpServer server = HttpServer.create(new InetSocketAddress(callbackPort), 0);
		server.createContext("/", this::handleCallback);
		server.start();
		System.out.println("Callback server listening on port " + callbackPort + ", announced as " + callbackUrl);

		List<String> registered = new ArrayList<>();
		try {
			for (Map.Entry<String, Integer> entry : interfaces.entrySet()) {
				String interfaceId = INTERFACE_ID_PREFIX + entry.getKey();
				events.put(interfaceId, new AtomicInteger());
				call(host, entry.getValue(), "init", callbackUrl, interfaceId);
				registered.add(entry.getKey());
				System.out.println("Registered at " + entry.getKey() + " (port " + entry.getValue() + ")");
			}
			System.out.println("Waiting " + seconds + " s for events. Switch a light now.");
			Thread.sleep(seconds * 1000L);
		}
		finally {
			for (String name : registered) {
				try {
					// An empty interface id ends the registration.
					call(host, interfaces.get(name), "init", callbackUrl, "");
					System.out.println("Deregistered at " + name);
				}
				catch (Exception e) {
					System.out.println("Deregistering at " + name + " failed: " + e.getMessage());
				}
			}
			server.stop(0);
		}

		for (String name : interfaces.keySet()) {
			int count = events.get(INTERFACE_ID_PREFIX + name).get();
			System.out.println(name + ": " + count + " events");
			assertTrue(count > 0, "No events from " + name + " within " + seconds + " s");
		}
	}

	// --- callback server -----------------------------------------------------------------------

	private void handleCallback(HttpExchange exchange) throws IOException {
		try (exchange) {
			byte[] body;
			try (InputStream in = exchange.getRequestBody()) {
				body = in.readAllBytes();
			}
			String response;
			try {
				Element call = parse(body).getDocumentElement();
				String method = text(child(call, "methodName"));
				List<Object> params = params(call);
				response = success(handle(method, params));
			}
			catch (Exception e) {
				System.out.println("Cannot handle callback: " + e);
				response = success("");
			}
			byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().set("Content-Type", "text/xml; charset=UTF-8");
			exchange.sendResponseHeaders(200, bytes.length);
			try (OutputStream out = exchange.getResponseBody()) {
				out.write(bytes);
			}
		}
	}

	/** Answers a call from the CCU; returns the XML of the result value. */
	@SuppressWarnings("unchecked")
	private String handle(String method, List<Object> params) {
		switch (method) {
			case "event" -> {
				event(params);
				return "<string></string>";
			}
			case "system.multicall" -> {
				StringBuilder results = new StringBuilder("<array><data>");
				for (Object item : (List<Object>) params.get(0)) {
					Map<String, Object> call = (Map<String, Object>) item;
					String result = handle(String.valueOf(call.get("methodName")), (List<Object>) call.get("params"));
					results.append("<value><array><data><value>").append(result).append("</value></data></array></value>");
				}
				return results.append("</data></array>").toString();
			}
			case "listDevices" -> {
				// We keep no device list, so the CCU may send all devices via newDevices.
				return "<array><data></data></array>";
			}
			case "system.listMethods" -> {
				return "<array><data><value>event</value><value>system.multicall</value><value>listDevices</value>"
						+ "<value>newDevices</value><value>deleteDevices</value><value>system.listMethods</value></data></array>";
			}
			default -> {
				// newDevices, deleteDevices, updateDevice, ...: not needed for this test.
				return "<string></string>";
			}
		}
	}

	private void event(List<Object> params) {
		String interfaceId = String.valueOf(params.get(0));
		AtomicInteger counter = events.get(interfaceId);
		if (counter != null) {
			counter.incrementAndGet();
		}
		System.out.printf("%s  %-22s %-28s %-24s %s%n", LocalTime.now().truncatedTo(ChronoUnit.SECONDS),
				interfaceId, params.get(1), params.get(2), params.get(3));
	}

	// --- XML-RPC client --------------------------------------------------------------------------

	private void call(String host, int port, String method, String... params) throws Exception {
		StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?><methodCall><methodName>")
				.append(method).append("</methodName><params>");
		for (String param : params) {
			xml.append("<param><value><string>").append(escape(param)).append("</string></value></param>");
		}
		xml.append("</params></methodCall>");

		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + "/"))
				.timeout(Duration.ofSeconds(30))
				.header("Content-Type", "text/xml")
				.POST(HttpRequest.BodyPublishers.ofString(xml.toString(), StandardCharsets.UTF_8));
		String user = System.getenv("CCU_USER");
		if (user != null && !user.isBlank()) {
			String credentials = user + ":" + env("CCU_PASSWORD", "");
			request.header("Authorization",
					"Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
		}
		HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
		assertEquals(200, response.statusCode(), method + " at port " + port + ": HTTP " + response.statusCode()
				+ (response.statusCode() == 401 ? " (user or password rejected, or user lacks the rights)" : ""));
		Element root = parse(response.body()).getDocumentElement();
		Element fault = child(root, "fault");
		if (fault != null) {
			throw new AssertionError(method + " at port " + port + " failed: " + value(child(fault, "value")));
		}
	}

	// --- XML-RPC values --------------------------------------------------------------------------

	private static Document parse(byte[] xml) throws Exception {
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
		factory.setExpandEntityReferences(false);
		return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
	}

	private static List<Object> params(Element call) {
		List<Object> result = new ArrayList<>();
		Element params = child(call, "params");
		if (params != null) {
			for (Element param : children(params, "param")) {
				result.add(value(child(param, "value")));
			}
		}
		return result;
	}

	/** Decodes an XML-RPC value; a value without type element is a string. */
	private static Object value(Element value) {
		List<Element> typed = children(value, null);
		if (typed.isEmpty()) {
			return text(value);
		}
		Element type = typed.get(0);
		return switch (type.getTagName()) {
			case "i4", "int" -> Integer.parseInt(text(type).trim());
			case "double" -> Double.parseDouble(text(type).trim());
			case "boolean" -> "1".equals(text(type).trim());
			case "array" -> {
				List<Object> list = new ArrayList<>();
				for (Element item : children(child(type, "data"), "value")) {
					list.add(value(item));
				}
				yield list;
			}
			case "struct" -> {
				Map<String, Object> map = new LinkedHashMap<>();
				for (Element member : children(type, "member")) {
					map.put(text(child(member, "name")), value(child(member, "value")));
				}
				yield map;
			}
			default -> text(type);
		};
	}

	private static String success(String valueXml) {
		return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><methodResponse><params><param><value>" + valueXml
				+ "</value></param></params></methodResponse>";
	}

	private static Element child(Element parent, String name) {
		List<Element> found = children(parent, name);
		return found.isEmpty() ? null : found.get(0);
	}

	private static List<Element> children(Element parent, String name) {
		List<Element> result = new ArrayList<>();
		for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node instanceof Element element && (name == null || name.equals(element.getTagName()))) {
				result.add(element);
			}
		}
		return result;
	}

	private static String text(Element element) {
		return element == null ? "" : element.getTextContent();
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static String env(String name, String fallback) {
		String value = System.getenv(name);
		return value == null || value.isBlank() ? fallback : value;
	}

	private static String require(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) {
			throw new AssertionError(name + " is not set");
		}
		return value;
	}

}
