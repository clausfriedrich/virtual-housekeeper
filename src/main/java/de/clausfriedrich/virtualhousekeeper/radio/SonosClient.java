package de.clausfriedrich.virtualhousekeeper.radio;

import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/**
 * Controls Sonos speakers over their local UPnP interface: SOAP over HTTP on port 1400. Sonos does not
 * document it; the calls follow <a href="https://sonos.svrooij.io/">this description</a> and the library
 * <a href="https://github.com/SoCo/SoCo">SoCo</a>. It can be switched off in the Sonos app
 * ("Connection security", UPnP).
 */
public final class SonosClient implements SpeakerControl {

	public static final int PORT = 1400;

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private static final String RADIO = "x-rincon-mp3radio://";

	/** The queue of the speaker itself; other numbers are queues in the cloud. */
	private static final String QUEUE = "x-rincon-queue:";

	private enum Service {

		AV_TRANSPORT("AVTransport", "/MediaRenderer/AVTransport/Control"),
		RENDERING("RenderingControl", "/MediaRenderer/RenderingControl/Control"),
		TOPOLOGY("ZoneGroupTopology", "/ZoneGroupTopology/Control");

		final String type;

		final String path;

		Service(String name, String path) {
			this.type = "urn:schemas-upnp-org:service:" + name + ":1";
			this.path = path;
		}

	}

	private final int port;

	private final HttpClient http = HttpClient.newBuilder()
		.version(HttpClient.Version.HTTP_1_1)
		.connectTimeout(CONNECT_TIMEOUT)
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();

	public SonosClient() {
		this(PORT);
	}

	/** @param port of the speakers, another one in tests */
	SonosClient(int port) {
		this.port = port;
	}

	@Override
	public Description describe(String address) {
		HttpResponse<String> response = send(
				HttpRequest.newBuilder(uri(address, port, "/xml/device_description.xml")).GET());
		if (response.statusCode() != 200) {
			throw new SpeakerException("HTTP " + response.statusCode());
		}
		Element root = parse(response.body());
		String model = text(root, "modelName");
		return new Description(model.isEmpty() ? text(root, "modelNumber") : model, text(root, "roomName"));
	}

	@Override
	public Group group(String address) {
		String state = call(new Device("", "", address, port), Service.TOPOLOGY, "GetZoneGroupState", Map.of())
			.getOrDefault("ZoneGroupState", "");
		if (state.isBlank()) {
			throw new SpeakerException("answer without the groups");
		}
		for (Element group : elements(parse(state), "ZoneGroup")) {
			Element self = null;
			Element coordinator = null;
			List<Element> visible = new ArrayList<>();
			for (Element member : elements(group, "ZoneGroupMember")) {
				if (isAt(member, address)
						|| elements(member, "Satellite").stream().anyMatch(satellite -> isAt(satellite, address))) {
					self = member;
				}
				if (member.getAttribute("UUID").equals(group.getAttribute("Coordinator"))) {
					coordinator = member;
				}
				if (!"1".equals(member.getAttribute("Invisible"))) {
					visible.add(member);
				}
			}
			if (self == null) {
				continue;
			}
			if (coordinator == null) {
				throw new SpeakerException("the group has no coordinator");
			}
			if (!visible.contains(self)) {
				// The second speaker of a stereo pair: the visible one stands for both
				String id = self.getAttribute("UUID");
				self = visible.stream()
					.filter(m -> m.getAttribute("ChannelMapSet").contains(id))
					.findFirst()
					.orElse(coordinator);
			}
			return new Group(device(self), device(coordinator), visible.stream().map(this::device).toList(),
					self.getAttribute("ChannelMapSet").contains(";"));
		}
		throw new SpeakerException("the speaker does not appear in its own system");
	}

	private boolean isAt(Element member, String address) {
		Device d = device(member);
		return d.host().equals(address) && d.port() == port;
	}

	private Device device(Element member) {
		URI location;
		try {
			location = URI.create(member.getAttribute("Location"));
		}
		catch (IllegalArgumentException e) {
			throw new SpeakerException("a member of the group has no valid address");
		}
		// The address comes from the network, so commands stay within the home network
		if (!Speaker.inHomeNetwork(location.getHost())) {
			throw new SpeakerException("a member of the group has no address in the home network");
		}
		return new Device(member.getAttribute("UUID"), member.getAttribute("ZoneName"), location.getHost(),
				location.getPort() < 0 ? PORT : location.getPort());
	}

	@Override
	public Playback playback(Device coordinator) {
		String state = call(coordinator, Service.AV_TRANSPORT, "GetTransportInfo", instance())
			.getOrDefault("CurrentTransportState", "");
		Map<String, String> media = call(coordinator, Service.AV_TRANSPORT, "GetMediaInfo", instance());
		String uri = media.getOrDefault("CurrentURI", "");
		String metadata = media.getOrDefault("CurrentURIMetaData", "");
		int track = 0;
		if (uri.startsWith(QUEUE)) {
			String number = call(coordinator, Service.AV_TRANSPORT, "GetPositionInfo", instance())
				.getOrDefault("Track", "");
			track = number.matches("\\d{1,6}") ? Integer.parseInt(number) : 0;
		}
		return new Playback("PLAYING".equals(state) || "TRANSITIONING".equals(state), uri, metadata, title(metadata),
				track);
	}

	private static String title(String metadata) {
		if (!metadata.stripLeading().startsWith("<")) {
			return null;
		}
		try {
			String title = text(parse(metadata), "title");
			return title.isEmpty() ? null : title;
		}
		catch (SpeakerException e) {
			return null;
		}
	}

	@Override
	public int volume(Device device) {
		Map<String, String> args = instance();
		args.put("Channel", "Master");
		String volume = call(device, Service.RENDERING, "GetVolume", args).getOrDefault("CurrentVolume", "");
		if (!volume.matches("\\d{1,3}")) {
			throw new SpeakerException("answer without the volume");
		}
		return Integer.parseInt(volume);
	}

	@Override
	public void setVolume(Device device, int volume) {
		Map<String, String> args = instance();
		args.put("Channel", "Master");
		args.put("DesiredVolume", Integer.toString(volume));
		call(device, Service.RENDERING, "SetVolume", args);
	}

	@Override
	public String source(Station station) {
		return radioUri(station.url());
	}

	@Override
	public void play(Device coordinator, Station station) {
		choose(coordinator, source(station), metadata(station.name()));
		Map<String, String> args = instance();
		args.put("Speed", "1");
		call(coordinator, Service.AV_TRANSPORT, "Play", args);
	}

	/** {@code http://} is replaced; an address with {@code https://} is kept whole behind the scheme. */
	static String radioUri(String url) {
		return RADIO + (url.toLowerCase(Locale.ROOT).startsWith("http://") ? url.substring("http://".length()) : url);
	}

	/** The description with which the Sonos app shows the name of the station. */
	private static String metadata(String name) {
		return "<DIDL-Lite xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
				+ "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" "
				+ "xmlns:r=\"urn:schemas-rinconnetworks-com:metadata-1-0/\" "
				+ "xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\">"
				+ "<item id=\"R:0/0/0\" parentID=\"R:0/0\" restricted=\"true\"><dc:title>" + escape(name)
				+ "</dc:title><upnp:class>object.item.audioItem.audioBroadcast</upnp:class>"
				+ "<desc id=\"cdudn\" nameSpace=\"urn:schemas-rinconnetworks-com:metadata-1-0/\">SA_RINCON65031_</desc>"
				+ "</item></DIDL-Lite>";
	}

	private void choose(Device coordinator, String uri, String metadata) {
		Map<String, String> args = instance();
		args.put("CurrentURI", uri);
		args.put("CurrentURIMetaData", metadata);
		call(coordinator, Service.AV_TRANSPORT, "SetAVTransportURI", args);
	}

	@Override
	public void stop(Device coordinator) {
		call(coordinator, Service.AV_TRANSPORT, "Stop", instance());
	}

	@Override
	public void restore(Device coordinator, Playback before) {
		String uri = before.uri();
		// Queues in the cloud and sources such as Spotify Connect or AirPlay cannot be chosen from outside
		if (uri.isEmpty() || uri.startsWith("x-sonos-vli:") || uri.startsWith(QUEUE) && !uri.endsWith("#0")) {
			return;
		}
		choose(coordinator, uri, before.metadata());
		if (before.track() > 0) {
			Map<String, String> args = instance();
			args.put("Unit", "TRACK_NR");
			args.put("Target", Integer.toString(before.track()));
			call(coordinator, Service.AV_TRANSPORT, "Seek", args);
		}
	}

	@Override
	public void sleepTimer(Device coordinator, Duration after) {
		Map<String, String> args = instance();
		args.put("NewSleepTimerDuration", after == null ? ""
				: String.format(Locale.ROOT, "%02d:%02d:%02d", after.toHours(), after.toMinutesPart(), after.toSecondsPart()));
		call(coordinator, Service.AV_TRANSPORT, "ConfigureSleepTimer", args);
	}

	private static Map<String, String> instance() {
		Map<String, String> args = new LinkedHashMap<>();
		args.put("InstanceID", "0");
		return args;
	}

	/** One SOAP call; returns the values of the answer. */
	private Map<String, String> call(Device device, Service service, String action, Map<String, String> args) {
		StringBuilder body = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>"
				+ "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
				+ "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:")
			.append(action).append(" xmlns:u=\"").append(service.type).append("\">");
		args.forEach((name, value) -> body.append('<').append(name).append('>').append(escape(value)).append("</")
			.append(name).append('>'));
		body.append("</u:").append(action).append("></s:Body></s:Envelope>");
		HttpResponse<String> response = send(HttpRequest.newBuilder(uri(device.host(), device.port(), service.path))
			.header("Content-Type", "text/xml; charset=\"utf-8\"")
			.header("SOAPACTION", "\"" + service.type + "#" + action + "\"")
			.POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)));
		if (response.statusCode() != 200) {
			throw new SpeakerException(action + " refused (" + error(response) + ")");
		}
		List<Element> answers = elements(parse(response.body()), action + "Response");
		Map<String, String> values = new LinkedHashMap<>();
		if (!answers.isEmpty()) {
			NodeList children = answers.getFirst().getChildNodes();
			for (int i = 0; i < children.getLength(); i++) {
				if (children.item(i) instanceof Element e) {
					values.put(e.getLocalName(), e.getTextContent());
				}
			}
		}
		return values;
	}

	private static String error(HttpResponse<String> response) {
		String code = "";
		try {
			code = text(parse(response.body()), "errorCode");
		}
		catch (SpeakerException e) {
			// The HTTP status says enough
		}
		return code.isEmpty() ? "HTTP " + response.statusCode() : "UPnP error " + code;
	}

	private HttpResponse<String> send(HttpRequest.Builder request) {
		try {
			return http.send(request.timeout(TIMEOUT).build(),
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		}
		catch (IOException e) {
			throw new SpeakerException("not reachable (" + e.getClass().getSimpleName() + ")", e);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new SpeakerException("interrupted", e);
		}
	}

	private static URI uri(String host, int port, String path) {
		return URI.create("http://" + host + ":" + port + path);
	}

	private static Element parse(String xml) {
		try {
			DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
			f.setNamespaceAware(true);
			f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			f.setExpandEntityReferences(false);
			var builder = f.newDocumentBuilder();
			builder.setErrorHandler(null);
			return builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
		}
		catch (ParserConfigurationException | SAXException | IOException e) {
			throw new SpeakerException("answer is not readable", e);
		}
	}

	private static List<Element> elements(Element parent, String name) {
		NodeList list = parent.getElementsByTagNameNS("*", name);
		List<Element> result = new ArrayList<>();
		for (int i = 0; i < list.getLength(); i++) {
			result.add((Element) list.item(i));
		}
		return result;
	}

	/** Text of the first element with this name, empty if there is none. */
	private static String text(Element parent, String name) {
		List<Element> found = elements(parent, name);
		return found.isEmpty() ? "" : found.getFirst().getTextContent().strip();
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
	}

}
