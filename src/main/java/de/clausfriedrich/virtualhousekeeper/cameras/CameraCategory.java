package de.clausfriedrich.virtualhousekeeper.cameras;

/**
 * What a camera detected, independent of the camera's own type names. Only {@link #PERSON},
 * {@link #FAHRZEUG} and {@link #TIER} set variables; {@link #SONSTIGES} is everything else (motion,
 * test messages, unknown types) and is only logged.
 */
public enum CameraCategory {

	PERSON, FAHRZEUG, TIER, SONSTIGES;

	/** Whether events of this category set variables. */
	public boolean triggers() {
		return this != SONSTIGES;
	}

}
