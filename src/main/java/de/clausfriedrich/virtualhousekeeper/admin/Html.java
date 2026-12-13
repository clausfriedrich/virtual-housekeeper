package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

/** Small helpers for the HTML pages of the admin interface. No scripts, only inline CSS. */
final class Html {

	private static final String STYLE = """
			body{font-family:system-ui,sans-serif;max-width:40rem;margin:3rem auto;padding:0 1rem;color:#222}
			body.wide{max-width:80rem}
			h1{font-size:1.4rem}
			nav a{margin-right:1rem}
			label{display:block;margin:.8rem 0 .2rem}
			label.check{display:flex;gap:.5rem;align-items:center}
			input,select,textarea{font:inherit;padding:.4rem;width:100%;box-sizing:border-box}
			fieldset{border:1px solid #ddd;margin:1rem 0;padding:.5rem 1rem}
			.row{display:flex;gap:.5rem;flex-wrap:wrap}
			.row>*{flex:1;min-width:8rem}
			.inline{display:inline}
			input[type=checkbox]{width:auto}
			table{border-collapse:collapse;width:100%}
			th,td{border-bottom:1px solid #ddd;padding:.3rem .4rem;text-align:left;vertical-align:top}
			td input,td select{padding:.2rem;min-width:4rem}
			button{font:inherit;padding:.4rem 1rem;margin-top:1rem}
			.error{color:#b00020}
			.ok{color:#1b5e20}
			.muted{color:#666}
			.warning{color:#8a4b00;background:#fff4e5;padding:.4rem .6rem}""";

	private Html() {
	}

	static void send(HttpServletResponse response, int status, String title, String body) throws IOException {
		send(response, status, title, body, false);
	}

	/** Like {@link #send(HttpServletResponse, int, String, String)}; {@code wide} for pages with tables. */
	static void send(HttpServletResponse response, int status, String title, String body, boolean wide)
			throws IOException {
		send(response, status, title, body, wide, 0);
	}

	/**
	 * Like {@link #send(HttpServletResponse, int, String, String, boolean)}; with
	 * {@code refreshSeconds} &gt; 0 the browser reloads the page after that many seconds
	 * (meta refresh, works without scripts).
	 */
	static void send(HttpServletResponse response, int status, String title, String body, boolean wide,
			int refreshSeconds) throws IOException {
		response.setStatus(status);
		response.setContentType("text/html");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("""
				<!DOCTYPE html>
				<html lang="en">
				<head>
				<meta charset="utf-8">
				<meta name="viewport" content="width=device-width, initial-scale=1">
				%s<title>%s</title>
				<style>%s</style>
				</head>
				<body%s>
				%s
				</body>
				</html>
				""".formatted(refreshSeconds > 0 ? "<meta http-equiv=\"refresh\" content=\"" + refreshSeconds + "\">\n" : "",
				escape(title), STYLE, wide ? " class=\"wide\"" : "", body));
	}

	/** Navigation between the pages of the admin interface, with the logout button. */
	static String nav(String user) {
		return """
				<nav><a href="/">Overview</a><a href="/admin">Start</a><a href="/variables">Variables</a><a href="/calendar">Calendar</a><a href="/weather">Weather</a><a href="/triggers">Triggers</a><a href="/cameras">Cameras</a><a href="/settings">Settings</a>\
				<a href="/changes">Event log</a></nav>
				<form method="post" action="/logout">
				<p class="muted">Logged in as %s <button type="submit">Log out</button></p>
				</form>""".formatted(escape(user));
	}

	/** A message paragraph, or an empty string if there is none. */
	static String message(String cssClass, String text) {
		return text == null ? "" : "<p class=\"" + cssClass + "\">" + escape(text) + "</p>\n";
	}

	static String checked(boolean value) {
		return value ? " checked" : "";
	}

	static String escape(String text) {
		if (text == null) {
			return "";
		}
		StringBuilder sb = new StringBuilder(text.length());
		for (char c : text.toCharArray()) {
			switch (c) {
				case '<' -> sb.append("&lt;");
				case '>' -> sb.append("&gt;");
				case '&' -> sb.append("&amp;");
				case '"' -> sb.append("&quot;");
				case '\'' -> sb.append("&#39;");
				default -> sb.append(c);
			}
		}
		return sb.toString();
	}

}
