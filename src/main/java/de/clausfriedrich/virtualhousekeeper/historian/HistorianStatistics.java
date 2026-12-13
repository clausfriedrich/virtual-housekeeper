package de.clausfriedrich.virtualhousekeeper.historian;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.ConditionValues;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;

/**
 * The values of the triggers' historian conditions (minimum, maximum, mean over the last hours).
 * They are fetched in the background every {@link #REFRESH} and after a trigger was saved, so a
 * clock tick of the scheduler never waits for the network. A value older than {@link #MAX_AGE},
 * or none at all (CCU-Historian not configured or not reachable), is "not known": the condition
 * then counts as fulfilled and the trigger runs as planned.
 */
public final class HistorianStatistics implements ConditionValues, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(HistorianStatistics.class);

	static final Duration REFRESH = Duration.ofMinutes(10);

	static final Duration MAX_AGE = Duration.ofMinutes(30);

	/** At most this many data points per call of the CCU-Historian. */
	static final int BATCH = 20;

	/** State of the connection, for the admin pages and /status. */
	public record Status(boolean enabled, Instant lastSuccess, Instant lastError, String error) {
	}

	private record Key(long id, int hours) {
	}

	private record Entry(HistorianClient.Statistics statistics, Instant fetchedAt) {
	}

	private final HistorianClient client;

	private final TriggerRepository triggers;

	private final Clock clock;

	private final Map<Key, Entry> cache = new ConcurrentHashMap<>();

	private ScheduledExecutorService executor;

	private volatile Instant lastSuccess;

	private volatile Instant lastError;

	private volatile String error;

	/** @param client {@code null} if the CCU-Historian is not configured */
	public HistorianStatistics(HistorianClient client, TriggerRepository triggers, Clock clock) {
		this.client = client;
		this.triggers = triggers;
		this.clock = clock;
	}

	/** Fetches at once and then regularly on an own thread; does nothing without a client. */
	public synchronized void start() {
		if (client == null) {
			return;
		}
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "historian");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::refreshSafely, 0, REFRESH.toSeconds(), TimeUnit.SECONDS);
		triggers.addListener(id -> {
			try {
				executor.execute(this::refreshSafely);
			}
			catch (RejectedExecutionException e) {
				// stopped
			}
		});
	}

	private void refreshSafely() {
		try {
			refresh();
		}
		catch (RuntimeException e) {
			log.error("Error while reading statistics from the CCU-Historian", e);
		}
	}

	/** Fetches the statistics of all historian conditions of the active triggers. */
	void refresh() {
		if (client == null) {
			return;
		}
		Map<Integer, TreeSet<Long>> byHours = new TreeMap<>();
		for (Trigger t : triggers.list()) {
			if (!t.active()) {
				continue;
			}
			for (Condition c : t.conditions()) {
				if (c.historian()) {
					byHours.computeIfAbsent(c.hours(), h -> new TreeSet<>()).add(c.historianId());
				}
			}
		}
		for (Map.Entry<Integer, TreeSet<Long>> group : byHours.entrySet()) {
			List<Long> ids = new ArrayList<>(group.getValue());
			for (int i = 0; i < ids.size(); i += BATCH) {
				List<Long> batch = ids.subList(i, Math.min(ids.size(), i + BATCH));
				try {
					Map<Long, HistorianClient.Statistics> values = client.statistics(batch, group.getKey());
					Instant now = clock.instant();
					for (Long id : batch) {
						HistorianClient.Statistics s = values.get(id);
						if (s == null) {
							cache.remove(new Key(id, group.getKey()));
						}
						else {
							cache.put(new Key(id, group.getKey()), new Entry(s, now));
						}
					}
					if (error != null) {
						log.info("CCU-Historian reachable again.");
					}
					lastSuccess = now;
					error = null;
				}
				catch (RuntimeException e) {
					String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
					if (!message.equals(error)) {
						log.warn("CCU-Historian not readable, its conditions count as fulfilled: {}", message);
					}
					error = message;
					lastError = clock.instant();
				}
			}
		}
	}

	@Override
	public Optional<BigDecimal> statistic(long historianId, Condition.Statistic statistic, int hours) {
		Entry e = cache.get(new Key(historianId, hours));
		if (e == null || e.fetchedAt().plus(MAX_AGE).isBefore(clock.instant())) {
			return Optional.empty();
		}
		return Optional.ofNullable(switch (statistic) {
			case MIN -> e.statistics().min();
			case MAX -> e.statistics().max();
			case MEAN -> e.statistics().mean();
		});
	}

	public Status status() {
		return new Status(client != null, lastSuccess, lastError, error);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
		if (client != null) {
			client.close();
		}
	}

}
