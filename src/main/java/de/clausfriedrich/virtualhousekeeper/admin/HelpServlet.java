package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Heading;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * {@code GET /help} and {@code /help/<page>}: the help from {@code docs/en/} in the JAR, rendered
 * from Markdown. Readable without login (linked from the overview); logged in it shows the admin
 * menu. Links between the help pages ({@code calendar.md}) lead to {@code /help/calendar}.
 * The language folder leaves room for a German version ({@code docs/de/}) later.
 */
class HelpServlet extends HttpServlet {

	private static final long serialVersionUID = 1L;

	static final String PATH = "/help";

	static final String LANGUAGE = "en";

	private static final Pattern PAGE = Pattern.compile("[a-z0-9-]+");

	private static final Pattern MD_LINK = Pattern.compile("([a-z0-9-]+)\\.md(#[A-Za-z0-9-]*)?");

	private static final List<org.commonmark.Extension> EXTENSIONS = List.of(TablesExtension.create());

	private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();

	private static final HtmlRenderer RENDERER = HtmlRenderer.builder()
		.extensions(EXTENSIONS)
		.escapeHtml(true)
		.sanitizeUrls(true)
		.build();

	private final String serverName;

	HelpServlet(String serverName) {
		this.serverName = serverName;
	}

	@Override
	protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
		String path = request.getPathInfo();
		String page = path == null || path.equals("/") ? "index" : path.substring(1);
		String markdown = PAGE.matcher(page).matches() ? read(page) : null;
		if (markdown == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND);
			return;
		}
		Node document = PARSER.parse(markdown);
		String title = "Help";
		for (Node n = document.getFirstChild(); n != null; n = n.getNext()) {
			if (n instanceof Heading h && h.getLevel() == 1 && h.getFirstChild() instanceof Text t) {
				title = t.getLiteral();
				break;
			}
		}
		rewriteLinks(document);
		String user = AdminFilter.loggedInUser(request);
		String top = user == null
				? "<p class=\"muted\"><a href=\"" + OverviewServlet.PATH + "\">Overview</a> · <a href=\"" + PATH
						+ "\">Help contents</a></p>\n"
				: Html.nav(user) + (page.equals("index") ? "" : "<p class=\"muted\"><a href=\"" + PATH
						+ "\">Help contents</a></p>\n");
		Html.send(response, HttpServletResponse.SC_OK, serverName + " – " + (page.equals("index") ? "Help" : "Help: " + title),
				top + RENDERER.render(document), true);
	}

	/** {@code calendar.md} → {@code /help/calendar}; other links stay as they are. */
	private static void rewriteLinks(Node node) {
		for (Node n = node.getFirstChild(); n != null; n = n.getNext()) {
			if (n instanceof Link link) {
				Matcher m = MD_LINK.matcher(link.getDestination());
				if (m.matches()) {
					link.setDestination(PATH + "/" + (m.group(1).equals("index") ? "" : m.group(1))
							+ (m.group(2) == null ? "" : m.group(2)));
				}
			}
			rewriteLinks(n);
		}
	}

	/** The page from the JAR, {@code null} if there is none. */
	static String read(String page) throws IOException {
		try (InputStream in = HelpServlet.class.getResourceAsStream("/docs/" + LANGUAGE + "/" + page + ".md")) {
			return in == null ? null : new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
