package de.clausfriedrich.virtualhousekeeper.cameras;

import java.time.Instant;
import java.util.Objects;

/**
 * A detection as a {@link CameraEventSource} delivers it, before normalization.
 *
 * @param camera     camera name as configured (for the webhook: from the path)
 * @param type       the camera's own type name, e.g. {@code PEOPLE}; {@code null} if missing
 * @param receivedAt when the housekeeper received it; this time counts
 * @param cameraTime the camera's own time as sent, only for information; may be {@code null}
 */
public record CameraDetection(String camera, String type, Instant receivedAt, String cameraTime) {

	public CameraDetection {
		Objects.requireNonNull(camera, "camera");
		Objects.requireNonNull(receivedAt, "receivedAt");
	}

}
