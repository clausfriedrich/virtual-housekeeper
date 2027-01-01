package de.clausfriedrich.virtualhousekeeper.cameras;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.cameras.PictureSource.Access;
import de.clausfriedrich.virtualhousekeeper.cameras.PictureSource.PictureException;

class ReolinkPicturesTest {

	private static final ReolinkConfig LOGIN = new ReolinkConfig(FakeReolink.USER, FakeReolink.PASSWORD);

	private static final Access HTTP = new Access("127.0.0.1", false, null);

	@TempDir
	Path dir;

	private Instant now = Instant.parse("2027-01-01T10:00:00Z");

	private final Clock clock = new Clock() {

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			return this;
		}

		@Override
		public Instant instant() {
			return now;
		}

	};

	private static String error(PictureSource source, Access access) {
		return assertThrows(PictureException.class, () -> source.picture(access, false)).getMessage();
	}

	@Test
	void logsInOnceRenewsInTimeAndLogsOut() throws Exception {
		try (FakeReolink camera = new FakeReolink(null, 0)) {
			ReolinkPictures source = new ReolinkPictures(LOGIN, clock, camera.port(), 1);
			assertArrayEquals(camera.picture, source.picture(HTTP, false));
			source.picture(HTTP, true);
			assertEquals(List.of("Login", "Snap sub", "Snap main"), camera.requests);
			camera.requests.clear();
			now = now.plus(Duration.ofMinutes(56));
			source.picture(HTTP, false);
			assertEquals(List.of("Logout", "Login", "Snap sub"), camera.requests, "renewed before the hour ends");
			source.close();
			assertEquals("Logout", camera.requests.getLast());
			assertFalse(camera.addresses.toString().contains("geheim"), "the password is never in an address");
		}
	}

	@Test
	void logsInAgainWhenTheCameraForgotTheSession() throws Exception {
		try (FakeReolink camera = new FakeReolink(null, 0)) {
			ReolinkPictures source = new ReolinkPictures(LOGIN, clock, camera.port(), 1);
			source.picture(HTTP, false);
			camera.token = null;
			assertArrayEquals(camera.picture, source.picture(HTTP, false));
		}
	}

	@Test
	void aWrongPasswordIsNotTriedEveryMinute() throws Exception {
		try (FakeReolink camera = new FakeReolink(null, 0)) {
			ReolinkPictures source = new ReolinkPictures(new ReolinkConfig(FakeReolink.USER, "falsch"), clock, camera.port(), 1);
			String error = error(source, HTTP);
			assertTrue(error.contains("password wrong"), error);
			assertFalse(error.contains("falsch"), error);
			assertEquals(error, error(source, HTTP));
			assertEquals(List.of("Login"), camera.requests);
			now = now.plus(ReolinkPictures.REJECTED_PAUSE);
			error(source, HTTP);
			assertEquals(List.of("Login", "Login"), camera.requests);
		}
	}

	@Test
	void acceptsOverHttpsOnlyTheStoredCertificate() throws Exception {
		try (FakeReolink camera = new FakeReolink(dir, 0); FakeReolink other = new FakeReolink(dir, 0)) {
			ReolinkPictures source = new ReolinkPictures(LOGIN, clock, 1, camera.port());
			String fingerprint = source.fingerprint("127.0.0.1");
			assertEquals(95, fingerprint.length(), fingerprint);
			assertEquals(List.of(), camera.requests, "nothing is sent for the fingerprint");
			Access access = new Access("127.0.0.1", true, fingerprint);
			assertArrayEquals(camera.picture, source.picture(access, false));
			ReolinkPictures wrong = new ReolinkPictures(LOGIN, clock, 1, other.port());
			assertEquals("the camera shows another certificate than at setup", error(wrong, access));
			assertEquals(List.of(), other.requests, "no password for another certificate");
		}
	}

	@Test
	void namesWhatIsWrongWithoutTheToken() throws Exception {
		int port;
		try (FakeReolink camera = new FakeReolink(null, 0)) {
			port = camera.port();
			camera.picture = "nothing".getBytes();
			assertEquals("the camera sent no picture", error(new ReolinkPictures(LOGIN, clock, port, 1), HTTP));
			assertEquals("Logout", camera.requests.getLast());
			assertTrue(assertThrows(PictureException.class,
					() -> new ReolinkPictures(LOGIN, clock, 1, port).fingerprint("127.0.0.1")).getMessage()
				.startsWith("no HTTPS"));
		}
		assertEquals("not reachable (ConnectException)", error(new ReolinkPictures(LOGIN, clock, port, 1), HTTP));
	}

	@Test
	void needsBothValuesAndHidesThem() {
		assertFalse(ReolinkConfig.fromEnvironment(Map.of("REOLINK_USER", "", "REOLINK_PASSWORD", "")).enabled());
		assertThrows(IllegalArgumentException.class, () -> ReolinkConfig.fromEnvironment(Map.of("REOLINK_USER", "u")));
		assertEquals("camera pictures on", LOGIN.toString());
	}

}
