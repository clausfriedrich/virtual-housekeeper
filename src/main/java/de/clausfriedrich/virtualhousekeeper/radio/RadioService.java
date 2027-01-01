package de.clausfriedrich.virtualhousekeeper.radio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.events.EventLog;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Description;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Device;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Group;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl.Playback;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioSwitch;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioTarget;
import de.clausfriedrich.virtualhousekeeper.variables.JsonFiles;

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
public final class RadioService implements RadioSwitch, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(RadioService.class);

	/** How long the admin listens to a station. */
	public static final Duration TEST = Duration.ofSeconds(30);

	/** The sleep timer of the speaker ends this much later than planned, so that it only acts if we do not. */
	static final Duration RESERVE = Duration.ofMinutes(1);

	/** After this time a stream has to play. */
	static final Duration CHECK_AFTER = Duration.ofSeconds(10);

	/** How often is checked whether it still plays, e.g. because somebody pressed stop. */
	static final Duration CHECK_EVERY = Duration.ofMinutes(1);

	static final Duration RETRY = Duration.ofSeconds(30);

	/** After this time without success, stopping is given up. */
	static final Duration GIVE_UP = Duration.ofHours(12);

	private static final String SEED_FILE = "radio-seed.json";

	private static final String AI = "ai";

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

	/**
	 * What the housekeeper plays right now.
	 *
	 * @param by {@code admin}, {@code ai} or {@code trigger}
	 */
	public record Playing(String id, String room, String station, Instant endsAt, String by, int volume) {
	}

	/** What is to be played, and for whom. */
	private record Order(Speaker speaker, Station station, Duration length, String by, Map<String, Integer> volumes,
			RadioSwitch.Run trigger) {
	}

	/** The speaker does not do what it is told; another one may. */
	private static final class NotPlayable extends IllegalArgumentException {

		private static final long serialVersionUID = 1L;

		NotPlayable(String message) {
			super(message);
		}

	}

	/** Guarded by the thread of the commands. */
	private static final class State {

		RadioRun run;

		Instant nextCheck;

		boolean checked;

		/** Whether the trigger was told that it plays. */
		boolean started;

		/** Whether the trigger itself ended it; it may already have started a new one for the same window. */
		boolean endedByTrigger;

		/** Why it ends, {@code null} while it plays. */
		String ending;

		Instant nextAttempt = Instant.MIN;

		boolean reported;

		State(RadioRun run) {
			this.run = run;
			this.nextCheck = run.startedAt().plus(CHECK_AFTER);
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

	/** The windows of triggers that play or are about to, by holder. */
	private final Map<String, RadioSwitch.Run> windows = new ConcurrentHashMap<>();

	/** Those of a previous run of the housekeeper that no trigger has asked for yet. */
	private final Set<String> unclaimed = ConcurrentHashMap.newKeySet();

	private final List<Consumer<RadioSwitch.Event>> listeners = new CopyOnWriteArrayList<>();

	private final String seed;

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
		this.seed = seed(dataDir);
		for (RadioRun run : RadioRun.load(dataDir)) {
			State s = new State(run);
			if (run.trigger() == null) {
				s.ending = "after a restart";
			}
			else {
				// Goes on if its window does; the scheduler says so before start()
				s.started = true;
				windows.put(run.holder(), run.trigger());
				unclaimed.add(run.holder());
			}
			states.put(run.coordinator().id(), s);
		}
		publish();
	}

	/** @throws IllegalStateException if a file of the radio exists but is not valid */
	public static RadioService open(Path dataDir, EventLog events, Clock clock, ZoneId zone) {
		return new RadioService(new SonosClient(), dataDir, events, clock, zone);
	}

	/**
	 * Ends what a previous run of the housekeeper left behind and logs the speakers. To be called after the
	 * triggers were started, so that the radio of a window that is still running goes on.
	 */
	public void start() {
		for (String holder : List.copyOf(unclaimed)) {
			end(holder, "after a restart");
		}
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
		command(() -> play(order(speakerId, stationId, TEST, "admin", Map.of())));
	}

	/** Stops what the housekeeper plays; the id is the one of {@link Playing}. */
	public void stop(String id) {
		command(() -> {
			State s = states.get(id);
			if (s != null) {
				endNow(s, "stopped by the admin");
			}
		});
	}

	/**
	 * Plays a station for the AI, within the limits and only on speakers the admin released for it.
	 *
	 * @param volume {@code null} for the one of the speaker
	 * @throws IllegalArgumentException with a message for the AI if it cannot be played
	 */
	public Playing playForAi(String speakerId, String stationId, Duration length, Integer volume) {
		List<Playing> result = new ArrayList<>();
		command(() -> {
			Order o = order(speakerId, stationId, length, AI, volume == null ? Map.of() : Map.of(speakerId, volume));
			if (!o.speaker().aiMayControl()) {
				throw new IllegalArgumentException(notReleased(o.speaker().room()));
			}
			if (!o.station().active()) {
				throw new IllegalArgumentException("The station '" + o.station().name() + "' is not active.");
			}
			String id = play(o).run.coordinator().id();
			playing.stream().filter(p -> p.id().equals(id)).forEach(result::add);
		});
		return result.getFirst();
	}

	/**
	 * Stops what the housekeeper plays on a speaker, for the AI.
	 *
	 * @throws IllegalArgumentException with a message for the AI if nothing was stopped
	 */
	public void stopForAi(String speakerId) {
		command(() -> {
			RadioConfig c = config;
			Speaker speaker = c.speaker(speakerId);
			if (speaker == null) {
				throw new IllegalArgumentException("The speaker does not exist any more.");
			}
			if (!speaker.aiMayControl()) {
				throw new IllegalArgumentException(notReleased(speaker.room()));
			}
			State s = states.values()
				.stream()
				.filter(x -> x.run.room().equals(speaker.room())
						|| x.run.volumes().stream().anyMatch(v -> v.device().host().equals(speaker.address())))
				.findFirst()
				.orElseThrow(() -> new IllegalArgumentException(
						"The housekeeper plays nothing in " + speaker.room() + "."));
			if (s.run.volumes().size() > 1) {
				s.run.volumes().forEach(v -> checkReleased(c, v.device()));
			}
			endNow(s, "stopped by the AI");
			if (states.containsValue(s)) {
				throw new IllegalArgumentException("The speaker cannot be stopped right now; further attempts follow.");
			}
		});
	}

	/** In a group the radio plays in all rooms, so all of them must be released. */
	private static void checkReleased(RadioConfig c, Device member) {
		if (c.speakers().stream().noneMatch(s -> s.address().equals(member.host()) && s.aiMayControl())) {
			throw new IllegalArgumentException("The speaker is in a group: " + notReleased(member.room()));
		}
	}

	private static String notReleased(String room) {
		return "The admin has not released the speaker in " + room + " for the AI.";
	}

	@Override
	public boolean start(RadioSwitch.Run run) {
		unclaimed.remove(run.holder());
		boolean on = windows.put(run.holder(), run) != null;
		later(() -> {
			if (on) {
				extend(run);
			}
			else {
				startWindow(run);
			}
		});
		return on;
	}

	@Override
	public void end(String holder, String reason) {
		unclaimed.remove(holder);
		if (windows.remove(holder) != null) {
			later(() -> states.values()
				.stream()
				.filter(s -> holder.equals(s.run.holder()) && s.ending == null)
				.findFirst()
				.ifPresent(s -> {
					s.endedByTrigger = true;
					endNow(s, reason(reason));
				}));
		}
	}

	/** The scheduler says {@code end} or e.g. {@code end (simulation stopped)}. */
	private static String reason(String kind) {
		return kind.equals("end") ? "time is over"
				: kind.startsWith("end (") && kind.endsWith(")") ? kind.substring(5, kind.length() - 1) : kind;
	}

	@Override
	public void simulationStopped() {
		later(() -> List.copyOf(states.values())
			.stream()
			.filter(s -> AI.equals(s.run.by()) && s.ending == null)
			.forEach(s -> endNow(s, "simulation stopped")));
	}

	@Override
	public void addListener(Consumer<RadioSwitch.Event> listener) {
		listeners.add(listener);
	}

	@Override
	public RandomGenerator random(String text) {
		try {
			byte[] hash = MessageDigest.getInstance("SHA-256").digest((seed + text).getBytes(StandardCharsets.UTF_8));
			return new Random(ByteBuffer.wrap(hash).getLong());
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static String seed(Path dataDir) {
		Path file = dataDir.resolve(SEED_FILE);
		Map<String, Object> root = JsonFiles.read(file);
		String seed = root == null ? null : JsonFiles.string(root, "seed", file);
		if (seed == null) {
			byte[] bytes = new byte[16];
			new SecureRandom().nextBytes(bytes);
			seed = HexFormat.of().formatHex(bytes);
			JsonFiles.write(file, Map.of("seed", seed));
		}
		return seed;
	}

	@Override
	public String room(RadioTarget target) {
		return speakers(config, target).stream().findFirst().map(Speaker::room).orElse("no speaker");
	}

	@Override
	public String station(RadioTarget target) {
		return stations(config, target).stream().findFirst().map(Station::name).orElse("no active station");
	}

	/** E.g. {@code radio in Küche (15) or Büro (12): SWR3; on 60 % of the days}. */
	public String describe(RadioTarget target, boolean calendar) {
		RadioConfig c = config;
		return "radio in "
				+ String.join(" or ",
						speakers(c, target).stream().map(s -> s.room() + " (" + target.speakers().get(s.id()) + ")").toList())
				+ ": " + String.join(" or ", target.stations().stream().map(c::station).filter(s -> s != null)
					.map(s -> s.name() + (s.active() ? "" : " (off)")).toList())
				+ (calendar || target.percent() == 100 ? "" : "; on " + target.percent() + " % of the days");
	}

	/** The speakers of the target that still exist, in its order. */
	private static List<Speaker> speakers(RadioConfig c, RadioTarget target) {
		return target.speakers().keySet().stream().map(c::speaker).filter(s -> s != null).toList();
	}

	/** The stations of the target that may be chosen, in its order. */
	private static List<Station> stations(RadioConfig c, RadioTarget target) {
		return target.stations().stream().map(c::station).filter(s -> s != null && s.active()).toList();
	}

	/** Runs in the thread of the commands; nobody waits for the result. */
	private void later(Runnable command) {
		try {
			executor.execute(() -> {
				try {
					command.run();
				}
				catch (RuntimeException e) {
					log.error("Error while controlling the speakers", e);
				}
			});
		}
		catch (RejectedExecutionException e) {
			log.info("The housekeeper is stopping; the radio is ended after the next start.");
		}
	}

	/** Plays on the first speaker that can be used. If something else plays there, the window is skipped. */
	private void startWindow(RadioSwitch.Run run) {
		RadioConfig c = config;
		List<Speaker> speakers = speakers(c, run.target());
		List<Station> stations = stations(c, run.target());
		String problem = speakers.isEmpty() ? "its speakers do not exist any more" : "it has no active station";
		String device = null;
		if (speakers.isEmpty() || stations.isEmpty()) {
			events.write(entry("skipped").withBy("trigger").withTrigger(run.triggerName())
				.withNote(problem));
		}
		else {
			for (Speaker speaker : speakers) {
				device = speaker.room() + ": " + stations.getFirst().name();
				Duration length = Duration.between(clock.instant(), run.until());
				if (!length.isPositive()) {
					problem = "the window is over";
					break;
				}
				try {
					play(new Order(speaker, stations.getFirst(), length, "trigger", run.target().speakers(), run))
						.started = true;
					tell(run, RadioSwitch.Kind.STARTED, device, "ok");
					return;
				}
				catch (NotPlayable e) {
					problem = e.getMessage();
				}
				catch (IllegalArgumentException e) {
					problem = e.getMessage();
					break;
				}
				catch (RuntimeException e) {
					log.error("Error while starting the radio", e);
					problem = "internal error, see the operations log";
					break;
				}
			}
		}
		windows.remove(run.holder(), run);
		tell(run, RadioSwitch.Kind.SKIPPED, device, problem);
	}

	/** The window has a new end, or goes on after a restart. */
	private void extend(RadioSwitch.Run run) {
		for (State s : states.values()) {
			if (run.holder().equals(s.run.holder()) && s.ending == null) {
				Instant latest = s.run.startedAt().plus(Duration.ofMinutes(config.maxMinutes()));
				Instant end = run.until().isBefore(latest) ? run.until() : latest;
				boolean changed = !end.equals(s.run.endsAt());
				s.run = s.run.withEnd(end, run);
				if (changed) {
					save();
					publish();
					sleepTimer(s.run);
				}
			}
		}
	}

	private void tell(RadioSwitch.Run run, RadioSwitch.Kind kind, String device, String detail) {
		if (run != null) {
			listeners.forEach(l -> l.accept(new RadioSwitch.Event(run, kind, device, detail)));
		}
	}

	private void endNow(State s, String reason) {
		s.ending = reason;
		s.nextAttempt = Instant.MIN;
		end(s);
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

	private Order order(String speakerId, String stationId, Duration length, String by, Map<String, Integer> volumes) {
		Speaker speaker = config.speaker(speakerId);
		Station station = config.station(stationId);
		if (speaker == null || station == null) {
			throw new IllegalArgumentException("The speaker or the station does not exist any more.");
		}
		return new Order(speaker, station, length, by, volumes, null);
	}

	private State play(Order o) {
		RadioConfig c = config;
		Speaker speaker = o.speaker();
		Station station = o.station();
		lastProblem = null;
		if (c.quietAt(LocalTime.ofInstant(clock.instant(), zone))) {
			throw skipped(o, "quiet hours");
		}
		State state;
		try {
			Group group = control.group(speaker.address());
			Playback before = control.playback(group.coordinator());
			State old = states.get(group.coordinator().id());
			if (old != null && old.ending != null) {
				// Left over, e.g. from before a restart
				endNow(old, old.ending);
				before = control.playback(group.coordinator());
			}
			if (AI.equals(o.by())) {
				group.members().stream().filter(m -> !m.equals(group.self())).forEach(m -> checkReleased(c, m));
			}
			if (states.containsKey(group.coordinator().id())) {
				throw skipped(o, "the housekeeper already plays there");
			}
			if (before.playing()) {
				throw skipped(o, "something else is playing");
			}
			List<RadioRun.Volume> volumes = new ArrayList<>();
			for (Device member : group.members()) {
				volumes.add(new RadioRun.Volume(member, control.volume(member), volume(c, member, group, o)));
			}
			Duration length = Duration.ofMinutes(c.maxMinutes()).compareTo(o.length()) < 0
					? Duration.ofMinutes(c.maxMinutes()) : o.length();
			Instant now = clock.instant();
			state = new State(new RadioRun(speaker.room(), group.coordinator(), station.name(), o.by(),
					control.source(station), before, List.copyOf(volumes), now, now.plus(length), o.trigger()));
		}
		catch (SpeakerException e) {
			throw failed(o, e);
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
			IllegalArgumentException problem = failed(o, e);
			endNow(state, "not started");
			throw problem;
		}
		sleepTimer(state.run);
		event("started", state.run, state.run.station() + " for "
				+ describe(Duration.between(state.run.startedAt(), state.run.endsAt())));
		return state;
	}

	private void sleepTimer(RadioRun run) {
		try {
			control.sleepTimer(run.coordinator(), Duration.between(clock.instant(), run.endsAt()).plus(RESERVE));
		}
		catch (SpeakerException e) {
			log.warn("Speaker '{}': the sleep timer cannot be set: {}", run.room(), e.getMessage());
		}
	}

	/**
	 * Each room gets the volume of the order or else its own, a room that is not configured the one of the
	 * chosen speaker.
	 */
	private static int volume(RadioConfig c, Device member, Group group, Order o) {
		Speaker speaker = member.equals(group.self()) ? o.speaker() : c.speakers()
			.stream()
			.filter(s -> s.address().equals(member.host()))
			.findFirst()
			.orElse(o.speaker());
		return Math.min(o.volumes().getOrDefault(speaker.id(), speaker.volume()), c.maxVolume());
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
				else if (!s.nextCheck.isAfter(now)) {
					s.nextCheck = now.plus(CHECK_EVERY);
					check(s);
					s.checked = true;
				}
			}
			if (s.ending != null && !s.nextAttempt.isAfter(now)) {
				end(s);
			}
		}
	}

	/** Whether it really plays: a wrong address shows only after the start, and somebody may press stop. */
	private void check(State s) {
		try {
			Playback p = control.playback(s.run.coordinator());
			if (!p.uri().equals(s.run.uri())) {
				s.ending = "something else was chosen";
			}
			else if (!p.playing() && s.checked) {
				s.ending = "it does not play any more";
			}
			else if (!p.playing()) {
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
				ended(s, e.getMessage());
				return;
			}
			s.nextAttempt = now.plus(RETRY);
			if (!s.reported) {
				s.reported = true;
				log.warn("Speaker '{}' cannot be stopped, further attempts follow: {}", run.room(), e.getMessage());
				event("stop_failed", run, run.station() + ": " + e.getMessage());
				if (s.started) {
					tell(run.trigger(), RadioSwitch.Kind.END_FAILED, run.room() + ": off", e.getMessage());
					s.run = run.withoutVariable();
					save();
				}
			}
			return;
		}
		finished(s);
		event("stopped", run, run.station() + ": " + result);
		ended(s, result);
	}

	private void ended(State s, String detail) {
		RadioSwitch.Run window = s.run.trigger();
		if (!s.started || window == null) {
			return;
		}
		boolean early = !s.endedByTrigger && clock.instant().isBefore(window.until());
		if (!s.endedByTrigger) {
			windows.remove(window.holder());
		}
		tell(window, early ? RadioSwitch.Kind.ENDED_EARLY : RadioSwitch.Kind.ENDED, s.run.room() + ": off", detail);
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
			.map(s -> new Playing(s.run.coordinator().id(), s.run.room(), s.run.station(), s.run.endsAt(),
					s.run.by(), s.run.volumes().getFirst().set()))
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
				events.write(entry("not_reachable").withBy("housekeeper")
					.withNote(s.speaker().room() + ": " + s.error()));
			}
		}
	}

	private IllegalArgumentException skipped(Order o, String reason) {
		log.info("{} is not played in '{}': {}", o.station().name(), o.speaker().room(), reason);
		events.write(entry("skipped", o).withNote(o.speaker().room() + ": " + o.station().name() + ": " + reason));
		return new IllegalArgumentException("Not played in " + o.speaker().room() + ": " + reason + ".");
	}

	private IllegalArgumentException failed(Order o, SpeakerException e) {
		log.warn("{} cannot be played in '{}': {}", o.station().name(), o.speaker().room(), e.getMessage());
		events.write(entry("failed", o).withNote(o.speaker().room() + ": " + o.station().name() + ": " + e.getMessage()));
		return new NotPlayable("Not played in " + o.speaker().room() + ": " + e.getMessage() + ".");
	}

	/** An entry of the event log; the plain name Event is the one of {@link RadioSwitch} here. */
	private static de.clausfriedrich.virtualhousekeeper.events.Event entry(String type) {
		return de.clausfriedrich.virtualhousekeeper.events.Event.of(EventGroup.RADIO, type);
	}

	private static de.clausfriedrich.virtualhousekeeper.events.Event entry(String type, Order o) {
		return entry(type).withBy(o.by())
			.withTrigger(o.trigger() == null ? null : o.trigger().triggerName());
	}

	private void event(String type, RadioRun run, String note) {
		log.info("Radio in '{}' {}: {}", run.room(), type, note);
		events.write(entry(type).withBy(run.by())
			.withTrigger(run.trigger() == null ? null : run.trigger().triggerName())
			.withNote(run.room() + ": " + note));
	}

	private static String describe(Duration d) {
		return d.toSeconds() < 120 ? d.toSeconds() + " s" : d.toMinutes() + " min";
	}

}
