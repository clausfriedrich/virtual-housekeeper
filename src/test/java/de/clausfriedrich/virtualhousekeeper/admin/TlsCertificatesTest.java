package de.clausfriedrich.virtualhousekeeper.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TlsCertificatesTest {

	@TempDir
	Path tlsDir;

	@Test
	void createsSelfSignedCertificateOnceAndReusesIt() throws Exception {
		TlsCertificates.Loaded first = TlsCertificates.load(tlsDir);

		assertTrue(Files.exists(tlsDir.resolve(TlsCertificates.SELF_SIGNED_CERT_FILE)));
		assertTrue(Files.exists(tlsDir.resolve(TlsCertificates.SELF_SIGNED_KEY_FILE)));
		assertEquals("CN=virtual-housekeeper", first.certificate().getSubjectX500Principal().getName());
		Key key = first.keyStore().getKey(TlsCertificates.ALIAS, first.password().toCharArray());
		assertNotNull(key);
		try (var files = Files.list(tlsDir)) {
			assertEquals(2, files.count(), "the temporary key store is removed");
		}

		TlsCertificates.Loaded second = TlsCertificates.load(tlsDir);
		assertEquals(first.certificate(), second.certificate(), "same certificate after a restart");
	}

	@Test
	void ownCertificateTakesPrecedence(@TempDir Path other) throws Exception {
		TlsCertificates.Loaded generated = TlsCertificates.load(other);
		Files.copy(other.resolve(TlsCertificates.SELF_SIGNED_CERT_FILE), tlsDir.resolve(TlsCertificates.CERT_FILE));
		Files.copy(other.resolve(TlsCertificates.SELF_SIGNED_KEY_FILE), tlsDir.resolve(TlsCertificates.KEY_FILE));

		TlsCertificates.Loaded loaded = TlsCertificates.load(tlsDir);

		assertEquals(tlsDir.resolve(TlsCertificates.CERT_FILE), loaded.source());
		assertEquals(generated.certificate(), loaded.certificate());
		assertFalse(Files.exists(tlsDir.resolve(TlsCertificates.SELF_SIGNED_CERT_FILE)), "no self-signed one created");
	}

	@Test
	void ownCertificateWithoutKeyIsAnError() throws Exception {
		Files.writeString(tlsDir.resolve(TlsCertificates.CERT_FILE), "x");

		IOException e = assertThrows(IOException.class, () -> TlsCertificates.load(tlsDir));
		assertTrue(e.getMessage().contains(TlsCertificates.KEY_FILE), e.getMessage());
	}

	@Test
	void explainsHowToConvertTraditionalKeyFormat(@TempDir Path other) throws Exception {
		TlsCertificates.load(other);
		Files.copy(other.resolve(TlsCertificates.SELF_SIGNED_CERT_FILE), tlsDir.resolve(TlsCertificates.CERT_FILE));
		Files.writeString(tlsDir.resolve(TlsCertificates.KEY_FILE),
				"-----BEGIN EC PRIVATE KEY-----\nAAAA\n-----END EC PRIVATE KEY-----\n");

		IOException e = assertThrows(IOException.class, () -> TlsCertificates.load(tlsDir));
		assertTrue(e.getMessage().contains("openssl pkcs8"), e.getMessage());
	}

}
