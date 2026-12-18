package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /assets/...}: the style sheets shipped in the JAR (Pico CSS), readable without login
 * because the overview uses them. No CDN: the pages work without internet access.
 */
class AssetServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/assets/*";

	static final String PICO = "/assets/pico.min.css";

	/** File name to content type; nothing else is served. */
	private static final Map<String, String> FILES = Map.of("pico.min.css", "text/css", "pico-LICENSE.md",
			"text/plain", "lucide-LICENSE.txt", "text/plain");

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String name = request.getPathInfo() == null ? "" : request.getPathInfo().substring(1);
		String type = FILES.get(name);
		InputStream in = type == null ? null : AssetServlet.class.getResourceAsStream("assets/" + name);
		if (in == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		try (in) {
			response.setContentType(type);
			response.setCharacterEncoding("UTF-8");
			// Overrides the "no-store" of the filter: the files only change with a new version
			response.setHeader("Cache-Control", "public, max-age=86400");
			in.transferTo(response.getOutputStream());
		}
	}

}
