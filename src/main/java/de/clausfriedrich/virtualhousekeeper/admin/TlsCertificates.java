package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Provides the TLS certificate of the admin interface from the TLS directory:
 * <ol>
 * <li>An own certificate: {@value #CERT_FILE} (certificate chain, PEM) and {@value #KEY_FILE}
 * (unencrypted PKCS#8 private key, PEM, "BEGIN PRIVATE KEY"). Takes precedence.</li>
 * <li>Otherwise a self-signed certificate ({@value #SELF_SIGNED_CERT_FILE},
 * {@value #SELF_SIGNED_KEY_FILE}). It is created on the first start with {@code keytool} from the
 * Java runtime and reused afterwards, so that browsers can keep an exception for it.</li>
 * </ol>
 */
final class TlsCertificates {

	private static final Logger log = LoggerFactory.getLogger(TlsCertificates.class);

	static final String CERT_FILE = "cert.pem";
	static final String KEY_FILE = "key.pem";
	static final String SELF_SIGNED_CERT_FILE = "self-signed-cert.pem";
	static final String SELF_SIGNED_KEY_FILE = "self-signed-key.pem";

	static final String ALIAS = "admin";

	private static final String SELF_SIGNED_SUBJECT = "CN=virtual-housekeeper";
	private static final int SELF_SIGNED_VALIDITY_DAYS = 3650;

	/**
	 * Key store in memory with the key under {@link #ALIAS}.
	 *
	 * @param keyStore    PKCS#12 key store, only in memory
	 * @param password    password of key store and key
	 * @param certificate the server certificate (first of the chain)
	 * @param source      the certificate file it was read from
	 */
	record Loaded(KeyStore keyStore, String password, X509Certificate certificate, Path source) {
	}

	private TlsCertificates() {
	}

	/** Loads the own certificate, or the self-signed one, which is created if missing. */
	static Loaded load(Path tlsDir) throws IOException, GeneralSecurityException {
		Path cert = tlsDir.resolve(CERT_FILE);
		Path key = tlsDir.resolve(KEY_FILE);
		boolean hasCert = Files.exists(cert);
		boolean hasKey = Files.exists(key);
		if (hasCert != hasKey) {
			throw new IOException("Own TLS certificate incomplete: both " + cert + " and " + key + " are needed.");
		}
		if (!hasCert) {
			cert = tlsDir.resolve(SELF_SIGNED_CERT_FILE);
			key = tlsDir.resolve(SELF_SIGNED_KEY_FILE);
			if (!Files.exists(cert) || !Files.exists(key)) {
				generateSelfSigned(tlsDir, cert, key);
			}
		}
		Loaded loaded = fromPem(cert, key);
		X509Certificate c = loaded.certificate();
		log.info("TLS certificate from {}: {}, valid until {}", cert, c.getSubjectX500Principal().getName(),
				c.getNotAfter().toInstant());
		if (c.getNotAfter().toInstant().isBefore(Instant.now())) {
			log.warn("The TLS certificate {} has expired.", cert);
		}
		return loaded;
	}

	static Loaded fromPem(Path certFile, Path keyFile) throws IOException, GeneralSecurityException {
		List<X509Certificate> chain;
		try (InputStream in = Files.newInputStream(certFile)) {
			chain = CertificateFactory.getInstance("X.509")
				.generateCertificates(in)
				.stream()
				.map(X509Certificate.class::cast)
				.toList();
		}
		if (chain.isEmpty()) {
			throw new IOException("No certificate found in " + certFile + ".");
		}
		PrivateKey key = readPrivateKey(keyFile, chain.get(0).getPublicKey().getAlgorithm());
		String password = HexFormat.of().formatHex(randomBytes(16));
		KeyStore keyStore = KeyStore.getInstance("PKCS12");
		keyStore.load(null, null);
		keyStore.setKeyEntry(ALIAS, key, password.toCharArray(), chain.toArray(new Certificate[0]));
		return new Loaded(keyStore, password, chain.get(0), certFile);
	}

	private static PrivateKey readPrivateKey(Path file, String algorithm) throws IOException, GeneralSecurityException {
		String pem = Files.readString(file, StandardCharsets.US_ASCII);
		if (pem.contains("BEGIN ENCRYPTED PRIVATE KEY")) {
			throw new IOException(file + " is encrypted; an unencrypted key is needed: "
					+ "openssl pkcs8 -topk8 -nocrypt -in <encrypted.pem> -out " + KEY_FILE);
		}
		if (pem.contains("BEGIN RSA PRIVATE KEY") || pem.contains("BEGIN EC PRIVATE KEY")) {
			throw new IOException(file + " is not in PKCS#8 format (BEGIN PRIVATE KEY). Convert it with: "
					+ "openssl pkcs8 -topk8 -nocrypt -in <old.pem> -out " + KEY_FILE);
		}
		String begin = "-----BEGIN PRIVATE KEY-----";
		int start = pem.indexOf(begin);
		int end = pem.indexOf("-----END PRIVATE KEY-----");
		if (start < 0 || end < start) {
			throw new IOException("No private key (BEGIN PRIVATE KEY) found in " + file + ".");
		}
		byte[] der = Base64.getMimeDecoder().decode(pem.substring(start + begin.length(), end));
		return KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(der));
	}

	/**
	 * Creates a self-signed EC certificate with {@code keytool}, which is part of every Java
	 * runtime, and stores certificate and key as PEM. Java has no public API to create
	 * certificates, and keytool avoids a dependency on a crypto library.
	 */
	static void generateSelfSigned(Path tlsDir, Path certFile, Path keyFile)
			throws IOException, GeneralSecurityException {
		Files.createDirectories(tlsDir);
		Path keyStoreFile = tlsDir.resolve("self-signed-" + System.nanoTime() + ".p12");
		String password = HexFormat.of().formatHex(randomBytes(16));
		try {
			runKeytool(List.of(keytool(), "-genkeypair", "-alias", ALIAS, "-keyalg", "EC", "-groupname", "secp256r1",
					"-validity", String.valueOf(SELF_SIGNED_VALIDITY_DAYS), "-dname", SELF_SIGNED_SUBJECT, "-ext",
					"SAN=dns:localhost,ip:127.0.0.1", "-keystore", keyStoreFile.toString(), "-storetype", "PKCS12",
					"-storepass", password, "-noprompt"));
			KeyStore keyStore = KeyStore.getInstance("PKCS12");
			try (InputStream in = Files.newInputStream(keyStoreFile)) {
				keyStore.load(in, password.toCharArray());
			}
			PrivateKey key = (PrivateKey) keyStore.getKey(ALIAS, password.toCharArray());
			Certificate cert = keyStore.getCertificate(ALIAS);
			writeOwnerOnly(keyFile, toPem("PRIVATE KEY", key.getEncoded()));
			Files.writeString(certFile, toPem("CERTIFICATE", cert.getEncoded()), StandardCharsets.US_ASCII);
		}
		finally {
			Files.deleteIfExists(keyStoreFile);
		}
		log.info("Created a self-signed TLS certificate in {}", certFile);
	}

	private static void runKeytool(List<String> command) throws IOException {
		Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
		String output;
		try (InputStream in = process.getInputStream()) {
			output = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
		}
		try {
			if (!process.waitFor(60, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				throw new IOException("keytool did not finish within 60 seconds.");
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for keytool.", e);
		}
		if (process.exitValue() != 0) {
			throw new IOException("keytool failed (exit code " + process.exitValue() + "): " + output);
		}
	}

	private static String keytool() {
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
		return Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool").toString();
	}

	/** Writes the file so that only the owner can read it, where the file system supports that. */
	private static void writeOwnerOnly(Path file, String content) throws IOException {
		Files.deleteIfExists(file);
		if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
			Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
		}
		Files.writeString(file, content, StandardCharsets.US_ASCII);
	}

	static String toPem(String type, byte[] der) {
		String base64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der);
		return "-----BEGIN " + type + "-----\n" + base64 + "\n-----END " + type + "-----\n";
	}

	private static byte[] randomBytes(int count) {
		byte[] bytes = new byte[count];
		new SecureRandom().nextBytes(bytes);
		return bytes;
	}

}
