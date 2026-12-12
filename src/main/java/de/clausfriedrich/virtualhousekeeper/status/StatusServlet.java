package de.clausfriedrich.virtualhousekeeper.status;

import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /status}: the {@link SystemStatus} as JSON for monitoring tools such as Uptime Kuma.
 * Answers 200 unless the overall state is {@code down}, then 503, so that a plain HTTP monitor also
 * notices an outage. Readable without login, like the overview; only for the home network, never
 * through the tunnel.
 */
public class StatusServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	public static final String PATH = "/status";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

	private final transient SystemStatus status;

	private final ZoneId zone;

	public StatusServlet(SystemStatus status, ZoneId zone) {
		this.status = status;
		this.zone = zone;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		SystemStatus.Report report = status.report();
		response.setStatus(report.level() == SystemStatus.Level.DOWN ? HttpServletResponse.SC_SERVICE_UNAVAILABLE
				: HttpServletResponse.SC_OK);
		response.setContentType("application/json");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write(JSON.writeValueAsString(toJson(report)));
	}

	Map<String, Object> toJson(SystemStatus.Report report) {
		Map<String, Object> json = new LinkedHashMap<>();
		json.put("status", report.level().id());
		json.put("version", report.version());
		json.put("startedAt", time(report.startedAt()));
		json.put("time", time(report.time()));
		Map<String, Object> checks = new LinkedHashMap<>();
		for (SystemStatus.Check check : report.checks()) {
			Map<String, Object> c = new LinkedHashMap<>();
			c.put("status", check.level().id());
			c.put("message", check.message());
			check.details().forEach((key, value) -> c.put(key, value instanceof Instant i ? time(i) : value));
			checks.put(check.name(), c);
		}
		json.put("checks", checks);
		return json;
	}

	private String time(Instant instant) {
		return instant == null ? null : TIME.format(instant.truncatedTo(ChronoUnit.SECONDS).atZone(zone));
	}

}
