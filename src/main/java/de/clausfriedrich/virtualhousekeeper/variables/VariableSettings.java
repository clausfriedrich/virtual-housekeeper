package de.clausfriedrich.virtualhousekeeper.variables;

/**
 * The part of a variable the admin decides in the admin interface. New variables start with
 * {@link #DEFAULT}: nothing allowed, nothing sent to the CCU.
 *
 * @param aiMaySet             the AI may set the value directly (MCP {@code set_variable})
 * @param sendToCcu            the value is written to a system variable in the CCU (not implemented yet, stored only)
 * @param ccuName              name of the system variable in the CCU; {@code null} means the key
 * @param fallbackMinutes      fallback time of the CCU program in minutes; {@code null} when not set
 * @param fallbackValue        fallback value of the CCU program; {@code null} when not set
 * @param pendingExpiryMinutes how long a change waits for the CCU before it is dropped; {@code null} means the global value
 */
public record VariableSettings(boolean aiMaySet, boolean sendToCcu, String ccuName, Integer fallbackMinutes,
		String fallbackValue, Integer pendingExpiryMinutes) {

	public static final VariableSettings DEFAULT = new VariableSettings(false, false, null, null, null, null);

	/** Upper limit for the minute fields: one day. */
	public static final int MAX_MINUTES = 24 * 60;

	/** Name of the CCU system variable actually used. */
	public String effectiveCcuName(String key) {
		return ccuName == null || ccuName.isBlank() ? key : ccuName;
	}

	/**
	 * Checks the settings against the definition and returns them cleaned up.
	 *
	 * @throws IllegalArgumentException with a message for the admin if something does not fit
	 */
	VariableSettings validate(VariableDefinition definition) {
		if (aiMaySet && !definition.aiMaySetAllowed()) {
			throw new IllegalArgumentException(definition.key() + ": the AI cannot be allowed to set "
					+ (definition.writable() ? "a secret variable." : "a read-only variable."));
		}
		if (sendToCcu && !definition.writable()) {
			throw new IllegalArgumentException(definition.key() + ": a read-only variable cannot be sent to the CCU.");
		}
		checkMinutes(definition, "fallback time", fallbackMinutes);
		checkMinutes(definition, "expiry time", pendingExpiryMinutes);
		String name = ccuName == null || ccuName.isBlank() ? null : ccuName.strip();
		String fallback = null;
		if (fallbackValue != null && !fallbackValue.isBlank()) {
			try {
				fallback = definition.type().normalize(fallbackValue);
			}
			catch (IllegalArgumentException e) {
				throw new IllegalArgumentException(definition.key() + ": fallback value: " + e.getMessage());
			}
		}
		return new VariableSettings(aiMaySet, sendToCcu, name, fallbackMinutes, fallback, pendingExpiryMinutes);
	}

	private static void checkMinutes(VariableDefinition definition, String what, Integer minutes) {
		if (minutes != null && (minutes < 1 || minutes > MAX_MINUTES)) {
			throw new IllegalArgumentException(
					definition.key() + ": the " + what + " must be between 1 and " + MAX_MINUTES + " minutes.");
		}
	}

}
