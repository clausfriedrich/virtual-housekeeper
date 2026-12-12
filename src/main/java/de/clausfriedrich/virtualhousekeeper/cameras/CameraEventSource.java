package de.clausfriedrich.virtualhousekeeper.cameras;

import java.util.function.Consumer;

/**
 * Where camera detections come from. Only the Reolink webhook exists so far; further sources
 * (e.g. polling a camera, ONVIF) implement this interface and hand their detections to the same
 * {@link CameraPipeline} without changes to it.
 */
public interface CameraEventSource extends AutoCloseable {

	/**
	 * Starts delivering detections.
	 *
	 * @param sink receives every detection; must be quick (the pipeline only queues it)
	 * @throws Exception if the source cannot start
	 */
	void start(Consumer<CameraDetection> sink) throws Exception;

}
