package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

/** Small helpers for the HTML pages of the admin interface. No scripts, only inline CSS. */
final class Html {

	private static final String STYLE = """
			body{font-family:system-ui,sans-serif;max-width:40rem;margin:3rem auto;padding:0 1rem;color:#222}
			h1{font-size:1.4rem}
			label{display:block;margin:.8rem 0 .2rem}
			input{font:inherit;padding:.4rem;width:100%;box-sizing:border-box}
			button{font:inherit;padding:.4rem 1rem;margin-top:1rem}
			.error{color:#b00020}
			.muted{color:#666}""";

	private Html() {
	}

	static void send(HttpServletResponse response, int status, String title, String body) throws IOException {
		response.setStatus(status);
		response.setContentType("text/html");
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("""
				<!DOCTYPE html>
				<html lang="en">
				<head>
				<meta charset="utf-8">
				<meta name="viewport" content="width=device-width, initial-scale=1">
				<title>%s</title>
				<style>%s</style>
				</head>
				<body>
				%s
				</body>
				</html>
				""".formatted(escape(title), STYLE, body));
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
