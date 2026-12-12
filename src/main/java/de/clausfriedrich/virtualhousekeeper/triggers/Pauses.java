package de.clausfriedrich.virtualhousekeeper.triggers;

/**
 * Random breaks within a window: on phases and pauses of random length alternate, e.g. light on
 * for 20 to 60 minutes, then off for 5 to 15 minutes. Lengths are drawn anew for every phase.
 */
public record Pauses(int minOnMinutes, int maxOnMinutes, int minPauseMinutes, int maxPauseMinutes) {

	/** Longest phase: one day. */
	public static final int MAX_MINUTES = 24 * 60;

	public Pauses {
		check("on phase", minOnMinutes, maxOnMinutes);
		check("pause", minPauseMinutes, maxPauseMinutes);
	}

	private static void check(String what, int min, int max) {
		if (min < 1 || max > MAX_MINUTES) {
			throw new IllegalArgumentException(
					"The length of a " + what + " must be between 1 and " + MAX_MINUTES + " minutes.");
		}
		if (min > max) {
			throw new IllegalArgumentException("The shortest " + what + " must not be longer than the longest.");
		}
	}

	/** Short text, e.g. {@code on 20–60 min, off 5–15 min}. */
	public String describe() {
		return "on " + minOnMinutes + "–" + maxOnMinutes + " min, off " + minPauseMinutes + "–"
				+ maxPauseMinutes + " min";
	}

}
