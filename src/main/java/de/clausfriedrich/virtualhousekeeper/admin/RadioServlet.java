package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.clausfriedrich.virtualhousekeeper.VirtualHousekeeperServer.Housekeeper;
import de.clausfriedrich.virtualhousekeeper.radio.RadioConfig;
import de.clausfriedrich.virtualhousekeeper.radio.RadioService;
import de.clausfriedrich.virtualhousekeeper.radio.RadioService.SpeakerStatus;
import de.clausfriedrich.virtualhousekeeper.radio.Speaker;
import de.clausfriedrich.virtualhousekeeper.radio.SpeakerControl;
import de.clausfriedrich.virtualhousekeeper.radio.Station;
import de.clausfriedrich.virtualhousekeeper.triggers.RadioTarget;
import de.clausfriedrich.virtualhousekeeper.triggers.Trigger;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code /radio}: the speakers with their state, the radio stations with buttons to listen to them, and
 * the limits for everything the housekeeper plays. Saved in {@code radio.json}.
 */
class RadioServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	private static final Logger log = LoggerFactory.getLogger(RadioServlet.class);

	static final String PATH = "/radio";

	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

	/** What the speaker form shows; as typed, so that nothing is lost after an error. */
	private record SpeakerForm(String id, String room, String address, String volume, boolean ai) {
	}

	/** Likewise for the station form. */
	private record StationForm(String id, String name, String url, boolean active) {
	}

	private final String serverName;

	private final transient Housekeeper housekeeper;

	RadioServlet(String serverName, Housekeeper housekeeper) {
		this.serverName = serverName;
		this.housekeeper = housekeeper;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		RadioService radio = housekeeper.radio();
		Speaker speaker = radio == null ? null : radio.config().speaker(request.getParameter("speaker"));
		Station station = radio == null ? null : radio.config().station(request.getParameter("station"));
		String ok = request.getParameter("saved") != null ? "Saved."
				: request.getParameter("deleted") != null ? "Deleted."
						: request.getParameter("listening") != null
								? "The station plays for " + RadioService.TEST.toSeconds() + " seconds."
								: request.getParameter("stopped") != null ? "Stopped." : null;
		send(request, response, HttpServletResponse.SC_OK, ok, null,
				speaker == null ? null
						: new SpeakerForm(speaker.id(), speaker.room(), speaker.address(),
								Integer.toString(speaker.volume()), speaker.aiMayControl()),
				station == null ? null
						: new StationForm(station.id(), station.name(), station.url(), station.active()));
	}

	@Override
	protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
		RadioService radio = housekeeper.radio();
		if (radio == null) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null, "Not available.", null, null);
			return;
		}
		String action = text(request, "action");
		String id = text(request, "id");
		String result = "saved";
		SpeakerForm speakerForm = null;
		StationForm stationForm = null;
		try {
			RadioConfig c = radio.config();
			switch (action) {
				case "speaker" -> {
					speakerForm = new SpeakerForm(id, text(request, "room"), text(request, "address"),
							text(request, "volume"), request.getParameter("ai") != null);
					Speaker s = new Speaker(
							id.isEmpty() ? RadioConfig.newId(speakerForm.room(),
									c.speakers().stream().map(Speaker::id).toList()) : id,
							speakerForm.room(), speakerForm.address(), integer(speakerForm.volume(), "The volume"),
							speakerForm.ai());
					radio.save(c.withSpeakers(with(c.speakers(), id, c.speaker(id), s)));
				}
				case "station" -> {
					stationForm = new StationForm(id, text(request, "name"), text(request, "url"),
							request.getParameter("active") != null);
					Station s = new Station(
							id.isEmpty() ? RadioConfig.newId(stationForm.name(),
									c.stations().stream().map(Station::id).toList()) : id,
							stationForm.name(), stationForm.url(), stationForm.active());
					radio.save(c.withStations(with(c.stations(), id, c.station(id), s)));
				}
				case "deleteSpeaker" -> {
					checkUnused(id, t -> t.speakers().containsKey(id));
					radio.save(c.withSpeakers(with(c.speakers(), id, c.speaker(id), null)));
					result = "deleted";
				}
				case "deleteStation" -> {
					checkUnused(id, t -> t.stations().contains(id));
					radio.save(c.withStations(with(c.stations(), id, c.station(id), null)));
					result = "deleted";
				}
				case "limits" -> radio.save(new RadioConfig(c.speakers(), c.stations(), time(text(request, "quietFrom")),
						time(text(request, "quietTo")), integer(text(request, "maxVolume"), "The highest volume"),
						integer(text(request, "maxMinutes"), "The longest time")));
				case "listen" -> {
					radio.test(text(request, "speaker"), id);
					result = "listening";
				}
				case "stop" -> {
					radio.stop(id);
					result = "stopped";
				}
				default -> throw new IllegalArgumentException("Unknown action.");
			}
		}
		catch (IllegalArgumentException e) {
			send(request, response, HttpServletResponse.SC_BAD_REQUEST, null,
					("listen".equals(action) ? "" : "Not saved: ") + e.getMessage(), speakerForm, stationForm);
			return;
		}
		log.info("Radio: {} {} by '{}'", action, result, AdminFilter.loggedInUser(request));
		response.sendRedirect(PATH + "?" + result, HttpServletResponse.SC_SEE_OTHER);
	}

	/** An entry that a trigger uses stays, otherwise the trigger would silently play less or nothing. */
	private void checkUnused(String id, Predicate<RadioTarget> uses) {
		String names = housekeeper.triggers()
			.list()
			.stream()
			.filter(t -> t.radio() != null && uses.test(t.radio()))
			.map(Trigger::name)
			.collect(Collectors.joining(", "));
		if (!names.isEmpty()) {
			throw new IllegalArgumentException("It is used by these triggers: " + names + ".");
		}
	}

	/**
	 * The list with one entry replaced, added or removed.
	 *
	 * @param id  empty to add an entry
	 * @param old the entry with this id, {@code null} if there is none
	 * @param now {@code null} to remove the entry
	 */
	private static <T> List<T> with(List<T> list, String id, T old, T now) {
		List<T> changed = new ArrayList<>(list);
		if (id.isEmpty()) {
			changed.add(now);
		}
		else if (old == null) {
			throw new IllegalArgumentException("The entry does not exist any more.");
		}
		else if (now == null) {
			changed.remove(old);
		}
		else {
			changed.set(changed.indexOf(old), now);
		}
		return changed;
	}

	private static String text(HttpServletRequest request, String name) {
		String value = request.getParameter(name);
		return value == null ? "" : value.strip();
	}

	private static int integer(String text, String name) {
		try {
			return Integer.parseInt(text);
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException(name + " must be a whole number.");
		}
	}

	private static LocalTime time(String text) {
		try {
			return text.isEmpty() ? null : LocalTime.parse(text);
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("The time must look like 22:30.");
		}
	}

	private void send(HttpServletRequest request, HttpServletResponse response, int status, String ok, String error,
			SpeakerForm speaker, StationForm station) throws IOException {
		RadioService radio = housekeeper.radio();
		String body = radio == null
				? "<p class=\"muted\">Not available. The operations log says why.</p>"
				: playing(radio) + speakers(radio) + speakerForm(speaker) + stations(radio.config())
						+ stationForm(station) + limits(radio.config());
		Html.send(response, status, serverName + " – Radio", """
				<h1>Radio</h1>
				%s
				%s%s%s""".formatted(Html.nav(AdminFilter.loggedInUser(request)), Html.message("ok", ok),
				Html.message("error", error), body), true);
	}

	private String playing(RadioService radio) {
		StringBuilder html = new StringBuilder(
				"<p class=\"muted\">Internet radio on Sonos speakers in the home network.</p>\n");
		if (radio.lastProblem() != null) {
			html.append(Html.message("error", radio.lastProblem()));
		}
		for (RadioService.Playing p : radio.playing()) {
			html.append("<form method=\"post\" action=\"").append(PATH)
				.append("\"><input type=\"hidden\" name=\"action\" value=\"stop\"><input type=\"hidden\" name=\"id\" value=\"")
				.append(Html.escape(p.id())).append("\"><p>").append(Html.dot("ok")).append("The housekeeper plays ")
				.append(Html.escape(p.station())).append(" in ").append(Html.escape(p.room())).append(" until ")
				.append(TIME.format(p.endsAt().atZone(housekeeper.zone())))
				.append(". ").append(small("Stop", "")).append("</p></form>\n");
		}
		return html.toString();
	}

	private static String speakers(RadioService radio) {
		StringBuilder html = new StringBuilder("<h2>Speakers</h2>\n");
		List<SpeakerStatus> speakers = radio.speakers();
		if (speakers.isEmpty()) {
			return html.append("<p class=\"muted\">No speakers yet.</p>\n").toString();
		}
		html.append("<div class=\"scroll\"><table><tr><th>Room</th><th>IP address</th><th>Model</th><th>State</th>"
				+ "<th>Volume now</th><th>Volume for radio</th><th>AI</th><th>Group</th><th></th></tr>");
		for (SpeakerStatus s : speakers) {
			Speaker speaker = s.speaker();
			html.append("<tr><td>").append(Html.escape(speaker.room()))
				.append("</td><td>").append(Html.escape(speaker.address()))
				.append("</td><td>").append(s.description() == null ? ""
						: Html.escape(s.description().model()) + "<br><small class=\"muted\">"
								+ Html.escape(s.description().room()) + "</small>")
				.append("</td><td>").append(state(s))
				.append("</td><td>").append(s.volume() == null ? "" : s.volume())
				.append("</td><td>").append(speaker.volume())
				.append("</td><td>").append(speaker.aiMayControl() ? "may control" : "–")
				.append("</td><td>").append(group(s.group()))
				.append("</td><td>").append(change("speaker", "deleteSpeaker", speaker.id()))
				.append("</td></tr>");
		}
		return html.append("</table></div>\n").toString();
	}

	private static String state(SpeakerStatus s) {
		if (s.error() != null) {
			return Html.dot("down") + Html.escape(s.error());
		}
		if (!s.playback().playing()) {
			return Html.dot("off") + "stopped";
		}
		return Html.dot("ok") + "playing" + (s.playback().title() == null ? ""
				: "<br><small class=\"muted\">" + Html.escape(s.playback().title()) + "</small>");
	}

	private static String group(SpeakerControl.Group group) {
		if (group == null) {
			return "";
		}
		List<String> parts = new ArrayList<>();
		if (group.stereoPair()) {
			parts.add("stereo pair");
		}
		if (group.members().size() > 1) {
			parts.add("with " + group.members()
				.stream()
				.filter(m -> !m.equals(group.self()))
				.map(m -> Html.escape(m.room()))
				.collect(Collectors.joining(", ")));
		}
		return parts.isEmpty() ? "–" : String.join(", ", parts);
	}

	/** Link to edit an entry and button to delete it. */
	private static String change(String parameter, String delete, String id) {
		return "<a href=\"" + PATH + "?" + parameter + "=" + Html.escape(id) + "#" + parameter + "\">Edit</a> "
				+ "<form class=\"inline\" method=\"post\" action=\"" + PATH + "\"><input type=\"hidden\" name=\"action\" value=\""
				+ delete + "\"><input type=\"hidden\" name=\"id\" value=\"" + Html.escape(id) + "\">" + small("Delete", "")
				+ "</form>";
	}

	private static String small(String label, String attributes) {
		return "<button type=\"submit\" class=\"secondary outline\" style=\"padding:.1rem .5rem;width:auto\"" + attributes
				+ ">" + label + "</button>";
	}

	private static String speakerForm(SpeakerForm f) {
		boolean edit = f != null && !f.id().isEmpty();
		return """
				<h2 id="speaker">%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="speaker">
				<input type="hidden" name="id" value="%s">
				<div class="row">
				<label>Room<input name="room" value="%s" maxlength="60" required></label>
				<label>IP address<input name="address" value="%s" placeholder="192.168.1.20" required></label>
				<label>Volume for radio (1–100)<input name="volume" value="%s" inputmode="numeric" required></label>
				</div>
				<label class="check"><input type="checkbox" name="ai" value="true"%s> The AI may start and stop radio here, \
				while write access for the AI is on in the Settings</label>
				<p class="muted">The router must always give the speaker the same IP address. In the Sonos app, UPnP must be \
				on under Connection security.</p>
				<button type="submit">%s</button>%s
				</form>
				""".formatted(edit ? "Edit speaker" : "New speaker", PATH, Html.escape(f == null ? "" : f.id()),
				Html.escape(f == null ? "" : f.room()), Html.escape(f == null ? "" : f.address()),
				Html.escape(f == null ? "15" : f.volume()), Html.checked(f != null && f.ai()), edit ? "Save" : "Add", cancel(edit));
	}

	private static String stations(RadioConfig c) {
		StringBuilder html = new StringBuilder("<h2>Stations</h2>\n");
		if (c.stations().isEmpty()) {
			return html.append("<p class=\"muted\">No stations yet.</p>\n").toString();
		}
		html.append("<div class=\"scroll\"><table><tr><th>Name</th><th>Stream address</th><th>State</th><th>Listen for ")
			.append(RadioService.TEST.toSeconds())
			.append(" seconds</th><th></th></tr>");
		for (Station s : c.stations()) {
			html.append("<tr><td>").append(Html.escape(s.name()))
				.append("</td><td>").append(Html.escape(s.url()))
				.append("</td><td>").append(s.active() ? Html.dot("ok") + "active" : Html.dot("off") + "off")
				.append("</td><td>");
			if (c.speakers().isEmpty()) {
				html.append("<span class=\"muted\">no speaker</span>");
			}
			else {
				html.append("<form class=\"inline\" method=\"post\" action=\"").append(PATH)
					.append("\"><input type=\"hidden\" name=\"action\" value=\"listen\"><input type=\"hidden\" name=\"id\" value=\"")
					.append(Html.escape(s.id())).append("\">");
				for (Speaker speaker : c.speakers()) {
					html.append(small(Html.escape(speaker.room()),
							" name=\"speaker\" value=\"" + Html.escape(speaker.id()) + "\"")).append(' ');
				}
				html.append("</form>");
			}
			html.append("</td><td>").append(change("station", "deleteStation", s.id())).append("</td></tr>");
		}
		return html.append("</table></div>\n<p class=\"muted\">Listening works only while the speaker is silent and "
				+ "outside the quiet hours. In a group the station plays in all its rooms. Afterwards the volume and the "
				+ "source are as before.</p>\n").toString();
	}

	private static String stationForm(StationForm f) {
		boolean edit = f != null && !f.id().isEmpty();
		return """
				<h2 id="station">%s</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="station">
				<input type="hidden" name="id" value="%s">
				<div class="row">
				<label>Name<input name="name" value="%s" maxlength="60" required></label>
				<label>Stream address<input name="url" type="url" value="%s" placeholder="https://" required></label>
				</div>
				<label class="check"><input type="checkbox" name="active" value="true"%s> Active: may be chosen by the \
				housekeeper</label>
				<button type="submit">%s</button>%s
				</form>
				""".formatted(edit ? "Edit station" : "New station", PATH, Html.escape(f == null ? "" : f.id()),
				Html.escape(f == null ? "" : f.name()), Html.escape(f == null ? "" : f.url()),
				Html.checked(f == null || f.active()), edit ? "Save" : "Add", cancel(edit));
	}

	private static String cancel(boolean edit) {
		return edit ? " <a href=\"" + PATH + "\">Cancel</a>" : "";
	}

	private static String limits(RadioConfig c) {
		return """
				<h2 id="limits">Limits</h2>
				<form method="post" action="%s">
				<input type="hidden" name="action" value="limits">
				<div class="row">
				<label>Quiet hours from<input name="quietFrom" type="time" value="%s"></label>
				<label>to<input name="quietTo" type="time" value="%s"></label>
				<label>Highest volume (1–100)<input name="maxVolume" value="%d" inputmode="numeric" required></label>
				<label>Longest time (min)<input name="maxMinutes" value="%d" inputmode="numeric" required></label>
				</div>
				<p class="muted">They apply to everything the housekeeper plays. In the quiet hours nothing starts, and what \
				the housekeeper plays is stopped. Leave both times empty for no quiet hours.</p>
				<button type="submit">Save</button>
				</form>
				""".formatted(PATH, c.quietFrom() == null ? "" : c.quietFrom(), c.quietTo() == null ? "" : c.quietTo(),
				c.maxVolume(), c.maxMinutes());
	}

}
