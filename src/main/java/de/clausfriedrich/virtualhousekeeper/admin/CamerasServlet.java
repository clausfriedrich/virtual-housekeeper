package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraCategory;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraEvent;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraPictures;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraPipeline;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraSettings;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatch;
import de.clausfriedrich.virtualhousekeeper.cameras.CameraWatchSettings;
import de.clausfriedrich.virtualhousekeeper.cameras.SwitchTime;
import de.clausfriedrich.virtualhousekeeper.presence.MacAddress;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /cameras}: the cameras, the table camera type → category, which variables a camera and
 * category set with which hold time, the raw log switch, and what is active right now. Every form
 * saves the whole settings; if they are invalid, nothing is saved. The sections Monitoring and Pictures
 * have settings of their own ({@link CameraWatch}, {@link CameraPictures}).
 */
class CamerasServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(CamerasServlet.class);

	static final String PATH = "/cameras";

	private static final String WEBHOOK_PATH = "/hooks/reolink/";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEE HH:mm:ss", Locale.ENGLISH);

	private final String serverName;

	private final transient Housekeeper housekeeper;

	CamerasServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		send(request, response, HttpServletResponse.SC_OK, request.getParameter("saved") != null ? "Saved."
				: request.getParameter("sent") != null ? "Picture sent to the phone." : null, null);
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		if (housekeeper.cameras() == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		String action = p(request, "action");
		if (action.equals("sendPicture")) {
			sendPicture(request, response);
			return;
		}
		try {
			checkOtherUse(action, p(request, "variable"));
			checkOtherUse(action, p(request, "counterVariable"));
			if (!applyWatch(housekeeper.cameraWatch(), action, request)
					&& !applyPictures(housekeeper.cameraPictures(), action, request)) {
				housekeeper.cameras().save(apply(housekeeper.cameras().settings(), action, request));
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage());
			return;
		}
		catch (RuntimeException e) {
			log.error("Could not save the camera settings: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
					"Could not save: " + e.getMessage());
			return;
		}
		log.info("Camera settings changed ({}) by '{}'", action, AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	/** One part may set a variable, otherwise they would overwrite each other: outage, covered lens or detections. */
	private void checkOtherUse(String action, String variable) {
		if (!action.equals("saveWatch") && !action.equals("savePictures") && !action.equals("saveAssignment")) {
			return;
		}
		if (!action.equals("saveWatch") && housekeeper.cameraWatch() != null && housekeeper.cameraWatch().uses(variable)) {
			throw new IllegalArgumentException("Variable '" + variable + "' already shows the outage of a camera.");
		}
		if (!action.equals("savePictures") && housekeeper.cameraPictures() != null
				&& housekeeper.cameraPictures().uses(variable)) {
			throw new IllegalArgumentException("Variable '" + variable + "' already shows a covered camera or its measured value.");
		}
	}

	private void sendPicture(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String camera = p(request, "camera");
		String error;
		try {
			if (housekeeper.phone() == null || housekeeper.cameraPictures() == null) {
				throw new IOException("Pushover or the pictures are not configured.");
			}
			byte[] picture = housekeeper.cameraPictures().currentPicture(camera);
			housekeeper.phone().sendNow(Instant.now(), "Aktuelles Bild der Kamera " + camera, picture);
			response.sendRedirect(PATH + "?sent", HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		catch (IllegalArgumentException | IOException e) {
			error = e.getMessage();
		}
		log.warn("Picture not sent to the phone: {}", error);
		send(request, response, HttpServletResponse.SC_BAD_GATEWAY, null, "Picture not sent: " + error);
	}

	/** Handles the forms of the section Pictures; {@code false} for all others. */
	private static boolean applyPictures(CameraPictures pictures, String action, HttpServletRequest r) {
		if (pictures == null) {
			return false;
		}
		switch (action) {
			case "savePictures" -> pictures.save(p(r, "camera"), !p(r, "access").equals("http"), limit(p(r, "dayLimit")),
					limit(p(r, "nightLimit")), p(r, "variable").isBlank() ? null : p(r, "variable"),
					p(r, "emptyVariable").isBlank() ? null : p(r, "emptyVariable"));
			case "trustCertificate" -> pictures.trustCurrentCertificate(p(r, "camera"));
			case "deletePictures" -> pictures.remove(p(r, "camera"));
			default -> {
				return false;
			}
		}
		return true;
	}

	private static Integer limit(String value) {
		try {
			return value.isBlank() ? null : Integer.valueOf(value.strip());
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("A limit must be a whole number of percent, or empty.");
		}
	}

	/** Handles the forms of the section Monitoring; {@code false} for all others. */
	private static boolean applyWatch(CameraWatch watch, String action, HttpServletRequest r) {
		if (watch == null) {
			return false;
		}
		switch (action) {
			case "saveWatch" -> {
				String mac = p(r, "mac").strip();
				String variable = p(r, "variable");
				watch.watch(new CameraWatchSettings.Watched(p(r, "camera"),
						CameraWatchSettings.Address.parse(p(r, "address")),
						mac.isEmpty() ? null : MacAddress.parse(mac)
							.orElseThrow(() -> new IllegalArgumentException("'" + mac + "' is no MAC address.")),
						variable.isBlank() ? null : variable));
			}
			case "deleteWatch" -> watch.unwatch(p(r, "camera"));
			case "watchWait" -> {
				try {
					watch.setWaitMinutes(Integer.parseInt(p(r, "waitMinutes").strip()));
				}
				catch (NumberFormatException e) {
					throw new IllegalArgumentException("The waiting time must be a whole number of minutes.");
				}
			}
			default -> {
				return false;
			}
		}
		return true;
	}

	/** The settings after one form; checks follow in the repository. */
	static CameraSettings apply(CameraSettings s, String action, HttpServletRequest r) {
		List<String> cameras = new ArrayList<>(s.cameras());
		Map<String, CameraCategory> types = new LinkedHashMap<>(s.types());
		List<CameraSettings.Assignment> assignments = new ArrayList<>(s.assignments());
		boolean rawLog = s.rawLog();
		Map<String, String> keys = new LinkedHashMap<>(s.keys());
		switch (action) {
			case "addCamera" -> {
				String name = p(r, "camera").strip();
				if (cameras.contains(name)) {
					throw new IllegalArgumentException("Camera '" + name + "' exists already.");
				}
				cameras.add(name);
			}
			case "deleteCamera" -> {
				String name = p(r, "camera");
				cameras.remove(name);
				assignments.removeIf(a -> a.camera().equals(name));
				keys.remove(name);
			}
			case "newKey" -> keys.put(knownCamera(cameras, p(r, "camera")), CameraSettings.newKey());
			case "setKey" -> keys.put(knownCamera(cameras, p(r, "camera")), p(r, "key").strip());
			case "saveType" -> {
				// An empty type is the catch-all row for every type not listed.
				types.put(CameraSettings.normalizeType(p(r, "type")), category(p(r, "category")));
			}
			case "deleteType" -> types.remove(p(r, "type"));
			case "saveAssignment" -> {
				String camera = p(r, "camera");
				CameraCategory category = category(p(r, "category"));
				int hold;
				try {
					hold = Integer.parseInt(p(r, "holdSeconds").strip());
				}
				catch (NumberFormatException e) {
					throw new IllegalArgumentException("The hold time must be a whole number of seconds.");
				}
				CameraSettings.Assignment assignment = new CameraSettings.Assignment(camera, category,
						p(r, "variable"), hold, p(r, "counterVariable"), switchTime(p(r, "switchTime")));
				int index = indexOf(assignments, camera, category, assignment.variable());
				if (index >= 0) {
					assignments.set(index, assignment);
				}
				else {
					assignments.add(assignment);
				}
			}
			case "setSwitchTime" -> {
				int index = indexOf(assignments, p(r, "camera"), category(p(r, "category")), p(r, "variable"));
				if (index < 0) {
					throw new IllegalArgumentException("This assignment no longer exists.");
				}
				assignments.set(index, assignments.get(index).withSwitchTime(switchTime(p(r, "switchTime"))));
			}
			case "deleteAssignment" -> {
				int index = indexOf(assignments, p(r, "camera"), category(p(r, "category")), p(r, "variable"));
				if (index >= 0) {
					assignments.remove(index);
				}
			}
			case "rawLog" -> rawLog = r.getParameter("rawLog") != null;
			default -> throw new IllegalArgumentException("Unknown action '" + action + "'.");
		}
		return new CameraSettings(cameras, types, assignments, rawLog, keys);
	}

	private static String knownCamera(List<String> cameras, String name) {
		if (!cameras.contains(name)) {
			throw new IllegalArgumentException("Unknown camera '" + name + "'.");
		}
		return name;
	}

	private static int indexOf(List<CameraSettings.Assignment> list, String camera, CameraCategory category,
			String variable) {
		for (int i = 0; i < list.size(); i++) {
			CameraSettings.Assignment a = list.get(i);
			if (a.camera().equals(camera) && a.category() == category && a.variable().equals(variable)) {
				return i;
			}
		}
		return -1;
	}

	private static CameraCategory category(String name) {
		try {
			return CameraCategory.valueOf(name.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Unknown category '" + name + "'.");
		}
	}

	private static SwitchTime switchTime(String name) {
		try {
			return SwitchTime.valueOf(name.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Unknown switch time '" + name + "'.");
		}
	}

	private static String p(HttpServletRequest r, String name) {
		String value = r.getParameter(name);
		return value == null ? "" : value;
	}

	// --- page ------------------------------------------------------------------------------------

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error)
			throws IOException {
		String body;
		if (housekeeper.cameras() == null) {
			body = "<h1>Cameras</h1>\n" + Html.nav(AdminFilter.loggedInUser(request))
					+ "<p class=\"muted\">Cameras are not available.</p>";
		}
		else {
			CameraSettings s = housekeeper.cameras().settings();
			body = """
					<h1>Cameras</h1>
					%s
					%s%s%s
					<h2>Now</h2>
					%s
					<h2>Last events</h2>
					%s
					<h2>Cameras</h2>
					%s
					<h2>Monitoring</h2>
					%s
					<h2>Pictures</h2>
					%s
					<h2>Assignments</h2>
					%s
					<h2>Camera types</h2>
					%s
					<h2>Raw log</h2>
					%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
					Html.message("error", error), endpointHint(), activeTable(), recentTable(), camerasSection(s),
					watchSection(s), picturesSection(s), assignmentsSection(s), typesSection(s), rawLogSection(s));
		}
		Html.send(response, status, serverName + " – Cameras", body, true);
	}

	private String endpointHint() {
		if (!housekeeper.webhookEnabled()) {
			return Html.message("warning",
					"The webhook endpoint is off: set REOLINK_WEBHOOK_PORT (Compose: 8768) to receive camera events.");
		}
		return "<p class=\"muted\">Cameras send to http://&lt;host&gt;:&lt;port&gt;/hooks/reolink/&lt;camera&gt;"
				+ "?key=&lt;key&gt; (home network only); requests without the right key are rejected. "
				+ "Only PERSON, FAHRZEUG and TIER set variables.</p>\n";
	}

	private String activeTable() {
		CameraPipeline pipeline = housekeeper.cameraPipeline();
		List<CameraPipeline.ActiveHold> active = pipeline == null ? List.of() : pipeline.active();
		if (active.isEmpty()) {
			return "<p class=\"muted\">Nothing active.</p>";
		}
		StringBuilder rows = new StringBuilder();
		Instant now = Instant.now();
		for (CameraPipeline.ActiveHold a : active) {
			long left = Math.max(0, Duration.between(now, a.until()).toSeconds());
			rows.append("<tr><td>").append(Html.escape(a.camera())).append("</td><td>").append(a.category())
				.append("</td><td>").append(Html.escape(a.variable())).append("</td><td>").append(left)
				.append(" s</td></tr>\n");
		}
		return """
				<table>
				<tr><th>Camera</th><th>Category</th><th>Variable</th><th>Falls back in</th></tr>
				%s</table>""".formatted(rows);
	}

	private String recentTable() {
		CameraPipeline pipeline = housekeeper.cameraPipeline();
		List<CameraEvent> events = pipeline == null ? List.of() : pipeline.recentEvents();
		if (events.isEmpty()) {
			return "<p class=\"muted\">None since the start.</p>";
		}
		ZoneId zone = housekeeper.zone();
		StringBuilder rows = new StringBuilder();
		for (CameraEvent e : events) {
			rows.append("<tr><td>").append(TIME.format(e.receivedAt().atZone(zone))).append("</td><td>")
				.append(Html.escape(e.camera())).append("</td><td>").append(Html.escape(e.type())).append("</td><td>")
				.append(e.category()).append("</td><td class=\"muted\">").append(Html.escape(e.cameraTime()))
				.append("</td></tr>\n");
		}
		return """
				<table>
				<tr><th>Received</th><th>Camera</th><th>Type</th><th>Category</th><th>Camera time</th></tr>
				%s</table>
				<p class="muted">Kept in memory only, not stored.</p>""".formatted(rows);
	}

	private String camerasSection(CameraSettings s) {
		StringBuilder rows = new StringBuilder();
		for (String camera : s.cameras()) {
			String name = Html.escape(camera);
			String cameraField = "<input type=\"hidden\" name=\"camera\" value=\"" + name + "\">";
			String key = s.key(camera) == null ? "" : s.key(camera);
			rows.append("<tr><td>").append(name).append("</td><td><details><summary>Show</summary>")
				.append("<label>Webhook path<input readonly value=\"").append(WEBHOOK_PATH).append(name)
				.append("?key=").append(Html.escape(key)).append("\"></label>")
				.append("<form method=\"post\" action=\"").append(PATH)
				.append("\"><input type=\"hidden\" name=\"action\" value=\"setKey\">").append(cameraField)
				.append("<div class=\"row\"><label>Key<input name=\"key\" value=\"").append(Html.escape(key))
				.append("\" required pattern=\"[A-Za-z0-9]{").append(CameraSettings.MIN_KEY_LENGTH).append(',')
				.append(CameraSettings.MAX_KEY_LENGTH).append("}\"></label></div>")
				.append("<button type=\"submit\">Save key</button></form>")
				.append(hidden("newKey", cameraField, "New key"))
				.append("</details></td><td>")
				.append(hidden("deleteCamera", cameraField, "Delete (and its assignments)")).append("</td></tr>\n");
		}
		String table = rows.isEmpty() ? "<p class=\"muted\">No cameras yet.</p>" : """
				<table>
				<tr><th>Name (last part of the webhook path)</th><th>Key</th><th></th></tr>
				%s</table>
				<p class="muted">Enter http://&lt;host&gt;:&lt;port&gt; followed by the webhook path as the camera's \
				webhook URL. A new camera gets a random key of %d characters. "New key" and "Save key" take effect at \
				once: the old key is rejected from then on, so enter the new one in the camera. Own keys: %d to %d \
				characters from A-Z, a-z and 0-9.</p>""".formatted(rows, CameraSettings.KEY_LENGTH,
				CameraSettings.MIN_KEY_LENGTH, CameraSettings.MAX_KEY_LENGTH);
		return table + """
				<form method="post" action="%s"><input type="hidden" name="action" value="addCamera">
				<div class="row"><label>New camera<input name="camera" placeholder="keller" required \
				pattern="[a-z0-9\\-]{1,64}"></label></div>
				<button type="submit">Add camera</button></form>""".formatted(PATH);
	}

	private String watchSection(CameraSettings s) {
		CameraWatch watch = housekeeper.cameraWatch();
		if (watch == null) {
			return "<p class=\"muted\">The monitoring is not available; the operations log names the reason.</p>";
		}
		CameraWatch.Status status = watch.status();
		StringBuilder sb = new StringBuilder("""
				<p class="muted">Every minute the housekeeper asks each watched camera directly. If one does not answer \
				for the waiting time, you get a message to the phone, and another one when it is back. A camera that is \
				covered still answers; for that see Pictures below.</p>
				""");
		if (!status.phoneConfigured()) {
			sb.append(Html.message("warning", "Pushover is not configured: outages are only shown here and in the logs."));
		}
		if (status.omadaError() != null) {
			sb.append(Html.message("warning", "Omada controller not readable: " + status.omadaError()));
		}
		StringBuilder rows = new StringBuilder();
		for (CameraWatch.CameraStatus c : status.cameras()) {
			CameraWatchSettings.Watched w = c.watched();
			rows.append("<tr><td>").append(Html.escape(w.camera())).append("</td><td>").append(watchState(c))
				.append("</td><td>").append(switch (c.omada()) {
					case CONNECTED -> "connected";
					case DISCONNECTED -> "disconnected";
					case NOT_READABLE -> "not readable";
					case UNUSED -> "<span class=\"muted\">–</span>";
				}).append("</td><td>").append(Html.escape(w.address().toString())).append("</td><td>")
				.append(w.mac() == null ? "<span class=\"muted\">none</span>" : Html.escape(w.mac())).append("</td><td>")
				.append(w.variable() == null ? "<span class=\"muted\">none</span>" : Html.escape(w.variable()))
				.append("</td><td>")
				.append(hidden("deleteWatch",
						"<input type=\"hidden\" name=\"camera\" value=\"" + Html.escape(w.camera()) + "\">", "Delete"))
				.append("</td></tr>\n");
		}
		sb.append(rows.isEmpty() ? "<p class=\"muted\">No camera is watched yet.</p>" : """
				<table>
				<tr><th>Camera</th><th>State</th><th>Omada</th><th>Address</th><th>MAC address</th><th>Variable</th><th></th></tr>
				%s</table>""".formatted(rows));
		if (s.cameras().isEmpty()) {
			return sb.append("<p class=\"muted\">Add a camera first.</p>").toString();
		}
		StringBuilder cameras = new StringBuilder();
		s.cameras().forEach(camera -> cameras.append(option(camera, camera)));
		return sb.append("""
				<form method="post" action="%s"><input type="hidden" name="action" value="saveWatch">
				<div class="row">
				<label>Camera<select name="camera">%s</select></label>
				<label>IP address<input name="address" placeholder="192.168.0.50" required></label>
				<label>MAC address (optional)<input name="mac" placeholder="AA-BB-CC-DD-EE-FF"></label>
				<label>Variable (boolean, optional)<select name="variable">%s</select></label>
				</div>
				<p class="muted">Give the camera a fixed IP address. Port %d is used; for another one write \
				192.168.0.50:443. With the MAC address the message names what Omada says. The variable is true during an outage. Saving a camera again replaces its row.</p>
				<button type="submit">Watch camera</button></form>
				<form method="post" action="%s"><input type="hidden" name="action" value="watchWait">
				<div class="row"><label>Waiting time (minutes)<input name="waitMinutes" value="%d" inputmode="numeric" \
				required></label></div>
				<p class="muted">Longer than a restart of a camera takes, otherwise every restart is reported.</p>
				<button type="submit">Save waiting time</button></form>""".formatted(PATH, cameras, stateVariables(s),
				CameraWatchSettings.Address.DEFAULT_PORT, PATH, watch.settings().waitMinutes())).toString();
	}

	private String picturesSection(CameraSettings s) {
		CameraPictures pictures = housekeeper.cameraPictures();
		if (pictures == null) {
			return "<p class=\"muted\">The pictures are not available; the operations log names the reason.</p>";
		}
		StringBuilder sb = new StringBuilder("""
				<p class="muted">Every minute the housekeeper fetches a still picture of each camera listed here and \
				measures how much of it is empty, that is without any structure. A covered or sprayed lens leaves almost \
				everything empty. The pictures are not stored, only the values (log "pictures"). Of cameras with two lenses \
				only the first is checked.</p>
				""");
		if (!pictures.configured()) {
			return sb.append(Html.message("warning", "Set REOLINK_USER and REOLINK_PASSWORD and restart, see the help."))
				.toString();
		}
		if (housekeeper.phone() == null) {
			sb.append(Html.message("warning",
					"Pushover is not configured: covered cameras are only shown here and in the logs."));
		}
		StringBuilder rows = new StringBuilder();
		for (CameraPictures.CameraStatus c : pictures.status()) {
			String camera = "<input type=\"hidden\" name=\"camera\" value=\"" + Html.escape(c.camera()) + "\">";
			CameraPictures.Checked checked = c.checked();
			rows.append("<tr><td>").append(Html.escape(c.camera())).append("</td><td>").append(pictureState(c))
				.append("</td><td>")
				.append(c.empty() == null ? "<span class=\"muted\">–</span>"
						: c.empty() + " % <span class=\"muted\">(" + (c.dark() ? "night" : "day") + ", brightness "
								+ c.brightness() + ")</span>")
				.append("</td><td>").append(limitText(checked.dayLimit())).append("</td><td>")
				.append(limitText(checked.nightLimit())).append("</td><td>")
				.append(pictureVariables(checked))
				.append("</td><td>");
			if (checked.https()) {
				rows.append("<details><summary>HTTPS</summary><p class=\"muted\">Accepted certificate (SHA-256): ")
					.append(Html.escape(checked.fingerprint().replace(":", " "))).append("</p>")
					.append(hidden("trustCertificate", camera, "Accept the current certificate"))
					.append("</details>");
			}
			else {
				rows.append("HTTP");
			}
			rows.append("</td><td>");
			if (housekeeper.phone() != null) {
				rows.append(hidden("sendPicture", camera, "Send picture to the phone")).append(' ');
			}
			rows.append(hidden("deletePictures", camera, "Delete")).append("</td></tr>\n");
		}
		sb.append(rows.isEmpty() ? "<p class=\"muted\">No camera is checked yet.</p>" : """
				<table>
				<tr><th>Camera</th><th>State</th><th>Empty</th><th>Limit day</th><th>Limit night</th><th>Variables</th><th>Access</th><th></th></tr>
				%s</table>""".formatted(rows));
		CameraWatch watch = housekeeper.cameraWatch();
		StringBuilder cameras = new StringBuilder();
		s.cameras().stream()
			.filter(camera -> watch != null && watch.settings().camera(camera).isPresent())
			.forEach(camera -> cameras.append(option(camera, camera)));
		if (cameras.isEmpty()) {
			return sb.append("<p class=\"muted\">Enter the IP address of a camera under Monitoring first.</p>").toString();
		}
		return sb.append("""
				<form method="post" action="%s"><input type="hidden" name="action" value="savePictures">
				<div class="row">
				<label>Camera<select name="camera">%s</select></label>
				<label>Access<select name="access"><option value="https">HTTPS</option><option value="http">HTTP \
				(password readable in the home network)</option></select></label>
				<label>Limit day (%% empty, optional)<input name="dayLimit" inputmode="numeric"></label>
				<label>Limit night (%% empty, optional)<input name="nightLimit" inputmode="numeric"></label>
				<label>Variable covered (boolean, optional)<select name="variable">%s</select></label>
				<label>Variable empty %% (number, optional)<select name="emptyVariable">%s</select></label>
				</div>
				<p class="muted">Without a limit the pictures are only measured, no message is sent and "Variable covered" stays as it is. \
				"Variable empty %%" gets the measured value every minute, also without a limit, e.g. for a curve in the CCU-Historian. Collect values for some \
				days first, and cover each camera once by day and by night. At or above the limit for 3 minutes the camera \
				counts as covered and "Variable covered" is true until the view is clear again. Saving a camera again replaces its whole \
				row, so enter limits and variables together.</p>
				<button type="submit">Check pictures</button></form>""".formatted(PATH, cameras, stateVariables(s), valueVariables(s))).toString();
	}

	/** Options for a variable that takes a measured value: all numbers that count no detections. */
	private String valueVariables(CameraSettings s) {
		return variables(VariableType.NUMBER, key -> s.assignments().stream().noneMatch(a -> key.equals(a.counterVariable())));
	}

	/** Options for a variable that shows the state of a camera: all that no detection sets. */
	private String stateVariables(CameraSettings s) {
		return variables(VariableType.BOOLEAN, key -> s.assignments().stream().noneMatch(a -> a.variable().equals(key)));
	}

	private String variables(VariableType type, Predicate<String> free) {
		StringBuilder variables = new StringBuilder(option("", "none"));
		for (Variable v : housekeeper.registry().list()) {
			String key = v.definition().key();
			if (v.definition().writable() && v.definition().type() == type && free.test(key)) {
				variables.append(option(key, key + (v.settings().sendToCcu() ? "" : " (not sent to the CCU)")));
			}
		}
		return variables.toString();
	}

	private static String pictureVariables(CameraPictures.Checked c) {
		List<String> lines = new ArrayList<>();
		if (c.variable() != null) {
			lines.add("<span class=\"muted\">covered:</span> " + Html.escape(c.variable()));
		}
		if (c.emptyVariable() != null) {
			lines.add("<span class=\"muted\">empty %:</span> " + Html.escape(c.emptyVariable()));
		}
		return lines.isEmpty() ? "<span class=\"muted\">none</span>" : String.join("<br>", lines);
	}

	private static String limitText(Integer limit) {
		return limit == null ? "<span class=\"muted\">only measured</span>" : limit + " %";
	}

	private String pictureState(CameraPictures.CameraStatus c) {
		String covered = c.coveredSince() == null ? "" : "<span class=\"error\">probably covered since "
				+ TIME.format(c.coveredSince().atZone(housekeeper.zone())) + "</span>";
		if (c.error() != null) {
			return covered + (covered.isEmpty() ? "" : "<br>") + "<span class=\"error\">no picture: "
					+ Html.escape(c.error()) + "</span>";
		}
		if (!covered.isEmpty()) {
			return covered;
		}
		return c.lastPicture() == null ? "<span class=\"muted\">not checked yet</span>" : "picture received";
	}

	private String watchState(CameraWatch.CameraStatus c) {
		if (c.missingSince() != null) {
			String since = " since " + TIME.format(c.missingSince().atZone(housekeeper.zone()));
			if (!c.everSeen()) {
				return "<span class=\"error\">never reached, check the address</span>";
			}
			return c.offline() ? "<span class=\"error\">not reachable" + since + "</span>" : "no answer" + since;
		}
		return c.lastSeen() == null ? "<span class=\"muted\">not checked yet</span>" : "reachable";
	}

	private String assignmentsSection(CameraSettings s) {
		StringBuilder rows = new StringBuilder();
		boolean shortHold = false;
		boolean needsSun = false;
		for (CameraSettings.Assignment a : s.assignments()) {
			Variable v = housekeeper.registry().get(a.variable()).orElse(null);
			String note = v == null ? " <span class=\"error\">(unknown variable)</span>"
					: v.settings().sendToCcu() ? "" : " <span class=\"muted\">(not sent to the CCU)</span>";
			shortHold |= a.holdSeconds() < CameraSettings.DEFAULT_HOLD_SECONDS;
			needsSun |= a.switchTime() != SwitchTime.ALWAYS;
			String assignment = "<input type=\"hidden\" name=\"camera\" value=\"" + Html.escape(a.camera())
					+ "\"><input type=\"hidden\" name=\"category\" value=\"" + a.category()
					+ "\"><input type=\"hidden\" name=\"variable\" value=\"" + Html.escape(a.variable()) + "\">";
			rows.append("<tr><td>").append(Html.escape(a.camera())).append("</td><td>").append(a.category())
				.append("</td><td>").append(Html.escape(a.variable())).append(note).append("</td><td>")
				.append(a.holdSeconds()).append(" s</td><td>")
				.append(a.counterVariable() == null ? "<span class=\"muted\">none</span>"
						: Html.escape(a.counterVariable()))
				.append("</td><td>")
				.append(hidden("setSwitchTime", assignment + "<select name=\"switchTime\" aria-label=\"Switches\">"
						+ switchTimeOptions(a.switchTime()) + "</select>", "Save"))
				.append("</td><td>")
				.append(hidden("deleteAssignment", assignment, "Delete"))
				.append("</td></tr>\n");
		}
		StringBuilder sb = new StringBuilder();
		sb.append(rows.isEmpty() ? "<p class=\"muted\">No assignments yet.</p>" : """
				<table>
				<tr><th>Camera</th><th>Category</th><th>Variable</th><th>Hold time</th><th>Counter</th><th>Switches</th>\
				<th></th></tr>
				%s</table>""".formatted(rows));
		if (shortHold) {
			sb.append(Html.message("warning", "A hold time below " + CameraSettings.DEFAULT_HOLD_SECONDS
					+ " s may be shorter than the CCU-Historian's cycle for system variables "
					+ "(sysVarDataCycle, default 30 s): short pulses can then be missing in the history."));
		}
		if (needsSun && housekeeper.location() == null) {
			sb.append(Html.message("warning", "Sunrise and sunset are unknown because no location is configured: "
					+ "\"Only in the dark\" and \"Only in daylight\" switch at any time."));
		}
		if (s.cameras().isEmpty()) {
			sb.append("<p class=\"muted\">Add a camera first.</p>");
			return sb.toString();
		}
		StringBuilder cameras = new StringBuilder();
		for (String camera : s.cameras()) {
			cameras.append(option(camera, camera));
		}
		StringBuilder categories = new StringBuilder();
		for (CameraCategory c : CameraCategory.values()) {
			if (c.triggers()) {
				categories.append(option(c.name(), c.name()));
			}
		}
		StringBuilder variables = new StringBuilder();
		for (Variable v : housekeeper.registry().list()) {
			if (v.definition().writable() && v.definition().type() == VariableType.BOOLEAN) {
				String key = v.definition().key();
				variables.append(option(key, key + (v.settings().sendToCcu() ? "" : " (not sent to the CCU)")));
			}
		}
		if (variables.isEmpty()) {
			sb.append("<p class=\"muted\">No writable boolean variable yet: create one on the Variables page.</p>");
			return sb.toString();
		}
		StringBuilder counters = new StringBuilder(option("", "none"));
		for (Variable v : housekeeper.registry().list()) {
			if (v.definition().writable() && v.definition().type() == VariableType.NUMBER) {
				String key = v.definition().key();
				counters.append(option(key, key + (v.settings().sendToCcu() ? "" : " (not sent to the CCU)")));
			}
		}
		sb.append("""
				<form method="post" action="%s"><input type="hidden" name="action" value="saveAssignment">
				<div class="row">
				<label>Camera<select name="camera">%s</select></label>
				<label>Category<select name="category">%s</select></label>
				<label>Variable (boolean)<select name="variable">%s</select></label>
				<label>Hold time (s)<input name="holdSeconds" value="%d" inputmode="numeric"></label>
				<label>Counter (number, optional)<select name="counterVariable">%s</select></label>
				<label>Switches<select name="switchTime">%s</select></label>
				</div>
				<p class="muted">The variable is set to true on a detection and falls back to false after the hold \
				time without a further detection of the same camera and category. The counter goes up by one every time \
				the variable turns true (per visit, not per message) and is never reset. "Only in the dark" is from sunset to \
				sunrise; outside the chosen time a detection neither switches nor counts. A camera and category \
				can have several assignments, one per variable, each with its own hold time and switch time. Saving the \
				same camera, category and variable again replaces that assignment; to use another variable instead, \
				delete the old assignment.</p>
				<button type="submit">Save assignment</button></form>""".formatted(PATH, cameras, categories,
				variables, CameraSettings.DEFAULT_HOLD_SECONDS, counters, switchTimeOptions(SwitchTime.ALWAYS)));
		return sb.toString();
	}

	private String typesSection(CameraSettings s) {
		StringBuilder rows = new StringBuilder();
		s.types().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> rows.append("<tr><td>")
			.append(e.getKey().equals(CameraSettings.ANY_OTHER_TYPE) ? "<em>any other type</em>"
					: Html.escape(e.getKey()))
			.append("</td><td>").append(e.getValue()).append("</td><td>")
			.append(hidden("deleteType",
					"<input type=\"hidden\" name=\"type\" value=\"" + Html.escape(e.getKey()) + "\">", "Delete"))
			.append("</td></tr>\n"));
		StringBuilder categories = new StringBuilder();
		for (CameraCategory c : CameraCategory.values()) {
			categories.append(option(c.name(), c.name()));
		}
		return """
				<table>
				<tr><th>Camera type (alarm.type)</th><th>Category</th><th></th></tr>
				%s</table>
				<p class="muted">Types not listed count as SONSTIGES and are only logged; the last events above \
				show the type a camera sent. A row with an empty type catches every type not listed (MD and TEST \
				are listed as SONSTIGES, so motion and test messages stay off unless you delete their rows).</p>
				<form method="post" action="%s"><input type="hidden" name="action" value="saveType">
				<div class="row">
				<label>Type (empty: any other type)<input name="type" placeholder="DOG_CAT"></label>
				<label>Category<select name="category">%s</select></label>
				</div>
				<button type="submit">Save type</button></form>""".formatted(rows, PATH, categories);
	}

	private String rawLogSection(CameraSettings s) {
		return """
				<form method="post" action="%s"><input type="hidden" name="action" value="rawLog">
				<label class="check"><input type="checkbox" name="rawLog"%s> Write every webhook request unchanged \
				to logs/reolink-raw.*.log</label>
				<button type="submit">Save</button></form>""".formatted(PATH, Html.checked(s.rawLog()));
	}

	private static String hidden(String action, String fields, String label) {
		return "<form class=\"inline\" method=\"post\" action=\"" + PATH + "\"><input type=\"hidden\" name=\"action\" "
				+ "value=\"" + action + "\">" + fields + "<button type=\"submit\">" + Html.escape(label)
				+ "</button></form>";
	}

	private static String switchTimeOptions(SwitchTime selected) {
		StringBuilder sb = new StringBuilder();
		for (SwitchTime t : SwitchTime.values()) {
			sb.append("<option value=\"").append(t.name()).append(t == selected ? "\" selected>" : "\">")
				.append(Html.escape(t.label())).append("</option>");
		}
		return sb.toString();
	}

	private static String option(String value, String label) {
		return "<option value=\"" + Html.escape(value) + "\">" + Html.escape(label) + "</option>";
	}

}
