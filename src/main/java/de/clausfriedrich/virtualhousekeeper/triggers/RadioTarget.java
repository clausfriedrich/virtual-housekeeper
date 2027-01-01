package de.clausfriedrich.virtualhousekeeper.triggers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.random.RandomGenerator;

/**
 * The radio a trigger plays: for every window one of the speakers and one of the stations is drawn.
 *
 * @param speakers ids of the speakers that may be chosen, each with its volume
 * @param stations ids of the stations that may be chosen
 * @param percent  on how many of its days the trigger plays at all; calendar triggers ignore it
 */
public record RadioTarget(Map<String, Integer> speakers, List<String> stations, int percent) {

	public RadioTarget {
		if (speakers == null || speakers.isEmpty()) {
			throw new IllegalArgumentException("At least one speaker is required.");
		}
		if (stations == null || stations.isEmpty()) {
			throw new IllegalArgumentException("At least one station is required.");
		}
		speakers = Collections.unmodifiableMap(new LinkedHashMap<>(speakers));
		stations = List.copyOf(new LinkedHashSet<>(stations));
		for (Integer volume : speakers.values()) {
			if (volume == null || volume < 1 || volume > 100) {
				throw new IllegalArgumentException("The volume of a speaker must be 1 to 100.");
			}
		}
		if (percent < 1 || percent > 100) {
			throw new IllegalArgumentException("The probability must be 1 to 100 percent.");
		}
	}

	/** The same target in random order: the first speaker and station that can be used are the drawn ones. */
	RadioTarget shuffled(RandomGenerator random) {
		Map<String, Integer> mixed = new LinkedHashMap<>();
		shuffle(List.copyOf(speakers.keySet()), random).forEach(id -> mixed.put(id, speakers.get(id)));
		return new RadioTarget(mixed, shuffle(stations, random), percent);
	}

	private static List<String> shuffle(List<String> list, RandomGenerator random) {
		List<String> mixed = new ArrayList<>(list);
		for (int i = mixed.size() - 1; i > 0; i--) {
			Collections.swap(mixed, i, random.nextInt(i + 1));
		}
		return mixed;
	}

}
