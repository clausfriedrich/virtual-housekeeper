package de.clausfriedrich.virtualhousekeeper.webhook;

import java.nio.charset.StandardCharsets;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The fields of a Reolink webhook body that the housekeeper uses. The cameras send JSON even when
 * the header says {@code application/x-www-form-urlencoded} (seen at TrackMix and Duo 2V), so the
 * body is read as JSON whatever the content type.
 *
 * @param type       {@code alarm.type}, e.g. {@code PEOPLE}; {@code null} if missing
 * @param cameraTime {@code alarm.alarmTime} as sent, only for information; {@code null} if missing
 */
record ReolinkPayload(String type, String cameraTime) {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/**
	 * Reads the body.
	 *
	 * @throws IllegalArgumentException if the body is not JSON or has no object {@code alarm}
	 */
	static ReolinkPayload parse(byte[] body) {
		JsonNode root;
		try {
			root = JSON.readTree(new String(body, StandardCharsets.UTF_8));
		}
		catch (JacksonException e) {
			throw new IllegalArgumentException("body is not JSON");
		}
		JsonNode alarm = root == null ? null : root.get("alarm");
		if (alarm == null || !alarm.isObject()) {
			throw new IllegalArgumentException("body has no object 'alarm'");
		}
		return new ReolinkPayload(text(alarm, "type"), text(alarm, "alarmTime"));
	}

	private static String text(JsonNode parent, String name) {
		JsonNode node = parent.get(name);
		return node == null || node.isNull() ? null : node.asString();
	}

}
