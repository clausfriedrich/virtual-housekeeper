package de.clausfriedrich.virtualhousekeeper.radio;

import java.time.Duration;
import java.util.List;

/**
 * Reads and controls speakers. The only place that knows how a speaker is talked to, so that the
 * interface of the maker can be exchanged. Every call has a time limit and throws a
 * {@link SpeakerException} if the speaker is not reachable or refuses.
 */
public interface SpeakerControl {

	/** What the speaker says about itself. */
	record Description(String model, String room) {
	}

	/**
	 * A single device in the home network.
	 *
	 * @param id   given by the maker, never changes
	 * @param host IP address
	 */
	record Device(String id, String room, String host, int port) {
	}

	/**
	 * How a speaker is connected with others right now.
	 *
	 * @param self        the speaker itself; of a stereo pair the one that stands for the pair
	 * @param coordinator the device that plays for the whole group and takes the commands
	 * @param members     all rooms of the group, a stereo pair counts once
	 */
	record Group(Device self, Device coordinator, List<Device> members, boolean stereoPair) {
	}

	/**
	 * What is chosen on a device.
	 *
	 * @param playing  whether it plays or is about to
	 * @param uri      address of the source as the device names it, may be empty
	 * @param metadata description of the source in the format of the maker
	 * @param title    name of the source, {@code null} if unknown
	 * @param track    position in the queue, from 1; 0 if there is none
	 */
	record Playback(boolean playing, String uri, String metadata, String title, int track) {
	}

	Description describe(String address);

	Group group(String address);

	Playback playback(Device coordinator);

	int volume(Device device);

	void setVolume(Device device, int volume);

	/** How a device names the station as its source, as far as it is known before it plays. */
	String source(Station station);

	/** Chooses the station and starts it. */
	void play(Device coordinator, Station station);

	void stop(Device coordinator);

	/** Chooses the source again without playing it. Does nothing if the source cannot be chosen from outside. */
	void restore(Device coordinator, Playback before);

	/** Lets the device itself stop after this time, even if nobody tells it to; {@code null} switches that off. */
	void sleepTimer(Device coordinator, Duration after);

}
