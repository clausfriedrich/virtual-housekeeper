package de.clausfriedrich.virtualhousekeeper.presence;

import java.util.Locale;
import java.util.Optional;

/** One way of writing MAC addresses: {@code AA-BB-CC-DD-EE-FF}, as the Omada controller does. */
public final class MacAddress {

	private MacAddress() {
	}

	/** Accepts {@code -}, {@code :} or no separators, upper and lower case; empty if it is no MAC address. */
	public static Optional<String> parse(String text) {
		String hex = text == null ? "" : text.strip().replaceAll("[-:]", "").toUpperCase(Locale.ROOT);
		return hex.matches("[0-9A-F]{12}") ? Optional.of(hex.replaceAll("(..)(?!$)", "$1-")) : Optional.empty();
	}

}
