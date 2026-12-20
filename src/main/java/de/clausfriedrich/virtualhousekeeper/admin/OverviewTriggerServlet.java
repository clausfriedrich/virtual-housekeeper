package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.events.Event;
import de.clausfriedrich.virtualhousekeeper.events.EventGroup;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import de.clausfriedrich.virtualhousekeeper.triggers.TriggerRepository;
import de.clausfriedrich.virtualhousekeeper.variables.VariableRegistry;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code POST /overview/trigger}: switches a trigger active or inactive from the overview. Only for
 * logged-in users (the {@link AdminFilter} lets nobody else through), only while the admin allows it
 * in the settings, and only for triggers marked "Can be switched on the overview". Saving the
 * trigger makes the scheduler plan it anew: switched on, it runs as usual by its times and
 * conditions (also catching up a window that is already running); switched off, a window that is
 * switched on right now ends at once.
 */
class OverviewTriggerServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(OverviewTriggerServlet.class);

	static final String PATH = "/overview/trigger";

	private final transient VariableRegistry registry;

	private final transient TriggerRepository triggers;

	OverviewTriggerServlet(VariableRegistry registry, TriggerRepository triggers) {
		this.registry = registry;
		this.triggers = triggers;
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		if (!registry.global().overviewTriggerSwitches()) {
			response.sendError(HttpServletResponse.SC_FORBIDDEN, "Trigger switches on the overview are off.");
			return;
		}
		String id = request.getParameter("id");
		String active = request.getParameter("active");
		Optional<Trigger> trigger = id == null ? Optional.empty() : triggers.get(id);
		if (trigger.isEmpty() || !trigger.get().onOverview()) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "No trigger that can be switched here.");
			return;
		}
		if (!"true".equals(active) && !"false".equals(active)) {
			response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Unknown action.");
			return;
		}
		boolean on = Boolean.parseBoolean(active);
		Trigger t = trigger.get();
		if (t.active() != on) {
			try {
				triggers.save(t.withActive(on));
			}
			catch (RuntimeException e) {
				log.error("Could not switch trigger '{}': {}", t.id(), e.getMessage());
				response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, "Could not save: " + e.getMessage());
				return;
			}
			String user = AdminFilter.loggedInUser(request);
			log.info("Trigger '{}' set {} on the overview by '{}'", t.id(), on ? "active" : "inactive", user);
			registry.events()
				.write(Event.of(EventGroup.ADMIN, on ? "trigger_activated" : "trigger_deactivated")
					.withBy("admin")
					.withTrigger(t.name())
					.withNote("on the overview by " + user));
		}
		response.sendRedirect(OverviewServlet.PATH, HttpServletResponse.SC_SEE_OTHER);
	}

	/**
	 * The section on the overview: one row per trigger that can be switched there, with its state and
	 * a button. Empty if the user is not logged in, the switches are off or no trigger is marked.
	 */
	static String section(String user, VariableRegistry registry, TriggerRepository triggers) {
		if (user == null || triggers == null || !registry.global().overviewTriggerSwitches()) {
			return "";
		}
		List<Trigger> list = triggers.list().stream().filter(Trigger::onOverview).toList();
		if (list.isEmpty()) {
			return "";
		}
		StringBuilder html = new StringBuilder("<h2>Triggers</h2>\n<table><tr><th>Trigger</th><th>Days</th>"
				+ "<th>Start</th><th>End</th><th>State</th><th></th></tr>");
		for (Trigger t : list) {
			html.append("<tr><td>")
				.append(Html.escape(t.name()))
				.append("</td><td>")
				.append(Html.escape(t.calendar() ? "calendar entries" : t.describeWeekdays()))
				.append("</td><td>")
				.append(Html.escape(t.start().describe()))
				.append("</td><td>")
				.append(Html.escape(t.end().describe()))
				.append("</td><td>")
				.append(Html.dot(t.active() ? "ok" : "off"))
				.append(t.active() ? "Active" : "Inactive")
				.append("</td><td><form method=\"post\" action=\"")
				.append(PATH)
				.append("\" style=\"margin:0\"><input type=\"hidden\" name=\"id\" value=\"")
				.append(Html.escape(t.id()))
				.append("\"><input type=\"hidden\" name=\"active\" value=\"")
				.append(!t.active())
				.append("\"><button type=\"submit\" style=\"margin:0;padding:.3rem .9rem;width:auto\"")
				.append(t.active() ? " class=\"secondary\">Switch off" : ">Switch on")
				.append("</button></form></td></tr>");
		}
		return html.append("</table>\n<p class=\"muted\">Active triggers switch by their times and conditions; "
				+ "switched off, a trigger that is on right now ends at once.</p>\n").toString();
	}

}
