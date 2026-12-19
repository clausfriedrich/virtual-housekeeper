package de.clausfriedrich.virtualhousekeeper.admin;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import de.clausfriedrich.virtualhousekeeper.historian.HistorianClient.DataPoint;
import de.clausfriedrich.virtualhousekeeper.trends.TrendService;

/**
 * Choosing a data point of the CCU-Historian in a form without scripts: a text field with a
 * {@code datalist} whose entries start with the id ({@code "30 – Aussen (TEMPERATURE, °C)"}). The
 * browser suggests entries while typing; an id can still be typed by hand.
 */
final class HistorianDataPoints {

	/** Id of the {@code datalist}; a field refers to it with {@code list="..."}. */
	static final String LIST = "historian-data-points";

	private static final Pattern LEADING_ID = Pattern.compile("^(-?\\d+)(\\s|$)");

	private HistorianDataPoints() {
	}

	/** The data points for the list; empty without the trend service or the CCU-Historian. */
	static TrendService.DataPoints of(TrendService trends) {
		return trends == null || !trends.historianConfigured() ? new TrendService.DataPoints(List.of(), null)
				: trends.dataPoints();
	}

	/**
	 * The id from the field: a number, or an entry of the list. {@code null} if empty.
	 *
	 * @throws IllegalArgumentException if the field does not start with a number
	 */
	static Long id(String field) {
		String text = field == null ? "" : field.strip();
		if (text.isEmpty()) {
			return null;
		}
		Matcher m = LEADING_ID.matcher(text);
		if (!m.find()) {
			throw new IllegalArgumentException("Choose a data point of the CCU-Historian from the list or enter its id.");
		}
		try {
			return Long.parseLong(m.group(1));
		}
		catch (NumberFormatException e) {
			throw new IllegalArgumentException("The CCU-Historian id must be a whole number.");
		}
	}

	/** The entry of the list for a data point; starts with the id. */
	static String entry(DataPoint d) {
		String iseName = d.iseName();
		StringBuilder details = new StringBuilder(iseName.substring(iseName.lastIndexOf('.') + 1));
		if (d.unit() != null) {
			details.append(", ").append(d.unit());
		}
		if (d.room() != null) {
			details.append(", ").append(d.room());
		}
		return d.id() + " – " + TrendService.label(d) + " (" + details + ")";
	}

	/** The entry of the list if the data point is known, otherwise the id; empty for {@code null}. */
	static String field(Long id, TrendService.DataPoints points) {
		if (id == null) {
			return "";
		}
		return points.list().stream().filter(d -> d.id() == id).findFirst().map(HistorianDataPoints::entry)
			.orElse(Long.toString(id));
	}

	/** The {@code datalist}, after a warning if the list could not be read. */
	static String dataList(TrendService.DataPoints points) {
		StringBuilder html = new StringBuilder();
		if (points.error() != null) {
			html.append("<p class=\"warning\">").append(Html.escape(points.error()))
				.append(" Enter the id of the data point by hand.</p>\n");
		}
		html.append("<datalist id=\"").append(LIST).append("\">");
		for (DataPoint d : points.list()) {
			html.append("<option value=\"").append(Html.escape(entry(d))).append("\"></option>");
		}
		return html.append("</datalist>").toString();
	}

}
