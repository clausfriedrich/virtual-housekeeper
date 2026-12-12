package de.clausfriedrich.virtualhousekeeper.cameras;

import java.time.Instant;

/**
 * A normalized camera event.
 *
 * @param camera     camera name
 * @param category   what was detected
 * @param type       the camera's own type name it came from, for the log
 * @param receivedAt when the housekeeper received it
 * @param cameraTime the camera's own time, only for information; may be {@code null}
 */
public record CameraEvent(String camera, CameraCategory category, String type, Instant receivedAt,
		String cameraTime) {
}
