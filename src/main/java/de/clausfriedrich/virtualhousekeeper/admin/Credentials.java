package de.clausfriedrich.virtualhousekeeper.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * User name and password of the admin login. Both are compared as SHA-256 hashes with
 * {@link MessageDigest#isEqual}, so the comparison takes the same time no matter where or
 * whether the input differs, and the length is not revealed either.
 */
final class Credentials {

	private final byte[] userHash;

	private final byte[] passwordHash;

	Credentials(String user, String password) {
		if (user == null || user.isBlank() || password == null || password.isBlank()) {
			throw new IllegalArgumentException("User and password must not be empty.");
		}
		this.userHash = sha256(user);
		this.passwordHash = sha256(password);
	}

	boolean matches(String user, String password) {
		if (user == null || password == null) {
			return false;
		}
		boolean userOk = MessageDigest.isEqual(userHash, sha256(user));
		boolean passwordOk = MessageDigest.isEqual(passwordHash, sha256(password));
		return userOk & passwordOk; // no short circuit: always compare both
	}

	private static byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
		}
	}

}
