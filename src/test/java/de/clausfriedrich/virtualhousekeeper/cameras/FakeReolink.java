package de.clausfriedrich.virtualhousekeeper.cameras;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.imageio.ImageIO;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/** A camera that answers Login, Snap and Logout as the sources of reolink_aio expect it; no real one was compared. */
public final class FakeReolink implements AutoCloseable {

	static final String USER = "housekeeper";

	static final String PASSWORD = "geheim&1";

	/** Method and command of each request, with the kind of picture. */
	final List<String> requests = new CopyOnWriteArrayList<>();

	/** Everything after the host, to look for secrets. */
	final List<String> addresses = new CopyOnWriteArrayList<>();

	volatile String token;

	volatile int lease = 3600;

	volatile byte[] picture = scene(640, 360, 1);

	private final HttpServer server;

	private int logins;

	/** @param keyStoreDir for a new certificate; {@code null}: plain HTTP */
	FakeReolink(Path keyStoreDir, int port) throws Exception {
		InetSocketAddress address = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
		if (keyStoreDir == null) {
			server = HttpServer.create(address, 0);
		}
		else {
			HttpsServer https = HttpsServer.create(address, 0);
			https.setHttpsConfigurator(new HttpsConfigurator(tls(keyStoreDir)));
			server = https;
		}
		server.createContext("/cgi-bin/api.cgi", this::answer);
		server.start();
	}

	private static SSLContext tls(Path dir) throws Exception {
		Path file = Files.createTempDirectory(dir, "tls").resolve("camera.p12");
		Process keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
				"-genkeypair", "-alias", "camera", "-keyalg", "EC", "-dname", "CN=camera", "-storetype", "PKCS12",
				"-keystore", file.toString(), "-storepass", "changeit").redirectErrorStream(true).start();
		keytool.getInputStream().readAllBytes();
		keytool.waitFor();
		KeyStore store = KeyStore.getInstance("PKCS12");
		try (InputStream in = Files.newInputStream(file)) {
			store.load(in, "changeit".toCharArray());
		}
		KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
		keys.init(store, "changeit".toCharArray());
		SSLContext context = SSLContext.getInstance("TLS");
		context.init(keys.getKeyManagers(), null, null);
		return context;
	}

	int port() {
		return server.getAddress().getPort();
	}

	private synchronized void answer(HttpExchange exchange) throws IOException {
		String query = exchange.getRequestURI().getRawQuery();
		String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
		addresses.add(exchange.getRequestURI().toString());
		String command = query.replaceAll("^cmd=(\\w+).*", "$1");
		requests.add(command + (query.contains("snapType=main") ? " main" : query.contains("snapType=sub") ? " sub" : ""));
		boolean session = token != null && query.contains("&token=" + token);
		byte[] answer;
		if (command.equals("Login")) {
			if (body.contains("\"userName\":\"" + USER + "\"") && body.contains("\"password\":\"" + PASSWORD + "\"")) {
				token = "token" + ++logins;
				answer = json("[{\"cmd\":\"Login\",\"code\":0,\"value\":{\"Token\":{\"leaseTime\":" + lease + ",\"name\":\""
						+ token + "\"}}}]");
			}
			else {
				answer = json("[{\"cmd\":\"Login\",\"code\":1,\"error\":{\"detail\":\"password wrong\",\"rspCode\":-7}}]");
			}
		}
		else if (!session) {
			answer = json("[{\"cmd\":\"" + command + "\",\"code\":1,\"error\":{\"detail\":\"please login first\",\"rspCode\":-6}}]");
		}
		else if (command.equals("Logout")) {
			token = null;
			answer = json("[{\"cmd\":\"Logout\",\"code\":0,\"value\":{\"rspCode\":200}}]");
		}
		else {
			answer = picture;
		}
		exchange.getResponseHeaders().set("Content-Type", answer == picture ? "image/jpeg" : "text/html");
		exchange.sendResponseHeaders(200, answer.length);
		exchange.getResponseBody().write(answer);
		exchange.close();
	}

	private static byte[] json(String s) {
		return s.getBytes(StandardCharsets.UTF_8);
	}

	@Override
	public void close() {
		server.stop(0);
	}

	/** Many shapes all over the picture. */
	static byte[] scene(int width, int height, long seed) {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Graphics2D g = image.createGraphics();
		Random random = new Random(seed);
		for (int i = 0; i < 1500; i++) {
			g.setColor(new Color(random.nextInt(0x1000000)));
			g.fillRect(random.nextInt(width), random.nextInt(height), width / 12, height / 12);
		}
		g.dispose();
		return jpeg(image);
	}

	/** One shade with noise, darker to one side, and a bright line at the top as the camera's time. */
	static byte[] covered(int width, int height, int shade, int noise) {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		Random random = new Random(1);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int grey = shade + x * 20 / width + random.nextInt(noise + 1);
				if (y < height / 20 && x < width / 3 && x / 4 % 2 == 0) {
					grey = 255;
				}
				image.setRGB(x, y, Math.min(255, grey) * 0x010101);
			}
		}
		return jpeg(image);
	}

	private static byte[] jpeg(BufferedImage image) {
		try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			ImageIO.write(image, "jpg", out);
			return out.toByteArray();
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** For trying out by hand: ports for HTTPS and HTTP, a directory; the file "covered" there covers the lens. */
	public static void main(String[] args) throws Exception {
		Path dir = Path.of(args[2]);
		FakeReolink https = new FakeReolink(dir, Integer.parseInt(args[0]));
		FakeReolink http = new FakeReolink(null, Integer.parseInt(args[1]));
		while (true) {
			byte[] picture = Files.exists(dir.resolve("covered")) ? covered(640, 360, 10, 6) : scene(640, 360, 1);
			https.picture = picture;
			http.picture = picture;
			Thread.sleep(500);
		}
	}

}
