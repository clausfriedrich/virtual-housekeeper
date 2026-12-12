package de.clausfriedrich.virtualhousekeeper.events;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.databind.json.JsonMapper;

/**
 * The event log: one line of JSON per event. The line is built here, so field names, format version
 * and time stamp are in our hands; where it goes is decided by the sink. In operation the sink is
 * the SLF4J logger {@value #LOGGER_NAME}, which Logback writes to one file per day
 * ({@code DATA_DIR/logs/events-YYYY-MM-DD.jsonl}, see {@code logback.xml}) without passing it on to
 * the operations log.
 * <p>
 * Fields of a line, in this order; fields without a value are left out:
 * {@code v} (format version), {@code time} (ISO 8601 with offset), {@code op} (operation ID),
 * {@code group}, {@code type}, {@code by}, {@code trigger}, {@code variable}, {@code old}, {@code new},
 * {@code camera}, {@code category}, {@code note}.
 * <p>
 * Writing never throws: an error while logging must never block or abort a switching action.
 */
public final class EventLog {

	public static final int FORMAT_VERSION = 1;

	/** Name of the SLF4J logger the events go to; configured in {@code logback.xml}. */
	public static final String LOGGER_NAME = "events";

	private static final Logger log = LoggerFactory.getLogger(EventLog.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** ISO 8601 with milliseconds, always three digits, and offset ({@code Z} for UTC). */
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX");

	private final Clock clock;

	private final ZoneId zone;

	private final Consumer<String> sink;

	/**
	 * @param clock time of the events
	 * @param zone  time zone of the time stamps; they always carry the offset
	 * @param sink  receives each finished line, without line break
	 */
	public EventLog(Clock clock, ZoneId zone, Consumer<String> sink) {
		this.clock = Objects.requireNonNull(clock, "clock");
		this.zone = Objects.requireNonNull(zone, "zone");
		this.sink = Objects.requireNonNull(sink, "sink");
	}

	/** The event log of the running server: lines go to the logger {@value #LOGGER_NAME}. */
	public static EventLog toLogger(Clock clock, ZoneId zone) {
		Logger events = LoggerFactory.getLogger(LOGGER_NAME);
		return new EventLog(clock, zone, events::info);
	}

	/** An event log that throws every event away, for tests that do not look at events. */
	public static EventLog discarding() {
		return new EventLog(Clock.systemUTC(), ZoneId.of("UTC"), line -> {
		});
	}

	/** A new operation ID, to tie the events of one chain together. */
	public static String newOperationId() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	/**
	 * Writes the event. Never throws; a failure is reported in the operations log.
	 *
	 * @return the operation ID of the event, newly created if the event had none
	 */
	public String write(Event event) {
		String operationId = event.operationId() != null ? event.operationId() : newOperationId();
		try {
			sink.accept(toLine(event.withOperationId(operationId), clock.instant()));
		}
		catch (RuntimeException | LinkageError e) {
			try {
				log.warn("Could not write the event {}/{} to the event log: {}", event.group().id(), event.type(),
						e.toString());
			}
			catch (RuntimeException | LinkageError ignored) {
				// Nothing left to report to; the switching action goes on regardless.
			}
		}
		return operationId;
	}

	/** One event as a single line of JSON. */
	String toLine(Event event, Instant time) {
		Map<String, Object> line = new LinkedHashMap<>();
		line.put("v", FORMAT_VERSION);
		line.put("time", TIME.format(time.truncatedTo(ChronoUnit.MILLIS).atZone(zone)));
		putIfNotNull(line, "op", event.operationId());
		line.put("group", event.group().id());
		line.put("type", event.type());
		putIfNotNull(line, "by", event.by());
		putIfNotNull(line, "trigger", event.trigger());
		putIfNotNull(line, "variable", event.variable());
		putIfNotNull(line, "old", event.oldValue());
		putIfNotNull(line, "new", event.newValue());
		putIfNotNull(line, "camera", event.camera());
		putIfNotNull(line, "category", event.category());
		putIfNotNull(line, "note", event.note());
		return JSON.writeValueAsString(line);
	}

	/** Time zone of the time stamps. */
	public ZoneId zone() {
		return zone;
	}

	private static void putIfNotNull(Map<String, Object> map, String key, Object value) {
		if (value != null) {
			map.put(key, value);
		}
	}

}
