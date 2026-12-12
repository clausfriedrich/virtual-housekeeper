package de.clausfriedrich.virtualhousekeeper.webhook;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Raw log of all webhook requests: one JSON object per line, in its own file with rotation.
 * Writing happens on a background thread, so that the endpoint can answer at once.
 * <p>
 * Uses the {@link FileHandler} of the JDK, independent of the server's own logging (SLF4J to stderr).
 * With rotation the current file is {@code <name>.0.log}, older ones {@code .1.log}, {@code .2.log}, ...
 * <p>
 * Fields of a line: {@code receivedAt} (local time with offset), {@code camera}, {@code remoteAddress},
 * {@code method}, {@code path}, {@code query} (only if present), {@code headers} (list of
 * {@code [name, value]}), {@code bodyBytes}, {@code truncated}, {@code bodyIsJson}, {@code body}
 * (text, UTF-8) or {@code bodyBase64} (if the body is not valid UTF-8).
 */
public final class RawWebhookLog implements AutoCloseable {

	public static final int DEFAULT_LIMIT_BYTES = 10 * 1024 * 1024;

	public static final int DEFAULT_FILE_COUNT = 5;

	private static final int QUEUE_CAPACITY = 1000;

	private static final Logger log = LoggerFactory.getLogger(RawWebhookLog.class);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

	private final FileHandler handler;

	private final ThreadPoolExecutor writer;

	private final ZoneId zone;

	/**
	 * Opens the log, appending to existing files.
	 *
	 * @param logFile    e.g. {@code /data/logs/reolink-raw.log}; the directory is created if needed
	 * @param limitBytes size at which the next file is started
	 * @param fileCount  number of files kept
	 * @param zone       time zone of {@code receivedAt}
	 */
	public RawWebhookLog(Path logFile, int limitBytes, int fileCount, ZoneId zone) throws IOException {
		Path directory = logFile.toAbsolutePath().getParent();
		Files.createDirectories(directory);
		this.handler = new FileHandler(pattern(logFile), limitBytes, fileCount, true);
		this.handler.setEncoding(StandardCharsets.UTF_8.name());
		this.handler.setFormatter(new LineFormatter());
		this.zone = zone;
		this.writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(QUEUE_CAPACITY),
				runnable -> {
					Thread thread = new Thread(runnable, "webhook-raw-log");
					thread.setDaemon(true);
					return thread;
				});
	}

	/**
	 * FileHandler pattern for {@code name.log}: {@code name.%g.log}. A '%' in the path is escaped,
	 * '%' introduces placeholders in FileHandler patterns.
	 */
	static String pattern(Path logFile) {
		Path absolute = logFile.toAbsolutePath();
		String name = absolute.getFileName().toString();
		int dot = name.lastIndexOf('.');
		String base = dot > 0 ? name.substring(0, dot) : name;
		String extension = dot > 0 ? name.substring(dot) : "";
		String file = base.replace("%", "%%") + ".%g" + extension.replace("%", "%%");
		return absolute.getParent().toString().replace("%", "%%") + "/" + file;
	}

	/** Queues the request for writing; never blocks. If the queue is full the request is dropped with a warning. */
	public void submit(RawWebhookRequest request) {
		try {
			writer.execute(() -> write(request));
		}
		catch (RejectedExecutionException e) {
			log.warn("Raw webhook log is overloaded or closed, request from camera '{}' not logged.",
					request.camera());
		}
	}

	private void write(RawWebhookRequest request) {
		try {
			handler.publish(new LogRecord(Level.INFO, toJsonLine(request)));
			handler.flush();
		}
		catch (RuntimeException e) {
			log.warn("Could not write the raw webhook log: {}", e.getMessage());
		}
	}

	/** One request as a single line of JSON. */
	String toJsonLine(RawWebhookRequest request) {
		Map<String, Object> line = new LinkedHashMap<>();
		line.put("receivedAt", TIME.format(request.receivedAt().atZone(zone)));
		line.put("camera", request.camera());
		line.put("remoteAddress", request.remoteAddress());
		line.put("method", request.method());
		line.put("path", request.path());
		if (request.query() != null) {
			line.put("query", request.query());
		}
		line.put("headers", request.headers());
		line.put("bodyBytes", request.bodyBytes());
		line.put("truncated", request.truncated());
		String text = utf8(request.body());
		line.put("bodyIsJson", !request.truncated() && text != null && isJson(text));
		if (text != null) {
			line.put("body", text);
		}
		else {
			line.put("bodyBase64", Base64.getEncoder().encodeToString(request.body()));
		}
		try {
			return JSON.writeValueAsString(line);
		}
		catch (JacksonException e) {
			// Cannot happen with strings, numbers and lists; keep at least the facts.
			return "{\"camera\":\"" + request.camera() + "\",\"error\":\"" + e.getClass().getSimpleName() + "\"}";
		}
	}

	/** The body as text, or {@code null} if it is not valid UTF-8. */
	private static String utf8(byte[] body) {
		try {
			return StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(body))
				.toString();
		}
		catch (CharacterCodingException e) {
			return null;
		}
	}

	private static boolean isJson(String text) {
		if (text.isBlank()) {
			return false;
		}
		try {
			JSON.readTree(text);
			return true;
		}
		catch (JacksonException e) {
			return false;
		}
	}

	/** Writes the queued requests, then closes the file. */
	@Override
	public void close() {
		writer.shutdown();
		try {
			if (!writer.awaitTermination(10, TimeUnit.SECONDS)) {
				log.warn("Raw webhook log: not all queued requests were written before closing.");
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		handler.close();
	}

	/** The message alone, one per line. */
	private static final class LineFormatter extends Formatter {

		@Override
		public String format(LogRecord record) {
			return record.getMessage() + System.lineSeparator();
		}

	}

}
