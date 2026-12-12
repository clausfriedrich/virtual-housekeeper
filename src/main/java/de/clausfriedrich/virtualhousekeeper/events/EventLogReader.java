package de.clausfriedrich.virtualhousekeeper.events;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the daily files of the {@link EventLog} for the log page. Lines with an unknown format
 * version or broken JSON are skipped and counted, never fatal. Of a very large file only the end is
 * read ({@value #MAX_BYTES} bytes).
 */
public final class EventLogReader {

	public static final String FILE_PREFIX = "events-";

	public static final String FILE_SUFFIX = ".jsonl";

	/** At most this many bytes are read from the end of a file. */
	static final int MAX_BYTES = 20 * 1024 * 1024;

	private static final Pattern FILE_NAME = Pattern
		.compile(Pattern.quote(FILE_PREFIX) + "(\\d{4}-\\d{2}-\\d{2})" + Pattern.quote(FILE_SUFFIX));

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** One readable line of the event log; fields that are missing are {@code null}. */
	public record Entry(String time, String operationId, String group, String type, String by, String trigger,
			String variable, String oldValue, String newValue, String camera, String category, String note) {
	}

	/**
	 * One page of the events of a day, newest first.
	 *
	 * @param fileExists   whether there is a file for the day
	 * @param entries      the events of this page
	 * @param total        number of readable events of the day that match the filter
	 * @param page         number of this page, from 1
	 * @param pageCount    number of pages, at least 1
	 * @param skippedLines lines with an unknown format version or broken JSON
	 * @param truncated    only the end of a very large file was read
	 */
	public record Page(LocalDate day, boolean fileExists, List<Entry> entries, int total, int page, int pageCount,
			int skippedLines, boolean truncated) {
	}

	private final Path directory;

	/** @param directory the log directory, e.g. {@code /data/logs} */
	public EventLogReader(Path directory) {
		this.directory = directory;
	}

	/** The file of a day. */
	public static Path file(Path directory, LocalDate day) {
		return directory.resolve(FILE_PREFIX + day + FILE_SUFFIX);
	}

	/** Days for which a file exists, oldest first. */
	public List<LocalDate> days() {
		if (!Files.isDirectory(directory)) {
			return List.of();
		}
		List<LocalDate> days = new ArrayList<>();
		try (Stream<Path> files = Files.list(directory)) {
			files.forEach(file -> {
				Matcher m = FILE_NAME.matcher(file.getFileName().toString());
				if (m.matches()) {
					try {
						days.add(LocalDate.parse(m.group(1)));
					}
					catch (DateTimeParseException e) {
						// e.g. events-2026-13-40.jsonl: not one of ours
					}
				}
			});
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot list " + directory + ": " + e.getMessage(), e);
		}
		Collections.sort(days);
		return days;
	}

	/**
	 * Reads one page of a day.
	 *
	 * @param group    only events of this group, {@code null} for all
	 * @param page     page number from 1; values outside are moved to the nearest page
	 * @param pageSize events per page
	 */
	public Page read(LocalDate day, EventGroup group, int page, int pageSize) {
		Path file = file(directory, day);
		if (!Files.exists(file)) {
			return new Page(day, false, List.of(), 0, 1, 1, 0, false);
		}
		Content content = load(file);
		List<Entry> matching = new ArrayList<>();
		int skipped = 0;
		for (String line : content.lines()) {
			if (line.isBlank()) {
				continue;
			}
			Entry entry = parse(line);
			if (entry == null) {
				skipped++;
			}
			else if (group == null || group.id().equals(entry.group())) {
				matching.add(entry);
			}
		}
		Collections.reverse(matching);
		int pageCount = Math.max(1, (matching.size() + pageSize - 1) / pageSize);
		int current = Math.min(Math.max(1, page), pageCount);
		int from = (current - 1) * pageSize;
		int to = Math.min(matching.size(), from + pageSize);
		return new Page(day, true, List.copyOf(matching.subList(from, to)), matching.size(), current, pageCount,
				skipped, content.truncated());
	}

	private record Content(List<String> lines, boolean truncated) {
	}

	private static Content load(Path file) {
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
			long size = channel.size();
			boolean truncated = size > MAX_BYTES;
			long start = truncated ? size - MAX_BYTES : 0;
			ByteBuffer buffer = ByteBuffer.allocate((int) (size - start));
			channel.position(start);
			while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
				// read until full or end of file
			}
			buffer.flip();
			String text = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPLACE)
				.onUnmappableCharacter(CodingErrorAction.REPLACE)
				.decode(buffer)
				.toString();
			List<String> lines = new ArrayList<>(text.lines().toList());
			if (truncated && !lines.isEmpty()) {
				lines.removeFirst(); // most likely cut in the middle
			}
			return new Content(lines, truncated);
		}
		catch (IOException e) {
			throw new UncheckedIOException("Cannot read " + file + ": " + e.getMessage(), e);
		}
	}

	/** A line as entry, or {@code null} if it is broken or has an unknown format version. */
	public static Entry parse(String line) {
		Map<?, ?> m;
		try {
			Object parsed = JSON.readValue(line, Object.class);
			if (!(parsed instanceof Map<?, ?> map)) {
				return null;
			}
			m = map;
		}
		catch (JacksonException e) {
			return null;
		}
		if (!Integer.valueOf(EventLog.FORMAT_VERSION).equals(m.get("v"))) {
			return null;
		}
		String group = text(m, "group");
		String type = text(m, "type");
		if (group == null || type == null) {
			return null;
		}
		return new Entry(text(m, "time"), text(m, "op"), group, type, text(m, "by"), text(m, "trigger"),
				text(m, "variable"), text(m, "old"), text(m, "new"), text(m, "camera"), text(m, "category"),
				text(m, "note"));
	}

	private static String text(Map<?, ?> m, String key) {
		Object value = m.get(key);
		return value == null ? null : value.toString();
	}

}
