package de.clausfriedrich.virtualhousekeeper.radio;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Description;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Device;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Group;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Playback;

/**
 * Plays internet radio on the speakers and puts them back as they were.
 * <p>
 * Only a silent speaker is used, and only what the housekeeper started is stopped: if somebody has
 * chosen something else meanwhile, the speaker is left alone. What plays is stored before the first
 * command, so that it is stopped after a restart too. In addition the speaker gets a sleep timer of its
 * own, in case the housekeeper does not come back.
 * <p>
 * All commands are sent by one thread, one after another.
 */
public final class RadioService implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(RadioService.class);

	/** How long the admin listens to a station. */
	public static final Duration TEST = Duration.ofSeconds(30);

	/** The sleep timer of the speaker ends this much later than planned, so that it only acts if we do not. */
	static final Duration RESERVE = Duration.ofMinutes(1);

	/** After this time a stream has to play. */
	static final Duration CHECK_AFTER = Duration.ofSeconds(10);

	static final Duration RETRY = Duration.ofSeconds(30);

	/** After this time without success, stopping is given up. */
	static final Duration GIVE_UP = Duration.ofHours(12);

	/** How long the page waits for the answers of the speakers. */
	private static final Duration PATIENCE = Duration.ofSeconds(60);

	/**
	 * A speaker with its state right now.
	 *
	 * @param description {@code null} if it is not reachable
	 * @param group       likewise
	 * @param playback    likewise
	 * @param volume      likewise
	 * @param error       why it cannot be read, {@code null} if it can
	 */
	public record SpeakerStatus(Speaker speaker, Description description, Group group, Playback playback, Integer volume,
			String error) {
	}

	/** What the housekeeper plays right now. */
	public record Playing(String id, String room, String station, Instant endsAt) {
	}

	/** Guarded by the thread of the commands. */
	private static final class State {

		RadioRun run;

		boolean checked;

		/** Why it ends, {@code null} while it plays. */
		String ending;

		Instant nextAttempt = Instant.MIN;

		boolean reported;

		State(RadioRun run) {
			this.run = run;
		}

	}

	private final SpeakerControl control;

	private final Path dataDir;

	private final EventLog events;

	private final Clock clock;

	private final ZoneId zone;

	private volatile RadioConfig config;

	/** At most one per coordinator, key: its id. Changed only by the thread of the commands. */
	private final Map<String, State> states = new LinkedHashMap<>();

	private volatile List<Playing> playing = List.of();

	private volatile String lastProblem;

	private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
		Thread thread = new Thread(r, "radio");
		thread.setDaemon(true);
		return thread;
	});

	RadioService(SpeakerControl control, Path dataDir, EventLog events, Clock clock, ZoneId zone) {
		this.control = control;
		this.dataDir = dataDir;
		this.events = events;
		this.clock = clock;
		this.zone = zone;
		this.config = RadioConfig.load(dataDir);
		for (RadioRun run : RadioRun.load(dataDir)) {
			State s = new State(run);
			s.ending = "after a restart";
			states.put(run.coordinator().id(), s);
		}
		publish();
	}

	/** @throws IllegalStateException if a file of the radio exists but is not valid */
	public static RadioService open(Path dataDir, EventLog events, Clock clock, ZoneId zone) {
		return new RadioService(new SonosClient(), dataDir, events, clock, zone);
	}

	/** Ends what a previous run of the housekeeper left behind and logs the speakers. */
	public void start() {
		executor.scheduleWithFixedDelay(this::safeTick, 0, 1, TimeUnit.SECONDS);
		executor.execute(this::logSpeakers);
	}

	@Override
	public void close() {
		executor.shutdownNow();
	}

	public RadioConfig config() {
		return config;
	}

	/** Saves the settings; they apply at once, a lower limit of the volume from the next start on. */
	public synchronized void save(RadioConfig changed) {
		changed.save(dataDir);
		config = changed;
	}

	/** What the housekeeper plays right now. */
	public List<Playing> playing() {
		return playing;
	}

	/** Why the last station did not play, {@code null} if it did. */
	public String lastProblem() {
		return lastProblem;
	}

	/** Reads all speakers at the same time. */
	public List<SpeakerStatus> speakers() {
		List<Speaker> speakers = config.speakers();
		try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<SpeakerStatus>> answers = speakers.stream().map(s -> pool.submit(() -> read(s))).toList();
			List<SpeakerStatus> result = new ArrayList<>();
			for (int i = 0; i < speakers.size(); i++) {
				try {
					result.add(answers.get(i).get());
				}
				catch (ExecutionException e) {
					log.warn("Speaker '{}' cannot be read", speakers.get(i).room(), e.getCause());
					result.add(new SpeakerStatus(speakers.get(i), null, null, null, null, "not readable"));
				}
				catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new SpeakerException("interrupted", e);
				}
			}
			return result;
		}
	}

	private SpeakerStatus read(Speaker s) {
		try {
			Description description = control.describe(s.address());
			Group group = control.group(s.address());
			return new SpeakerStatus(s, description, group, control.playback(group.coordinator()),
					control.volume(group.self()), null);
		}
		catch (SpeakerException e) {
			return new SpeakerStatus(s, null, null, null, null, e.getMessage());
		}
	}

	/**
	 * Plays a station for {@link #TEST}, also one that is not active.
	 *
	 * @throws IllegalArgumentException with a message for the admin if it cannot be played
	 */
	public void test(String speakerId, String stationId) {
		command(() -> play(speakerId, stationId, TEST, "admin"));
	}

	/** Stops what the housekeeper plays; the id is the one of {@link Playing}. */
	public void stop(String id) {
		command(() -> {
			State s = states.get(id);
			if (s != null) {
				s.ending = "stopped by the admin";
				s.nextAttempt = Instant.MIN;
				end(s);
			}
		});
	}

	/** Runs in the thread of the commands; the caller waits for the result. */
	private void command(Runnable command) {
		try {
			executor.submit(command).get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
		}
		catch (ExecutionException e) {
			if (e.getCause() instanceof IllegalArgumentException wrong) {
				throw wrong;
			}
			log.error("Error while controlling the speakers", e.getCause());
			throw new IllegalArgumentException("Internal error, see the operations log.");
		}
		catch (TimeoutException e) {
			throw new IllegalArgumentException("The speakers answer too slowly. Look at the page again in a moment.");
		}
		catch (RejectedExecutionException e) {
			throw new IllegalArgumentException("The housekeeper is stopping.");
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalArgumentException("Interrupted.");
		}
	}

	private void play(String speakerId, String stationId, Duration wanted, String by) {
		RadioConfig c = config;
		Speaker speaker = c.speaker(speakerId);
		Station station = c.station(stationId);
		if (speaker == null || station == null) {
			throw new IllegalArgumentException("The speaker or the station does not exist any more.");
		}
		lastProblem = null;
		if (c.quietAt(LocalTime.ofInstant(clock.instant(), zone))) {
			throw skipped(speaker, station, by, "quiet hours");
		}
		State state;
		try {
			Group group = control.group(speaker.address());
			Playback before = control.playback(group.coordinator());
			if (states.containsKey(group.coordinator().id())) {
				throw skipped(speaker, station, by, "the housekeeper already plays there");
			}
			if (before.playing()) {
				throw skipped(speaker, station, by, "something else is playing");
			}
			List<RadioRun.Volume> volumes = new ArrayList<>();
			for (Device member : group.members()) {
				volumes.add(new RadioRun.Volume(member, control.volume(member), volume(c, member, speaker)));
			}
			Duration length = Duration.ofMinutes(c.maxMinutes()).compareTo(wanted) < 0
					? Duration.ofMinutes(c.maxMinutes()) : wanted;
			Instant now = clock.instant();
			state = new State(new RadioRun(speaker.room(), group.coordinator(), station.name(), by,
					control.source(station), before, List.copyOf(volumes), now, now.plus(length)));
		}
		catch (SpeakerException e) {
			throw failed(speaker, station, by, e);
		}
		states.put(state.run.coordinator().id(), state);
		// Before the first command: without the file nobody would stop it after a restart
		try {
			save();
		}
		catch (RuntimeException e) {
			states.remove(state.run.coordinator().id());
			throw e;
		}
		publish();
		try {
			for (RadioRun.Volume v : state.run.volumes()) {
				control.setVolume(v.device(), v.set());
			}
			control.play(state.run.coordinator(), station);
			String uri = control.playback(state.run.coordinator()).uri();
			if (!uri.isEmpty() && !uri.equals(state.run.uri())) {
				state.run = state.run.withUri(uri);
				save();
			}
		}
		catch (SpeakerException e) {
			IllegalArgumentException problem = failed(speaker, station, by, e);
			state.ending = "not started";
			end(state);
			throw problem;
		}
		try {
			control.sleepTimer(state.run.coordinator(),
					Duration.between(clock.instant(), state.run.endsAt()).plus(RESERVE));
		}
		catch (SpeakerException e) {
			log.warn("Speaker '{}': the sleep timer cannot be set: {}", speaker.room(), e.getMessage());
		}
		event("started", state.run, state.run.station() + " for "
				+ describe(Duration.between(state.run.startedAt(), state.run.endsAt())));
	}

	/** Each room gets its own volume, a room that is not configured the one of the chosen speaker. */
	private static int volume(RadioConfig c, Device member, Speaker chosen) {
		int volume = c.speakers()
			.stream()
			.filter(s -> s.address().equals(member.host()))
			.findFirst()
			.orElse(chosen)
			.volume();
		return Math.min(volume, c.maxVolume());
	}

	private void safeTick() {
		try {
			tick();
		}
		catch (RuntimeException e) {
			log.error("Error while controlling the speakers", e);
		}
	}

	/** Ends what is due. Runs in the thread of the commands. */
	void tick() {
		Instant now = clock.instant();
		for (State s : List.copyOf(states.values())) {
			if (s.ending == null) {
				if (!s.run.endsAt().isAfter(now)) {
					s.ending = "time is over";
				}
				else if (config.quietAt(LocalTime.ofInstant(now, zone))) {
					s.ending = "quiet hours";
				}
				else if (!s.checked && !s.run.startedAt().plus(CHECK_AFTER).isAfter(now)) {
					s.checked = true;
					check(s);
				}
			}
			if (s.ending != null && !s.nextAttempt.isAfter(now)) {
				end(s);
			}
		}
	}

	/** Whether the stream really plays; a wrong address shows only after the start. */
	private void check(State s) {
		try {
			Playback p = control.playback(s.run.coordinator());
			if (p.uri().equals(s.run.uri()) && !p.playing()) {
				lastProblem = s.run.station() + " did not play in " + s.run.room()
						+ ". Check the stream address, or somebody pressed stop.";
				s.ending = "the stream does not play";
			}
		}
		catch (SpeakerException e) {
			log.warn("Speaker '{}' cannot be checked: {}", s.run.room(), e.getMessage());
		}
	}

	/** Stops and restores; may be repeated after a failure at any point. */
	private void end(State s) {
		RadioRun run = s.run;
		String result = s.ending;
		try {
			Playback now = control.playback(run.coordinator());
			boolean ours = now.uri().equals(run.uri());
			if (ours) {
				if (now.playing()) {
					control.stop(run.coordinator());
				}
			}
			if (ours || !now.playing()) {
				for (RadioRun.Volume v : run.volumes()) {
					// A volume somebody has changed meanwhile stays
					if (control.volume(v.device()) == v.set()) {
						control.setVolume(v.device(), v.before());
					}
				}
			}
			else {
				result += "; left alone, because something else is playing";
			}
			if (ours) {
				restore(run);
			}
		}
		catch (SpeakerException e) {
			Instant now = clock.instant();
			if (now.isAfter(run.endsAt().plus(GIVE_UP))) {
				finished(s);
				event("given_up", run, run.station() + ": " + e.getMessage());
				return;
			}
			s.nextAttempt = now.plus(RETRY);
			if (!s.reported) {
				s.reported = true;
				log.warn("Speaker '{}' cannot be stopped, further attempts follow: {}", run.room(), e.getMessage());
				event("stop_failed", run, run.station() + ": " + e.getMessage());
			}
			return;
		}
		finished(s);
		event("stopped", run, run.station() + ": " + result);
	}

	/** Puts the source back, as far as possible, and switches our sleep timer off. */
	private void restore(RadioRun run) {
		try {
			control.sleepTimer(run.coordinator(), null);
		}
		catch (SpeakerException e) {
			log.info("Speaker '{}': the sleep timer cannot be switched off: {}", run.room(), e.getMessage());
		}
		try {
			control.restore(run.coordinator(), run.before());
		}
		catch (SpeakerException e) {
			// It is silent and has its volume back; that is all that matters
			log.info("Speaker '{}': the source chosen before cannot be restored: {}", run.room(), e.getMessage());
		}
	}

	private void finished(State s) {
		states.remove(s.run.coordinator().id());
		save();
		publish();
	}

	private void save() {
		RadioRun.save(dataDir, states.values().stream().map(s -> s.run).toList());
	}

	private void publish() {
		playing = states.values()
			.stream()
			.map(s -> new Playing(s.run.coordinator().id(), s.run.room(), s.run.station(), s.run.endsAt()))
			.toList();
	}

	private void logSpeakers() {
		for (SpeakerStatus s : speakers()) {
			if (s.error() == null) {
				log.info("Speaker '{}' at {}: {}, room '{}'", s.speaker().room(), s.speaker().address(),
						s.description().model(), s.description().room());
			}
			else {
				log.warn("Speaker '{}' at {}: {}", s.speaker().room(), s.speaker().address(), s.error());
				events.write(Event.of(EventGroup.RADIO, "not_reachable").withBy("housekeeper")
					.withNote(s.speaker().room() + ": " + s.error()));
			}
		}
	}

	private IllegalArgumentException skipped(Speaker speaker, Station station, String by, String reason) {
		log.info("{} is not played in '{}': {}", station.name(), speaker.room(), reason);
		events.write(Event.of(EventGroup.RADIO, "skipped").withBy(by)
			.withNote(speaker.room() + ": " + station.name() + ": " + reason));
		return new IllegalArgumentException("Not played in " + speaker.room() + ": " + reason + ".");
	}

	private IllegalArgumentException failed(Speaker speaker, Station station, String by, SpeakerException e) {
		log.warn("{} cannot be played in '{}': {}", station.name(), speaker.room(), e.getMessage());
		events.write(Event.of(EventGroup.RADIO, "failed").withBy(by)
			.withNote(speaker.room() + ": " + station.name() + ": " + e.getMessage()));
		return new IllegalArgumentException("Not played in " + speaker.room() + ": " + e.getMessage() + ".");
	}

	private void event(String type, RadioRun run, String note) {
		log.info("Radio in '{}' {}: {}", run.room(), type, note);
		events.write(Event.of(EventGroup.RADIO, type).withBy(run.by()).withNote(run.room() + ": " + note));
	}

	private static String describe(Duration d) {
		return d.toSeconds() < 120 ? d.toSeconds() + " s" : d.toMinutes() + " min";
	}

}
