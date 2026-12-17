package de.clausfriedrich.virtualhousekeeper.cameras;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;

class CameraKeysTest {

	@TempDir
	Path dataDir;

	private static CameraSettings withCameras(Map<String, String> keys, String... cameras) {
		CameraSettings d = CameraSettings.defaults();
		return new CameraSettings(List.of(cameras), d.types(), List.of(), true, keys);
	}

	@Test
	void newKeyHasSixteenUrlSafeCharactersAndDiffers() {
		String a = CameraSettings.newKey();
		assertTrue(a.matches("[A-Za-z0-9]{16}"), a);
		assertNotEquals(a, CameraSettings.newKey());
	}

	@Test
	void missingKeysAreCreatedAndKeysOfRemovedCamerasDropped() {
		CameraSettings s = withCameras(Map.of("alt", "AAAAAAAAAAAA", "weg", "BBBBBBBBBBBB"), "alt", "neu")
			.withMissingKeys();
		assertEquals("AAAAAAAAAAAA", s.key("alt"));
		assertTrue(s.key("neu").matches("[A-Za-z0-9]{16}"));
		assertNull(s.key("weg"));
		assertEquals(s, s.withMissingKeys());
	}

	@Test
	void keyMatchesOnlyTheRightKeyOfAKnownCamera() {
		CameraSettings s = withCameras(Map.of("keller", "Abcdefgh1234"), "keller");
		assertTrue(s.keyMatches("keller", "Abcdefgh1234"));
		assertFalse(s.keyMatches("keller", "abcdefgh1234"));
		assertFalse(s.keyMatches("keller", null));
		assertFalse(s.keyMatches("keller", ""));
		assertFalse(s.keyMatches("garten", "Abcdefgh1234"));
		assertFalse(s.keyMatches(null, "Abcdefgh1234"));
	}

	@Test
	void ownKeysMustBeLongEnoughAndUrlSafe() {
		assertThrows(IllegalArgumentException.class,
				() -> withCameras(Map.of("keller", "kurz"), "keller").validate());
		assertThrows(IllegalArgumentException.class,
				() -> withCameras(Map.of("keller", "mit+sonder&zeichen"), "keller").validate());
		withCameras(Map.of("keller", "Abcdefgh1234"), "keller").validate();
	}

	@Test
	void keysAreStoredAndOldFilesGetKeysOnOpen() throws Exception {
		Files.writeString(dataDir.resolve(CameraStore.FILE), """
				{"formatVersion":1,"cameras":["keller"],"types":{"PEOPLE":"PERSON"},"assignments":[],"rawLog":true}""");
		VariableRegistry registry = VariableRegistry.open(dataDir, List.of(), Clock.systemUTC());
		String key = CameraRepository.open(dataDir, registry).settings().key("keller");
		assertTrue(key.matches("[A-Za-z0-9]{16}"));
		assertEquals(key, CameraRepository.open(dataDir, registry).settings().key("keller"), "saved on open");

		CameraRepository repository = CameraRepository.open(dataDir, registry);
		CameraSettings s = repository.settings();
		repository.save(new CameraSettings(List.of("keller", "garten"), s.types(), List.of(), true, s.keys()));
		CameraSettings reloaded = CameraRepository.open(dataDir, registry).settings();
		assertEquals(key, reloaded.key("keller"));
		assertTrue(reloaded.key("garten").matches("[A-Za-z0-9]{16}"));
	}

}
