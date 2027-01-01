package de.clausfriedrich.virtualhousekeeper.tools;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

/**
 * MCP tool {@code get_logs}: reads the log files in {@code DATA_DIR/logs}, so that errors can be
 * discussed with the AI. Read-only. Works only while the admin has switched on MCP access and
 * the separate switch "The AI may read the log files".
 * <ul>
 * <li>{@code operations}: operations log, a file per day {@code housekeeper-YYYY-MM-DD.log}</li>
 * <li>{@code events}: event log, a file per day {@code events-YYYY-MM-DD.jsonl}</li>
 * <li>{@code camera}: raw log of the camera webhook, {@code reolink-raw.N.log} (rotated by size,
 * 0 is the newest)</li>
 * <li>{@code pictures}: values measured in the camera pictures, a file per day
 * {@code pictures-YYYY-MM-DD.log}</li>
 * </ul>
 * The answer holds the last matching lines, at most {@value #MAX_LINES}, and the dates (or files)
 * that exist, so the AI can ask for another day.
 */
public class LogTools {

	public static final String GET_LOGS = "get_logs";

	static final String LOGS_DISABLED = "Reading the log files over MCP is switched off. The admin can switch it "
			+ "on in the admin interface under Settings ('The AI may read the log files over MCP').";

	static final int DEFAULT_LINES = 200;

	static final int MAX_LINES = 1000;

	/** Longest line passed on; longer ones are cut, e.g. raw webhook bodies. */
	static final int MAX_LINE_LENGTH = 4000;

	private static final Pattern OPERATIONS_FILE = Pattern.compile("housekeeper-(\\d{4}-\\d{2}-\\d{2})\\.log");

	private static final Pattern EVENTS_FILE = Pattern.compile("events-(\\d{4}-\\d{2}-\\d{2})\\.jsonl");

	private static final Pattern PICTURES_FILE = Pattern.compile("pictures-(\\d{4}-\\d{2}-\\d{2})\\.log");

	private static final Pattern CAMERA_FILE = Pattern.compile("reolink-raw\\.(\\d+)\\.log");

	/** Level of an operations log line, e.g. {@code 2026-12-13T08:00:00.000+01:00 [main] WARN  X - text}. */
	private static final Pattern LEVEL = Pattern.compile("^\\S+ \\[[^\\]]*\\] (TRACE|DEBUG|INFO|WARN|ERROR)\\b");

	private static final List<String> LEVELS = List.of("TRACE", "DEBUG", "INFO", "WARN", "ERROR");

	private static final String SCHEMA = """
			{
			  "type": "object",
			  "properties": {
			    "log": {
			      "type": "string",
			      "enum": ["operations", "events", "camera", "pictures"],
			      "description": "operations: operations log (errors, warnings, what the housekeeper does); events: event log (changes of variables, triggers, admin actions) as JSON lines; camera: raw log of the camera webhook requests; pictures: values measured every minute in the camera pictures (empty: percent of the picture without structure, brightness 0-255, contrast: deviation in the median field, below 4 counts as empty)"
			    },
			    "date": {
			      "type": "string",
			      "description": "Day of the file as YYYY-MM-DD for operations, events and pictures; default today in the server's time zone. Not used for camera."
			    },
			    "file": {
			      "type": "integer",
			      "minimum": 0,
			      "description": "For camera only: number of the rotated file, 0 is the newest (default)."
			    },
			    "minLevel": {
			      "type": "string",
			      "enum": ["TRACE", "DEBUG", "INFO", "WARN", "ERROR"],
			      "description": "For operations only: lowest level shown, e.g. WARN for warnings and errors. Continuation lines (stack traces) follow their line."
			    },
			    "contains": {
			      "type": "string",
			      "description": "Only lines that contain this text (case-insensitive)."
			    },
			    "maxLines": {
			      "type": "integer",
			      "minimum": 1,
			      "maximum": 1000,
			      "description": "How many of the last matching lines to return; default 200."
			    }
			  },
			  "required": ["log"],
			  "additionalProperties": false
			}
			""";

	private static final String DESCRIPTION = """
			Reads the log files of the virtual housekeeper, to find the cause of errors. Returns the last \
			matching lines of one file (newest last) and which days or files exist. log = operations (operations \
			log per day), events (event log per day, JSON lines), camera (raw camera webhook log) or pictures (values measured in the camera pictures, per day). Filter with \
			minLevel (operations only) and contains. Read-only. Works only while the admin has allowed reading the \
			log files.""";

	private final VariableRegistry registry;

	private final Path logDirectory;

	private final Clock clock;

	private final ZoneId zone;

	private final McpJsonMapper mcpJsonMapper;

	/**
	 * @param logDirectory {@code DATA_DIR/logs}, {@code null} if unknown (then the tool reports that)
	 */
	public LogTools(VariableRegistry registry, Path logDirectory, Clock clock, ZoneId zone,
			McpJsonMapper mcpJsonMapper) {
		this.registry = registry;
		this.logDirectory = logDirectory;
		this.clock = clock;
		this.zone = zone;
		this.mcpJsonMapper = mcpJsonMapper;
	}

	public List<SyncToolSpecification> specifications() {
		return List.of(SyncToolSpecification.builder()
			.tool(ToolSupport.readOnlyTool(GET_LOGS, "Get log lines", DESCRIPTION, SCHEMA, mcpJsonMapper))
			.callHandler((exchange, request) -> getLogs(ToolSupport.args(request)))
			.build());
	}

	CallToolResult getLogs(Map<String, Object> args) {
		if (!registry.global().mcpEnabled()) {
			return ToolSupport.error(VariableTools.DISABLED);
		}
		if (!registry.global().mcpMayReadLogs()) {
			return ToolSupport.error(LOGS_DISABLED);
		}
		return ToolSupport.run(GET_LOGS, () -> read(args));
	}

	private Map<String, Object> read(Map<String, Object> args) {
		if (logDirectory == null) {
			throw new ToolSupport.ToolInputException("The log directory is not known to this server.");
		}
		String log = string(args, "log");
		if (log == null) {
			throw new ToolSupport.ToolInputException("'log' is required: operations, events, camera or pictures.");
		}
		int maxLines = integer(args, "maxLines", DEFAULT_LINES);
		if (maxLines < 1 || maxLines > MAX_LINES) {
			throw new ToolSupport.ToolInputException("'maxLines' must be between 1 and " + MAX_LINES + ".");
		}
		String contains = string(args, "contains");
		String minLevel = string(args, "minLevel");
		if (minLevel != null) {
			minLevel = minLevel.toUpperCase(Locale.ROOT);
			if (!LEVELS.contains(minLevel)) {
				throw new ToolSupport.ToolInputException("'minLevel' must be one of " + LEVELS + ".");
			}
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("log", log);
		Path file;
		switch (log) {
			case "operations", "events", "pictures" -> {
				Pattern pattern = switch (log) {
					case "operations" -> OPERATIONS_FILE;
					case "events" -> EVENTS_FILE;
					default -> PICTURES_FILE;
				};
				LocalDate date = date(args);
				String name = switch (log) {
					case "operations" -> "housekeeper-" + date + ".log";
					case "events" -> "events-" + date + ".jsonl";
					default -> "pictures-" + date + ".log";
				};
				file = logDirectory.resolve(name);
				result.put("date", date.toString());
				result.put("availableDates", available(pattern));
				if (minLevel != null && !log.equals("operations")) {
					throw new ToolSupport.ToolInputException("'minLevel' works only with the operations log.");
				}
			}
			case "camera" -> {
				int number = integer(args, "file", 0);
				if (number < 0) {
					throw new ToolSupport.ToolInputException("'file' must not be negative.");
				}
				file = logDirectory.resolve("reolink-raw." + number + ".log");
				result.put("file", number);
				result.put("availableFiles", available(CAMERA_FILE));
				if (minLevel != null) {
					throw new ToolSupport.ToolInputException("'minLevel' works only with the operations log.");
				}
			}
			default -> throw new ToolSupport.ToolInputException(
					"Unknown log '" + log + "': use operations, events, camera or pictures.");
		}
		result.put("fileName", file.getFileName().toString());
		if (!Files.isRegularFile(file)) {
			result.put("exists", false);
			result.put("lines", List.of());
			return result;
		}
		Lines lines = tail(file, maxLines, contains, minLevel);
		result.put("exists", true);
		result.put("matchingLines", lines.matching());
		result.put("returnedLines", lines.lines().size());
		result.put("lines", lines.lines());
		return result;
	}

	private record Lines(List<String> lines, long matching) {
	}

	/**
	 * The last {@code maxLines} matching lines of the file. With {@code minLevel}, a line without a
	 * level of its own (a stack trace) counts with the line before it.
	 */
	private static Lines tail(Path file, int maxLines, String contains, String minLevel) {
		String needle = contains == null || contains.isEmpty() ? null : contains.toLowerCase(Locale.ROOT);
		int lowest = minLevel == null ? 0 : LEVELS.indexOf(minLevel);
		Deque<String> last = new ArrayDeque<>(maxLines);
		long matching = 0;
		boolean levelOk = true;
		var decoder = StandardCharsets.UTF_8.newDecoder()
			.onMalformedInput(CodingErrorAction.REPLACE)
			.onUnmappableCharacter(CodingErrorAction.REPLACE);
		try (BufferedReader reader = new BufferedReader(
				new java.io.InputStreamReader(Files.newInputStream(file), decoder))) {
			String line;
			while ((line = reader.readLine()) != null) {
				if (minLevel != null) {
					Matcher m = LEVEL.matcher(line);
					if (m.find()) {
						levelOk = LEVELS.indexOf(m.group(1)) >= lowest;
					}
					if (!levelOk) {
						continue;
					}
				}
				if (needle != null && !line.toLowerCase(Locale.ROOT).contains(needle)) {
					continue;
				}
				matching++;
				if (last.size() == maxLines) {
					last.removeFirst();
				}
				last.addLast(line.length() > MAX_LINE_LENGTH
						? line.substring(0, MAX_LINE_LENGTH) + " … (" + line.length() + " characters, cut)" : line);
			}
		}
		catch (IOException e) {
			throw new ToolSupport.ToolInputException("Could not read " + file.getFileName() + ": " + e.getMessage());
		}
		return new Lines(new ArrayList<>(last), matching);
	}

	/** The dates or file numbers of the existing files, newest first. */
	private List<String> available(Pattern pattern) {
		if (!Files.isDirectory(logDirectory)) {
			return List.of();
		}
		try (Stream<Path> files = Files.list(logDirectory)) {
			return files.map(p -> pattern.matcher(p.getFileName().toString()))
				.filter(Matcher::matches)
				.map(m -> m.group(1))
				.sorted(pattern == CAMERA_FILE ? Comparator.comparingInt(Integer::parseInt)
						: Comparator.<String>reverseOrder())
				.toList();
		}
		catch (IOException e) {
			return List.of();
		}
	}

	private LocalDate date(Map<String, Object> args) {
		String value = string(args, "date");
		if (value == null) {
			return LocalDate.now(clock.withZone(zone));
		}
		try {
			return LocalDate.parse(value.strip());
		}
		catch (DateTimeParseException e) {
			throw new ToolSupport.ToolInputException("'date' must be a day as YYYY-MM-DD, not '" + value + "'.");
		}
	}

	private static String string(Map<String, Object> args, String key) {
		Object value = args.get(key);
		if (value == null) {
			return null;
		}
		if (!(value instanceof String s)) {
			throw new ToolSupport.ToolInputException("'" + key + "' must be a string.");
		}
		return s.isBlank() ? null : s.strip();
	}

	private static int integer(Map<String, Object> args, String key, int defaultValue) {
		Object value = args.get(key);
		if (value == null) {
			return defaultValue;
		}
		if (value instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
			return n.intValue();
		}
		throw new ToolSupport.ToolInputException("'" + key + "' must be a whole number.");
	}

}
