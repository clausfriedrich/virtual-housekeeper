package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.ccu.CcuStatus;
import de.clausfriedrich.virtualhousekeeper.variables.Variable;
import de.clausfriedrich.virtualhousekeeper.variables.VariableDefinition;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import de.clausfriedrich.virtualhousekeeper.variables.VariableSettings;
import de.clausfriedrich.virtualhousekeeper.variables.VariableType;
import de.clausfriedrich.virtualhousekeeper.variables.Visibility;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /variables}: table of all variables with what the admin decides per variable
 * ("AI may set", "Send to CCU", CCU name, fallback time and value, expiry time). Saved as one
 * normal form; if one row is invalid, nothing is saved and the form is shown again as entered.
 * Below the table, the admin creates own variables (e.g. the targets of triggers) and deletes them.
 */
class VariablesServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(VariablesServlet.class);

	static final String PATH = "/variables";

	/** Prefixes of the form fields; the variable key follows the prefix. */
	static final String AI = "ai:", CCU = "ccu:", CCU_NAME = "ccuName:", FALLBACK_MINUTES = "fallbackMinutes:",
			FALLBACK_VALUE = "fallbackValue:", EXPIRY = "expiry:";

	/** One row of the form as text, either from the stored settings or as entered. */
	private record Row(boolean aiMaySet, boolean sendToCcu, String ccuName, String fallbackMinutes,
			String fallbackValue, String expiry) {

		static Row of(VariableSettings s) {
			return new Row(s.aiMaySet(), s.sendToCcu(), nullToEmpty(s.ccuName()), text(s.fallbackMinutes()),
					nullToEmpty(s.fallbackValue()), text(s.pendingExpiryMinutes()));
		}

		static Row of(HttpServletRequest request, String key) {
			return new Row(request.getParameter(AI + key) != null, request.getParameter(CCU + key) != null,
					nullToEmpty(request.getParameter(CCU_NAME + key)),
					nullToEmpty(request.getParameter(FALLBACK_MINUTES + key)),
					nullToEmpty(request.getParameter(FALLBACK_VALUE + key)),
					nullToEmpty(request.getParameter(EXPIRY + key)));
		}

		VariableSettings toSettings(String key) {
			return new VariableSettings(aiMaySet, sendToCcu, ccuName, minutes(key, "fallback time", fallbackMinutes),
					fallbackValue, minutes(key, "expiry time", expiry));
		}

		private static Integer minutes(String key, String what, String text) {
			if (text.isBlank()) {
				return null;
			}
			try {
				return Integer.valueOf(text.strip());
			}
			catch (NumberFormatException e) {
				throw new IllegalArgumentException(key + ": the " + what + " must be a whole number of minutes.");
			}
		}

		private static String text(Integer value) {
			return value == null ? "" : value.toString();
		}

		private static String nullToEmpty(String value) {
			return value == null ? "" : value;
		}

	}

	private final String serverName;

	private final transient VariableRegistry registry;

	private final transient CcuStatus ccu;

	VariablesServlet(String serverName, VariableRegistry registry, CcuStatus ccu) {
		this.ccu = ccu;
		this.serverName = serverName;
		this.registry = registry;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		send(request, response, HttpServletResponse.SC_OK, request.getParameter("saved") != null ? "Saved." : null,
				null, v -> Row.of(v.settings()));
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String action = request.getParameter("action");
		if ("create".equals(action) || "delete".equals(action)) {
			try {
				if ("create".equals(action)) {
					registry.addCustom(VariableDefinition.custom(request.getParameter("key"),
							request.getParameter("group"), enumValue(VariableType.class, request.getParameter("type")),
							enumValue(Visibility.class, request.getParameter("visibility")),
							request.getParameter("description")));
				}
				else {
					registry.removeCustom(request.getParameter("key"));
				}
			}
			catch (IllegalArgumentException e) {
				send(request, response, HttpServletResponse.SC_BAD_REQUEST, null,
						("create".equals(action) ? "Not created: " : "Not deleted: ") + e.getMessage(),
						v -> Row.of(v.settings()));
				return;
			}
			catch (RuntimeException e) {
				log.error("Could not change the custom variables: {}", e.getMessage());
				send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
						"Could not save: " + e.getMessage(), v -> Row.of(v.settings()));
				return;
			}
			log.info("Custom variable '{}' {} by '{}'", request.getParameter("key"),
					"create".equals(action) ? "created" : "deleted", AdminFilter.loggedInUser(request));
			response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
			return;
		}
		Map<String, VariableSettings> changes = new LinkedHashMap<>();
		try {
			for (Variable v : registry.list()) {
				String key = v.definition().key();
				changes.put(key, Row.of(request, key).toSettings(key));
			}
			registry.updateSettings(changes);
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not saved: " + e.getMessage(),
					v -> Row.of(request, v.definition().key()));
			return;
		}
		catch (RuntimeException e) {
			log.error("Could not save the variable settings: {}", e.getMessage());
			send(request, response, HttpServletResponse.SC_INTERNAL_SERVER_ERROR, null,
					"Could not save: " + e.getMessage(), v -> Row.of(request, v.definition().key()));
			return;
		}
		log.info("Variable settings changed by '{}'", AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?saved", HttpServletResponse.SC_SEE_OTHER);
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			Function<Variable, Row> rows) throws IOException {
		List<Variable> variables = registry.list();
		String content;
		if (variables.isEmpty()) {
			content = "<p class=\"muted\">No variables are defined yet.</p>";
		}
		else {
			StringBuilder table = new StringBuilder();
			for (Variable v : variables) {
				table.append(row(v, rows.apply(v)));
			}
			content = """
					<form method="post" action="%s">
					<table>
					<tr><th>Variable</th><th>Type</th><th>Value</th><th>CCU</th><th>AI may set</th><th>Send to CCU</th>\
					<th>CCU name</th><th>Fallback (min)</th><th>Fallback value</th><th>Expiry (min)</th></tr>
					%s</table>
					<p class="muted">With "Send to CCU" the value is written to the CCU system variable (logic or number) \
					and taken over from the CCU when it changes there; this needs CCU_URL. \
					Fallback time and value are not used yet. \
					An empty CCU name means the variable key, an empty expiry time the global default.</p>
					<button type="submit">Save</button>
					</form>""".formatted(PATH, table);
		}
		Html.send(response, status, serverName + " – Variables", """
				<h1>Variables</h1>
				%s
				%s%s%s
				%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), content, customSection(request, variables)), true);
	}

	/** List of the own variables with a delete button each, and the form for a new one. */
	private String customSection(HttpServletRequest request, List<Variable> variables) {
		StringBuilder list = new StringBuilder();
		for (Variable v : variables) {
			String key = v.definition().key();
			if (registry.isCustom(key)) {
				list.append("""
						<li><form method="post" action="%s" class="inline"><input type="hidden" name="action" \
						value="delete"><input type="hidden" name="key" value="%s"><strong>%s</strong> \
						<button type="submit" aria-label="Delete %s">Delete</button></form></li>
						""".formatted(PATH, Html.escape(key), Html.escape(key), Html.escape(key)));
			}
		}
		boolean failedCreate = "create".equals(request.getParameter("action"));
		return """
				<h2>Own variables</h2>
				%s
				<form method="post" action="%s">
				<input type="hidden" name="action" value="create">
				<div class="row">
				<label>Key<input name="key" value="%s" placeholder="light.living_room" required></label>
				<label>Group<input name="group" value="%s" placeholder="Custom"></label>
				<label>Type<select name="type">%s</select></label>
				<label>Visibility<select name="visibility">%s</select></label>
				</div>
				<label>Description<input name="description" value="%s"></label>
				<p class="muted">Key: lower case letters, digits and _, parts separated by a dot. The CCU can be \
				written only with the types boolean and number. Deleting keeps the last value in values.json; \
				triggers that use a deleted variable report an error.</p>
				<button type="submit">Create variable</button>
				</form>""".formatted(list.isEmpty() ? "<p class=\"muted\">None yet.</p>" : "<ul>" + list + "</ul>", PATH,
				failedCreate ? Html.escape(request.getParameter("key")) : "",
				failedCreate ? Html.escape(request.getParameter("group")) : "",
				options(VariableType.values(), failedCreate ? request.getParameter("type") : "boolean"),
				options(Visibility.values(), failedCreate ? request.getParameter("visibility") : "public"),
				failedCreate ? Html.escape(request.getParameter("description")) : "");
	}

	private static String options(Enum<?>[] values, String selected) {
		StringBuilder sb = new StringBuilder();
		for (Enum<?> value : values) {
			String name = value.name().toLowerCase(Locale.ROOT);
			sb.append("<option value=\"").append(name).append('"')
				.append(name.equals(selected) ? " selected" : "").append('>').append(name).append("</option>");
		}
		return sb.toString();
	}

	private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
		if (value == null || value.isBlank()) {
			return null;
		}
		try {
			return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
		}
		catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Unknown " + type.getSimpleName().toLowerCase(Locale.ROOT) + " '"
					+ value + "'.");
		}
	}

	/** State towards the CCU: empty if not sent, otherwise state and message. */
	private String ccuState(Variable v) {
		if (!v.settings().sendToCcu()) {
			return "";
		}
		if (!ccu.enabled()) {
			return "off (CCU_URL not set)";
		}
		return ccu.status(v.definition().key())
			.map(s -> switch (s.state()) {
				case SYNCHRONIZED -> "synchronized";
				case NOT_SYNCHRONIZED -> "not synchronized" + (s.message() == null ? "" : ": " + s.message());
				case ERROR -> "error: " + s.message();
			})
			.orElse("not checked yet");
	}

	/** Coloured dot for the CCU state; empty if the variable is not sent to the CCU. */
	private String ccuDot(Variable v) {
		if (!v.settings().sendToCcu()) {
			return "";
		}
		if (!ccu.enabled()) {
			return Html.dot("off");
		}
		return Html.dot(ccu.status(v.definition().key()).map(s -> switch (s.state()) {
			case SYNCHRONIZED -> "ok";
			case NOT_SYNCHRONIZED -> "warn";
			case ERROR -> "down";
		}).orElse("off"));
	}

	private String row(Variable v, Row row) {
		VariableDefinition d = v.definition();
		String key = Html.escape(d.key());
		String type = d.type().name().toLowerCase() + (d.unit().isEmpty() ? "" : " (" + d.unit() + ")")
				+ (d.writable() ? "" : ", read-only") + ", " + d.visibility().name().toLowerCase();
		return """
				<tr><td><strong>%s</strong><br><span class="muted">%s · %s</span></td><td>%s</td><td>%s</td><td>%s</td>\
				<td><input type="checkbox" name="%s%s" aria-label="AI may set %s"%s%s></td>\
				<td><input type="checkbox" name="%s%s" aria-label="Send %s to CCU"%s%s></td>\
				<td><input name="%s%s" value="%s" placeholder="%s" aria-label="CCU name of %s"></td>\
				<td><input name="%s%s" value="%s" inputmode="numeric" aria-label="Fallback minutes of %s"></td>\
				<td><input name="%s%s" value="%s" aria-label="Fallback value of %s"></td>\
				<td><input name="%s%s" value="%s" inputmode="numeric" aria-label="Expiry minutes of %s"></td></tr>
				""".formatted(key, Html.escape(d.group()), Html.escape(d.description()), Html.escape(type),
				Html.escape(v.displayValue()), ccuDot(v) + Html.escape(ccuState(v)),
				AI, key, key, Html.checked(row.aiMaySet()), d.aiMaySetAllowed() ? "" : " disabled",
				CCU, key, key, Html.checked(row.sendToCcu()), d.writable() ? "" : " disabled",
				CCU_NAME, key, Html.escape(row.ccuName()), key, key,
				FALLBACK_MINUTES, key, Html.escape(row.fallbackMinutes()), key,
				FALLBACK_VALUE, key, Html.escape(row.fallbackValue()), key,
				EXPIRY, key, Html.escape(row.expiry()), key);
	}

}
