package de.clausfriedrich.virtualhousekeeper.climate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.triggers.Condition;
import de.clausfriedrich.virtualhousekeeper.triggers.ConditionValues;

/**
 * Keeps the state of the air conditioners from Sensibo, read every {@link #FETCH}, and
 * soon after the housekeeper has switched one ({@link ClimateRuns}). It also gives the values of the climate conditions of the triggers, e.g.
 * {@code climate:Wohnzimmer temp > 26}.
 * <p>
 * After an error the last state counts for up to {@link #MAX_AGE}. Then, and for a device that is
 * offline, a value is not known. If Sensibo asks to wait longer than {@link #FETCH}, that is respected.
 */
public final class ClimateService implements ConditionValues.Climate, AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(ClimateService.class);

	/** Sensibo limits frequent calls without naming a number. */
	static final Duration FETCH = Duration.ofMinutes(5);

	static final Duration MAX_AGE = Duration.ofMinutes(16);

	private static final Duration TICK = Duration.ofSeconds(30);

	/**
	 * @param devices     the devices of the last successful query; empty if they are too old or none was read
	 * @param lastSuccess {@code null} before the first successful query
	 * @param error       of the last query, {@code null} if it was fine
	 */
	public record Status(boolean configured, List<AirConditioner> devices, Instant lastSuccess, String error) {
	}

	private final Supplier<List<AirConditioner>> source;

	private final Clock clock;

	private volatile Status last;

	private Instant nextFetch;

	/** Whether Sensibo itself asked to wait until {@link #nextFetch}. */
	private boolean askedToWait;

	/** An additional reading, {@code null} for none. */
	private volatile Instant refreshAt;

	private ScheduledExecutorService executor;

	/** @param source {@link SensiboClient#read()}, {@code null} if Sensibo is not configured */
	public ClimateService(Supplier<List<AirConditioner>> source, Clock clock) {
		this.source = source;
		this.clock = clock;
		this.last = new Status(source != null, List.of(), null, null);
	}

	public synchronized void start() {
		if (source == null) {
			return;
		}
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread thread = new Thread(r, "climate");
			thread.setDaemon(true);
			return thread;
		});
		executor.scheduleWithFixedDelay(this::tick, 0, TICK.toSeconds(), TimeUnit.SECONDS);
	}

	@Override
	public synchronized void close() {
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
	}

	/** Reads the devices if it is time. Runs in one thread only. */
	void tick() {
		Instant now = clock.instant();
		Instant refresh = refreshAt;
		boolean refreshDue = refresh != null && !now.isBefore(refresh);
		if (source == null || nextFetch != null && now.isBefore(nextFetch) && (!refreshDue || askedToWait)) {
			return;
		}
		if (refreshDue) {
			refreshAt = null;
		}
		Duration wait = FETCH;
		askedToWait = false;
		Status before = last;
		try {
			List<AirConditioner> devices = source.get();
			last = new Status(true, devices, clock.instant(), null);
			if (before.lastSuccess() == null || before.error() != null) {
				log.info("Sensibo readable, {} device(s).", devices.size());
			}
		}
		catch (RuntimeException e) {
			String message = e instanceof SensiboException ? e.getMessage() : e.getClass().getSimpleName();
			if (!message.equals(before.error())) {
				log.warn("Sensibo not readable: {}", message);
			}
			last = new Status(true, before.devices(), before.lastSuccess(), message);
			if (e instanceof SensiboException s && s.retryAfter() != null && s.retryAfter().compareTo(wait) > 0) {
				wait = s.retryAfter();
				askedToWait = true;
			}
		}
		nextFetch = now.plus(wait);
	}

	/** Reads the devices again at this time, unless Sensibo asked to wait longer. */
	void refreshAt(Instant time) {
		refreshAt = time;
	}

	public Status status() {
		Status s = last;
		boolean current = s.lastSuccess() != null && !s.lastSuccess().plus(MAX_AGE).isBefore(clock.instant());
		return current ? s : new Status(s.configured(), List.of(), s.lastSuccess(), s.error());
	}

	@Override
	public Optional<BigDecimal> number(String room, Condition.Climate value) {
		return device(room).map(d -> switch (value) {
			case TEMP -> d.temperature();
			case HUMIDITY -> d.humidity();
			case POWER -> null;
		});
	}

	@Override
	public Optional<Boolean> on(String room) {
		return device(room).map(AirConditioner::on);
	}

	/** The device of the room; none if it is offline or several have the name. */
	private Optional<AirConditioner> device(String room) {
		List<AirConditioner> found = status().devices().stream().filter(d -> d.name().equalsIgnoreCase(room)).toList();
		return found.size() == 1 && found.getFirst().online() ? Optional.of(found.getFirst()) : Optional.empty();
	}

}
