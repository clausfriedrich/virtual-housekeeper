package de.clausfriedrich.virtualhousekeeper.http;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BearerTokenFilterTest {

	private final BearerTokenFilter filter = new BearerTokenFilter("correct-token");

	@Test
	void acceptsCorrectToken() {
		assertTrue(filter.isAuthorized("Bearer correct-token"));
		assertTrue(filter.isAuthorized("bearer correct-token"), "scheme is case-insensitive");
	}

	@Test
	void rejectsMissingOrWrongToken() {
		assertFalse(filter.isAuthorized(null));
		assertFalse(filter.isAuthorized(""));
		assertFalse(filter.isAuthorized("Bearer "));
		assertFalse(filter.isAuthorized("Bearer wrong-token"));
		assertFalse(filter.isAuthorized("Bearer correct-token-and-more"));
		assertFalse(filter.isAuthorized("Basic correct-token"));
		assertFalse(filter.isAuthorized("correct-token"));
	}

	@Test
	void requiresToken() {
		assertThrows(IllegalArgumentException.class, () -> new BearerTokenFilter(" "));
	}

}
