package de.clausfriedrich.virtualhousekeeper.radio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import de.clausfriedrich.virtualhousekeeper.events.EventLog;

/**
 * Imitates Sonos speakers: every speaker is an HTTP server on its own loopback address, all on the same
 * port, and answers the SOAP calls the housekeeper uses. All speakers are in one group, unless
 * {@link #grouped} is off.
 */
public final class FakeSonos implements AutoCloseable {

	/** One speaker. */
	public static final class Box {

		final String address;

		final String room;

		/** Attributes of the member in the group state, e.g. for a stereo pair. */
		String extra = "";

		volatile String state = "STOPPED";

		volatile String uri = "x-rincon-queue:RINCON_1#0";

		volatile String metadata = "";

		volatile String track = "3";

		volatile int volume = 40;

		volatile String sleepTimer = "";

		/** A stream that ends at once, as with a wrong address. */
		volatile boolean streamFails;

		/** Refuses this action with a UPnP error. */
		volatile String refuse;

		final List<String> calls = new ArrayList<>();

		private HttpServer server;

		Box(String address, String room) {
			this.address = address;
			this.room = room;
		}

		String id() {
			return "RINCON_" + address.replace('.', '_');
		}

		public int volume() {
			return volume;
		}

		public String state() {
			return state;
		}

	}

	public final List<Box> boxes = new ArrayList<>();

	/** Off: every speaker is on its own. */
	public volatile boolean grouped = true;

	private int port;

	/** @param rooms the first one is the coordinator */
	public FakeSonos(String... rooms) throws IOException {
		this(0, rooms);
	}

	FakeSonos(int port, String... rooms) throws IOException {
		this.port = port;
		for (int i = 0; i < rooms.length; i++) {
			Box box = new Box("127.0.0." + (i + 1), rooms[i]);
			boxes.add(box);
			start(box);
		}
	}

	private void start(Box box) throws IOException {
		box.server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(box.address), port), 0);
		port = box.server.getAddress().getPort();
		box.server.createContext("/", exchange -> {
			try {
				answer(box, exchange);
			}
			finally {
				exchange.close();
			}
		});
		box.server.start();
	}

	/** Takes the speaker off the mains. */
	void unplug(Box box) {
		box.server.stop(0);
	}

	void plugIn(Box box) throws IOException {
		start(box);
	}

	public SonosClient client() {
		return new SonosClient(port);
	}

	/** A service on these speakers, also for tests in other packages. */
	public RadioService service(Path dataDir, EventLog events, Clock clock, ZoneId zone) {
		return new RadioService(client(), dataDir, events, clock, zone);
	}

	private void answer(Box box, HttpExchange exchange) throws IOException {
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		if ("/xml/device_description.xml".equals(exchange.getRequestURI().getPath())) {
			send(exchange, 200, "<root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device><modelNumber>S12</modelNumber>"
					+ "<modelName>Sonos Play:1</modelName><roomName>" + escape(box.room) + "</roomName></device></root>");
			return;
		}
		String soapAction = exchange.getRequestHeaders().getFirst("SOAPACTION").replace("\"", "");
		String action = soapAction.substring(soapAction.indexOf('#') + 1);
		synchronized (box.calls) {
			box.calls.add(action);
		}
		if (action.equals(box.refuse)) {
			send(exchange, 500, "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><detail>"
					+ "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>701</errorCode></UPnPError>"
					+ "</detail></s:Fault></s:Body></s:Envelope>");
			return;
		}
		String values = switch (action) {
			case "GetZoneGroupState" -> value("ZoneGroupState", topology());
			case "GetTransportInfo" -> value("CurrentTransportState", !grouped || box == boxes.getFirst() ? box.state : "PLAYING");
			case "GetMediaInfo" -> value("CurrentURI", box.uri) + value("CurrentURIMetaData", box.metadata);
			case "GetPositionInfo" -> value("Track", box.track);
			case "GetVolume" -> value("CurrentVolume", Integer.toString(box.volume));
			default -> {
				change(box, action, body);
				yield "";
			}
		};
		send(exchange, 200, "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:" + action
				+ "Response xmlns:u=\"" + soapAction.substring(0, soapAction.indexOf('#')) + "\">" + values + "</u:"
				+ action + "Response></s:Body></s:Envelope>");
	}

	private static void change(Box box, String action, String body) {
		switch (action) {
			case "SetVolume" -> box.volume = Integer.parseInt(argument(body, "DesiredVolume"));
			case "SetAVTransportURI" -> {
				box.uri = argument(body, "CurrentURI");
				box.metadata = argument(body, "CurrentURIMetaData");
				box.track = "1";
			}
			case "Seek" -> box.track = argument(body, "Target");
			case "Play" -> box.state = box.streamFails ? "STOPPED" : "PLAYING";
			case "Stop" -> box.state = "STOPPED";
			case "ConfigureSleepTimer" -> box.sleepTimer = argument(body, "NewSleepTimerDuration");
			default -> throw new IllegalStateException(action);
		}
	}

	private String topology() {
		StringBuilder xml = new StringBuilder("<ZoneGroupState><ZoneGroups>");
		for (Box b : boxes) {
			if (!grouped || b == boxes.getFirst()) {
				xml.append("<ZoneGroup Coordinator=\"").append(b.id()).append("\" ID=\"g\">");
			}
			xml.append("<ZoneGroupMember UUID=\"").append(b.id()).append("\" ZoneName=\"").append(escape(b.room))
				.append("\" Location=\"http://").append(b.address).append(':').append(port)
				.append("/xml/device_description.xml\" ").append(b.extra).append("/>");
			if (!grouped || b == boxes.getLast()) {
				xml.append("</ZoneGroup>");
			}
		}
		return xml.append("</ZoneGroups></ZoneGroupState>").toString();
	}

	private static String argument(String body, String name) {
		Matcher m = Pattern.compile("<" + name + ">(.*?)</" + name + ">", Pattern.DOTALL).matcher(body);
		if (!m.find()) {
			throw new IllegalStateException(name + " is missing in " + body);
		}
		return m.group(1).replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
	}

	private static String value(String name, String value) {
		return "<" + name + ">" + escape(value) + "</" + name + ">";
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static void send(HttpExchange exchange, int status, String xml) throws IOException {
		byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
	}

	@Override
	public void close() {
		boxes.forEach(b -> b.server.stop(0));
	}

}
