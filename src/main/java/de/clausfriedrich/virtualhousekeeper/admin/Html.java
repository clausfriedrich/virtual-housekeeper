package de.clausfriedrich.virtualhousekeeper.admin;

import java.io.IOException;
import java.util.List;

import de.clausfriedrich.virtualhousekeeper.status.SystemStatus;

import jakarta.servlet.http.HttpServletResponse;

/**
 * Small helpers for the HTML pages: Pico CSS from {@code /assets} plus a little inline CSS, no
 * scripts. Admin pages get a sidebar (a menu button on small screens) and a top bar with the
 * connections and open warnings.
 */
final class Html {

	private static final String STYLE = """
			:root{--pico-font-size:100%}
			body>main.page{max-width:44rem;padding:1.5rem 1rem}
			body.wide>main.page{max-width:90rem}
			h1{font-size:1.6rem;margin-bottom:1rem}
			h2{font-size:1.25rem;margin-top:1.5rem}
			.row{display:flex;gap:.75rem;flex-wrap:wrap}
			.row>*{flex:1;min-width:8rem}
			.inline{display:inline}
			label.check{display:flex;gap:.5rem;align-items:center}
			td input,td select{margin-bottom:0;padding:.25rem .5rem;min-width:4rem;height:auto}
			table{font-size:.95rem}
			.error{color:var(--pico-del-color)}
			.ok{color:var(--pico-ins-color)}
			.muted{color:var(--pico-muted-color)}
			.warning{color:#8a4b00;background:#fff4e5;padding:.4rem .6rem;border-radius:var(--pico-border-radius)}
			@media (prefers-color-scheme:dark){.warning{color:#ffcc80;background:#3e2a10}}
			tr.warning td{background:inherit;color:inherit}
			.dot{display:inline-block;width:.7rem;height:.7rem;border-radius:50%;margin-right:.35rem;vertical-align:baseline;background:#9e9e9e}
			.dot.ok{background:#2e7d32}.dot.warn{background:#f9a825}.dot.down{background:#c62828}.dot.off{background:#9e9e9e}
			.layout{display:grid;grid-template-columns:15rem 1fr;min-height:100vh}
			.layout>aside{border-right:1px solid var(--pico-muted-border-color);padding:1rem}
			.layout>aside .brand{font-weight:bold;display:block;margin-bottom:.5rem}
			.layout>aside nav.side ul{display:block;padding:0;margin:0}
			.layout>aside nav.side li{display:block;padding:.15rem 0;list-style:none}
			.layout>aside nav.side a[aria-current]{font-weight:bold;text-decoration:underline}
			.layout>aside form{margin-top:1rem;font-size:.9rem}
			.layout>aside form button{padding:.3rem .8rem;width:auto}
			#menu-toggle,label.menu-button{display:none}
			.content{min-width:0}
			.topbar{display:flex;gap:1.25rem;flex-wrap:wrap;align-items:center;padding:.6rem 1.5rem;border-bottom:1px solid var(--pico-muted-border-color);font-size:.9rem}
			.topbar .warnings{margin-left:auto}
			.content>main{padding:1.5rem;max-width:44rem}
			body.wide .content>main{max-width:90rem}
			@media (max-width:768px){
			.layout{grid-template-columns:1fr}
			.layout>aside{border-right:none;border-bottom:1px solid var(--pico-muted-border-color)}
			label.menu-button{display:inline-block;cursor:pointer;margin:0}
			.layout>aside nav.side,.layout>aside form{display:none}
			#menu-toggle:checked~nav.side,#menu-toggle:checked~form{display:block}
			.content>main{padding:1rem}
			.topbar{padding:.5rem 1rem}}
			.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(13rem,1fr));gap:1rem;margin-bottom:1rem}
			.tiles>article{margin:0;padding:1rem}
			.tiles h3{font-size:1rem;margin-bottom:.4rem}
			.tiles .big{font-size:1.5rem;font-weight:bold;display:block}
			.tiles svg.chart{display:block;width:100%;height:4.5rem;margin-top:.5rem;overflow:visible}
			svg.chart .line{fill:none;stroke:var(--pico-primary);stroke-width:2;vector-effect:non-scaling-stroke;stroke-linejoin:round}
			svg.chart .band{fill:var(--pico-primary);opacity:.18}
			svg.chart .bar{fill:var(--pico-primary)}
			svg.chart .base{stroke:var(--pico-muted-border-color);stroke-width:1;vector-effect:non-scaling-stroke}
			svg.chart .day{stroke:var(--pico-muted-border-color);stroke-width:1;stroke-dasharray:2 3;vector-effect:non-scaling-stroke}
			.cal{display:grid;grid-template-columns:3rem repeat(3,minmax(0,1fr));column-gap:.4rem;row-gap:.3rem;margin-bottom:1rem;font-size:.85rem}
			.cal-head{text-align:center;padding:.4rem .2rem;border-radius:var(--pico-border-radius);background:var(--pico-card-background-color);box-shadow:var(--pico-card-box-shadow)}
			.cal-head strong,.cal-head small{display:block}.cal-head small{color:var(--pico-muted-color)}
			.cal-head.today{background:var(--pico-primary-background);color:var(--pico-primary-inverse)}
			.cal-head.today small{color:inherit;opacity:.85}
			.cal-label{font-size:.75rem;color:var(--pico-muted-color);text-align:right;align-self:center}
			.cal-allday{display:flex;flex-direction:column;gap:.2rem;min-width:0}
			.cal-allday .cal-entry{display:block;padding:.15rem .4rem}
			.cal-hours{position:relative}
			.cal-hours span{position:absolute;right:.2rem;transform:translateY(-50%);font-size:.7rem;color:var(--pico-muted-color)}
			.cal-hours span:first-child{transform:none}
			.cal-day{position:relative;border:1px solid var(--pico-muted-border-color);border-radius:var(--pico-border-radius);background-image:linear-gradient(to bottom,rgba(128,128,128,.25) 1px,transparent 1px);background-size:100% 2.6rem;background-repeat:repeat-y;overflow:hidden}
			.cal-day.today{border-color:var(--pico-primary)}
			.cal-day .cal-entry{position:absolute;padding:.1rem .3rem;box-sizing:border-box;border-left-width:3px;line-height:1.2}
			.cal-entry{border-radius:.3rem;border:1px solid;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.8rem}
			.cal-day .cal-entry{white-space:normal;overflow-wrap:normal;min-height:1.35rem}
			.cal-entry small{font-size:.7rem;opacity:.8}
			.cal-entry.trigger{background:#e3f2fd;border-color:#1e88e5;color:#0d47a1}
			.cal-entry.status{background:#e8f5e9;border-color:#43a047;color:#1b5e20}
			.cal-entry.planned{background:#f3e5f5;border-color:#8e24aa;color:#4a148c}
			.cal-entry.info{background:#eceff1;border-color:#90a4ae;color:#37474f}
			.cal-entry.ignored{background:#fff4e5;border-color:#f9a825;color:#8a4b00}
			@media (prefers-color-scheme:dark){
			.cal-entry.trigger{background:#0d2a45;border-color:#64b5f6;color:#bbdefb}
			.cal-entry.status{background:#16331a;border-color:#81c784;color:#c8e6c9}
			.cal-entry.planned{background:#2e1736;border-color:#ce93d8;color:#e1bee7}
			.cal-entry.info{background:#263238;border-color:#78909c;color:#cfd8dc}
			.cal-entry.ignored{background:#3e2a10;border-color:#ffb74d;color:#ffcc80}}
			.cal-now{position:absolute;left:0;right:0;border-top:2px solid #e53935;z-index:2}
			.cal-now::before{content:"";position:absolute;left:-1px;top:-5px;width:8px;height:8px;border-radius:50%;background:#e53935}
			.cal-legend{display:flex;gap:.5rem;flex-wrap:wrap;margin:-.4rem 0 1rem 3.4rem}
			.cal-legend .cal-entry{padding:0 .4rem;font-size:.75rem}
			@media (max-width:768px){.cal{grid-template-columns:2.4rem repeat(3,minmax(0,1fr));column-gap:.2rem;font-size:.8rem}.cal-legend{margin-left:0}}""";

	/** The pages of the admin menu, in this order. */
	private static final List<String[]> MENU = List.of(new String[] { "/", "Overview" },
			new String[] { "/admin", "Start" }, new String[] { "/variables", "Variables" },
			new String[] { "/calendar", "Calendar" }, new String[] { "/weather", "Weather" },
			new String[] { "/trends", "Trends" }, new String[] { "/triggers", "Triggers" }, new String[] { "/cameras", "Cameras" },
			new String[] { "/settings", "Settings" }, new String[] { "/changes", "Event log" },
			new String[] { "/help", "Help" });

	/** The connections shown in the top bar: check name and label. */
	private static final List<String[]> CONNECTIONS = List.of(new String[] { "ccu", "CCU" },
			new String[] { "historian", "CCU-Historian" }, new String[] { "openMeteo", "Open-Meteo" });

	/** Marks the navigation in a body; {@link #send} turns it into the sidebar layout. */
	private static final char MARK = '\u0000';

	/** Source of the top bar; set once by {@link AdminServer}. */
	private static volatile SystemStatus status;

	private Html() {
	}

	static void useStatus(SystemStatus systemStatus) {
		status = systemStatus;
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
	 * (meta refresh, works without scripts). A body with {@link #nav(String)} gets the admin layout.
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
				<meta name="color-scheme" content="light dark">
				%s<title>%s</title>
				<link rel="stylesheet" href="%s">
				<style>%s</style>
				</head>
				<body%s>
				%s
				</body>
				</html>
				""".formatted(refreshSeconds > 0 ? "<meta http-equiv=\"refresh\" content=\"" + refreshSeconds + "\">\n" : "",
				escape(title), AssetServlet.PICO, STYLE, wide ? " class=\"wide\"" : "", layout(title, body)));
	}

	/** Puts a body with navigation into sidebar, top bar and main part; others into a plain main part. */
	private static String layout(String title, String body) {
		int start = body.indexOf(MARK);
		int end = start < 0 ? -1 : body.indexOf(MARK, start + 1);
		if (end < 0) {
			return "<main class=\"container page\">\n" + body + "\n</main>";
		}
		String user = body.substring(start + 1, end);
		String rest = body.substring(0, start) + body.substring(end + 1);
		String page = title.contains(" – ") ? title.substring(title.lastIndexOf(" – ") + 3) : title;
		StringBuilder menu = new StringBuilder();
		for (String[] item : MENU) {
			boolean current = item[1].equals(page) || "Start".equals(item[1]) && "Configuration".equals(page)
					|| "Help".equals(item[1]) && page.startsWith("Help");
			menu.append("<li><a href=\"")
				.append(item[0])
				.append('"')
				.append(current ? " aria-current=\"page\"" : "")
				.append('>')
				.append(item[1])
				.append("</a></li>");
		}
		return """
				<div class="layout">
				<aside>
				<span class="brand">Virtual Housekeeper</span>
				<input type="checkbox" id="menu-toggle"><label for="menu-toggle" class="menu-button" role="button">☰ Menu</label>
				<nav class="side"><ul>%s</ul></nav>
				<form method="post" action="/logout">
				<p class="muted">Logged in as %s<br><button type="submit" class="secondary outline">Log out</button></p>
				</form>
				</aside>
				<div class="content">
				%s
				<main>
				%s
				</main>
				</div>
				</div>""".formatted(menu, escape(user), topBar(), rest);
	}

	/** Connections to CCU, CCU-Historian and Open-Meteo, and the number of open warnings. */
	static String topBar() {
		SystemStatus s = status;
		if (s == null) {
			return "";
		}
		SystemStatus.Report report = s.report();
		StringBuilder html = new StringBuilder("<header class=\"topbar\">");
		for (String[] connection : CONNECTIONS) {
			report.checks()
				.stream()
				.filter(c -> c.name().equals(connection[0]))
				.findFirst()
				.ifPresent(c -> html.append("<span title=\"")
					.append(escape(c.message()))
					.append("\">")
					.append(dot(c))
					.append(connection[1])
					.append("</span>"));
		}
		long open = report.checks().stream().filter(c -> c.level() != SystemStatus.Level.OK).count();
		html.append("<a class=\"warnings\" href=\"/\">")
			.append(open == 0 ? "<span class=\"dot ok\"></span>No warnings"
					: "<span class=\"dot warn\"></span>" + open + (open == 1 ? " warning" : " warnings"))
			.append("</a></header>");
		return html.toString();
	}

	/** A coloured dot for a check: green ok, yellow warn, red down, grey not configured. */
	static String dot(SystemStatus.Check check) {
		String css = switch (check.level()) {
			case OK -> check.message().contains("not configured") || check.message().startsWith("no location")
					? "off" : "ok";
			case WARN -> "warn";
			case DOWN -> "down";
		};
		return dot(css);
	}

	/** A coloured dot: {@code ok}, {@code warn}, {@code down} or {@code off}. */
	static String dot(String css) {
		return "<span class=\"dot " + css + "\"></span>";
	}

	/** Marks the page as admin page: {@link #send} builds the sidebar with the logout button from it. */
	static String nav(String user) {
		return MARK + (user == null ? "" : user) + MARK;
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
