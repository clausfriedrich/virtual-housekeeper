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
			:root:not([data-theme=dark]),[data-theme=light]{
			--vh-surface:#fff;--vh-tint:rgba(13,124,134,.10);--vh-shadow:0 1px 2px rgba(16,24,40,.05),0 4px 14px rgba(16,24,40,.06);
			--vh-shadow-hover:0 2px 4px rgba(16,24,40,.06),0 10px 24px rgba(16,24,40,.10);
			--pico-background-color:#f3f5f8;--pico-card-background-color:#fff;--pico-card-sectioning-background-color:#fff;
			--pico-primary:#0d7c86;--pico-primary-background:#0d7c86;--pico-primary-hover:#0a646c;--pico-primary-hover-background:#0a646c;
			--pico-primary-underline:rgba(13,124,134,.45);--pico-primary-focus:rgba(13,124,134,.35);--pico-primary-inverse:#fff;
			--pico-form-element-background-color:#fff;--pico-muted-border-color:#e4e8ee}
			@media (prefers-color-scheme:dark){:root:not([data-theme]){
			--vh-surface:#1a2029;--vh-tint:rgba(62,196,206,.14);--vh-shadow:0 1px 2px rgba(0,0,0,.3),0 4px 14px rgba(0,0,0,.25);
			--vh-shadow-hover:0 2px 4px rgba(0,0,0,.35),0 10px 24px rgba(0,0,0,.35);
			--pico-background-color:#11151c;--pico-card-background-color:#1a2029;--pico-card-sectioning-background-color:#1a2029;
			--pico-primary:#3ec4ce;--pico-primary-background:#14939d;--pico-primary-hover:#6fd6dd;--pico-primary-hover-background:#17a7b2;
			--pico-primary-underline:rgba(62,196,206,.45);--pico-primary-focus:rgba(62,196,206,.35);--pico-primary-inverse:#fff;
			--pico-form-element-background-color:#151a22;--pico-muted-border-color:#262e3a}}
			:root{--pico-font-size:100%;--pico-border-radius:.6rem}
			body{-webkit-font-smoothing:antialiased}
			body>main.page{max-width:44rem;padding:1.5rem 1rem}
			body.wide>main.page{max-width:90rem}
			h1{font-size:1.6rem;margin-bottom:1rem;letter-spacing:-.01em}
			h2{font-size:1.15rem;margin-top:2rem;letter-spacing:-.01em}
			form>h3{font-size:1rem}
			.scroll{overflow-x:auto}
			h1.brand-title{display:flex;align-items:center;gap:.6rem}
			h1.brand-title .icon{width:1.9rem;height:1.9rem;padding:.35rem;box-sizing:content-box;border-radius:.7rem;color:var(--pico-primary-inverse);background:var(--pico-primary-background)}
			svg.icon{width:1.15rem;height:1.15rem;flex:none;fill:none;stroke:currentColor;stroke-width:2;stroke-linecap:round;stroke-linejoin:round;vertical-align:-.2em}
			.row{display:flex;gap:.75rem;flex-wrap:wrap}
			.row>*{flex:1;min-width:8rem}
			.inline{display:inline}
			label.check{display:flex;gap:.5rem;align-items:center}
			label.check input{flex:none}
			.segments{display:flex;gap:.25rem;padding:.25rem;background:var(--pico-muted-border-color);border-radius:var(--pico-border-radius);margin-bottom:.75rem;max-width:26rem}
			.segments label{flex:1;margin:0;padding:.5rem .4rem;text-align:center;border-radius:.45rem;cursor:pointer;color:var(--pico-muted-color);font-weight:500}
			.segments input{position:absolute;opacity:0;pointer-events:none}
			.segments label:has(:checked){background:var(--pico-primary-background);color:var(--pico-primary-inverse);font-weight:600}
			.segments label:has([type=checkbox]:checked)::before{content:"✓ "}
			.segments label:has(:focus-visible){outline:2px solid var(--pico-primary);outline-offset:2px}
			form:has([name=targetCcu]:not(:checked)) .target-ccu,form:has([name=targetSensibo]:not(:checked)) .target-sensibo,form:has([name=targetSonos]:not(:checked)) .target-sonos,form:has([name=acEnd][value=off]:checked) .run-on{display:none}
			form:not(:has([name=targetSensibo])) .target-sensibo,form:not(:has([name=targetSonos])) .target-sonos{display:none}
			td:where(:not(.editor)) input,td:where(:not(.editor)) select{margin-bottom:0;padding:.25rem .5rem;min-width:4rem;height:auto}
			/* Pico's arrow is a data: image, which the Content-Security-Policy blocks: draw it with gradients. */
			select:not([multiple],[size]){background-image:linear-gradient(45deg,transparent 50%,currentColor 50%),linear-gradient(-45deg,transparent 50%,currentColor 50%);background-position:right 1rem center,right .65rem center;background-size:.35rem .35rem;background-repeat:no-repeat}
			td select[name^="ccuName:"]{min-width:12rem;padding-right:2rem}
			table{font-size:.95rem;background:var(--vh-surface);border-radius:var(--pico-border-radius);box-shadow:var(--vh-shadow);border-collapse:separate;border-spacing:0;overflow:hidden}
			th,td{background:transparent!important}
			thead th,table tr:first-child th{font-size:.75rem;text-transform:uppercase;letter-spacing:.06em;color:var(--pico-muted-color);font-weight:600}
			tbody tr:last-child td,table tr:last-child td{border-bottom:none}
			table tr:not(:first-child):hover td{background:var(--vh-tint)!important}
			/* The form below a row of the triggers: as wide as the visible part of the table, also when that scrolls sideways */
			.triggers{container-type:inline-size;scroll-margin-top:1rem}
			.triggers>table{overflow:clip;margin-bottom:0;table-layout:fixed;min-width:58rem}
			.triggers>table>tbody>tr>td{overflow-wrap:break-word}
			.triggers th:nth-child(1){width:18%}.triggers th:nth-child(2){width:10%}.triggers th:nth-child(3){width:17%}.triggers th:nth-child(4){width:8.5%}.triggers th:nth-child(5){width:10.5%}.triggers th:nth-child(6){width:10.5%}.triggers th:nth-child(7){width:9.5%}
			details.group{margin-bottom:.75rem;border-bottom:none;padding-bottom:0}
			details.group>summary,details.group[open]>summary:not([role]){color:inherit}
			details.group>summary{padding:.75rem 1rem;font-weight:600;background:var(--vh-surface);border-radius:var(--pico-border-radius);box-shadow:var(--vh-shadow);list-style:none}
			details.group>summary::-webkit-details-marker{display:none}
			/* Pico's arrow is a data: image, too: an own one on the left */
			details.group>summary::after{display:none}
			details.group>summary::before{content:"▸";display:inline-block;width:1.2rem;color:var(--pico-primary)}
			details.group[open]>summary{margin-bottom:.5rem}
			details.group[open]>summary::before{content:"▾"}
			details.group>summary .muted,details.group>summary .problems{font-weight:400;margin-left:.5rem;font-size:.9rem}
			.triggers tr[id]{scroll-margin-top:.5rem}
			.triggers a.edit{display:inline-block;padding:.35rem .9rem;margin-top:.35rem;border:1px solid var(--pico-primary);border-radius:var(--pico-border-radius);font-size:.85rem;text-decoration:none}
			.triggers tr.editing>td{background:var(--vh-tint)!important;border-bottom:none}
			.triggers td.editor{padding:0}
			.triggers table tr.editor:hover td{background:transparent!important}
			.triggers .panel{position:sticky;left:0;width:100cqw;box-sizing:border-box;padding:1rem;border-left:4px solid var(--pico-primary)}
			.triggers .panel>*{max-width:60rem}
			.triggers .panel>h2{margin-top:0}
			a.cancel{display:block;margin-bottom:1rem;--pico-background-color:transparent;--pico-color:var(--pico-primary);--pico-border-color:var(--pico-primary)}
			.error{color:var(--pico-del-color)}
			.ok{color:var(--pico-ins-color)}
			.muted{color:var(--pico-muted-color)}
			.warning{color:#8a4b00;background:#fff4e5;padding:.6rem .8rem;border-radius:var(--pico-border-radius);border-left:4px solid #f59e0b}
			@media (prefers-color-scheme:dark){.warning{color:#ffcc80;background:#33240f}}
			tr.warning td{background:inherit;color:inherit}
			.dot{display:inline-block;width:.6rem;height:.6rem;border-radius:50%;margin-right:.45rem;vertical-align:.08em;background:#9ca3af;box-shadow:0 0 0 3px rgba(156,163,175,.22)}
			.dot.ok{background:#16a34a;box-shadow:0 0 0 3px rgba(22,163,74,.2)}
			.dot.warn{background:#f59e0b;box-shadow:0 0 0 3px rgba(245,158,11,.22)}
			.dot.down{background:#dc2626;box-shadow:0 0 0 3px rgba(220,38,38,.2)}
			.dot.off{background:#9ca3af}
			.layout{display:grid;grid-template-columns:15rem 1fr;min-height:100vh}
			.layout>aside{background:var(--vh-surface);border-right:1px solid var(--pico-muted-border-color);padding:1.1rem .8rem}
			.layout>aside .brand{font-weight:700;display:flex;align-items:center;gap:.5rem;margin:0 .4rem 1rem;letter-spacing:-.01em}
			.layout>aside .brand .icon{width:1.3rem;height:1.3rem;padding:.3rem;box-sizing:content-box;border-radius:.5rem;color:var(--pico-primary-inverse);background:var(--pico-primary-background)}
			.layout>aside nav.side ul{display:block;padding:0;margin:0}
			.layout>aside nav.side li{display:block;padding:0;margin:0 0 .1rem;list-style:none}
			.layout>aside nav.side a{display:flex;align-items:center;gap:.65rem;padding:.45rem .6rem;border-radius:.5rem;color:inherit;text-decoration:none;font-size:.95rem;transition:background .15s,color .15s}
			.layout>aside nav.side a .icon{color:var(--pico-muted-color);transition:color .15s}
			.layout>aside nav.side a:hover{background:var(--vh-tint)}
			.layout>aside nav.side a[aria-current]{background:var(--vh-tint);color:var(--pico-primary);font-weight:600}
			.layout>aside nav.side a[aria-current] .icon,.layout>aside nav.side a:hover .icon{color:var(--pico-primary)}
			.layout>aside form{margin:1.2rem .4rem 0;padding-top:1rem;border-top:1px solid var(--pico-muted-border-color);font-size:.85rem}
			.layout>aside form button{padding:.3rem .8rem;width:auto;display:inline-flex;align-items:center;gap:.4rem;margin-top:.4rem}
			#menu-toggle,label.menu-button{display:none}
			.content{min-width:0}
			.topbar{display:flex;gap:.5rem;flex-wrap:wrap;align-items:center;padding:.6rem 1.5rem;border-bottom:1px solid var(--pico-muted-border-color);font-size:.85rem;background:var(--vh-surface)}
			.topbar>span,.topbar>a{display:inline-flex;align-items:center;padding:.2rem .7rem;border-radius:999px;border:1px solid var(--pico-muted-border-color);background:var(--pico-background-color);text-decoration:none}
			.topbar .warnings{margin-left:auto;color:inherit}
			.content>main{padding:1.5rem 2rem;max-width:48rem}
			body.wide .content>main{max-width:90rem}
			@media (max-width:768px){
			.layout{grid-template-columns:1fr}
			.layout>aside{border-right:none;border-bottom:1px solid var(--pico-muted-border-color);display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;padding:.6rem 1rem}
			.layout>aside .brand{margin:0}
			label.menu-button{display:inline-flex;align-items:center;gap:.4rem;cursor:pointer;margin:0;padding:.35rem .8rem;font-size:.9rem}
			.layout>aside nav.side,.layout>aside form{display:none;flex-basis:100%}
			#menu-toggle:checked~nav.side,#menu-toggle:checked~form{display:block}
			.layout>aside nav.side{margin-top:.6rem}
			.content>main{padding:1rem}
			.topbar{padding:.5rem 1rem}
			.topbar .warnings{margin-left:0}}
			.tiles{display:grid;grid-template-columns:repeat(auto-fit,minmax(14rem,1fr));gap:1rem;margin-bottom:1rem}
			.tiles>article{margin:0;padding:1.1rem 1.2rem;border-radius:1rem;box-shadow:var(--vh-shadow);border:1px solid var(--pico-muted-border-color);transition:transform .15s ease,box-shadow .15s ease}
			.tiles>article:hover{transform:translateY(-2px);box-shadow:var(--vh-shadow-hover)}
			.tiles h3{font-size:.8rem;font-weight:600;text-transform:uppercase;letter-spacing:.06em;color:var(--pico-muted-color);margin-bottom:.5rem;display:flex;align-items:center;justify-content:space-between;gap:.5rem}
			.tiles h3 .icon{width:1.1rem;height:1.1rem;padding:.4rem;box-sizing:content-box;border-radius:.6rem;color:var(--pico-primary);background:var(--vh-tint)}
			.tiles .big{font-size:2rem;font-weight:700;line-height:1.15;letter-spacing:-.02em;display:block;margin-bottom:.2rem;font-variant-numeric:tabular-nums}
			.tiles .big .dot{width:.7rem;height:.7rem;vertical-align:.2em}
			.tiles .big .lbl{font-size:.8rem;font-weight:600;letter-spacing:0;color:var(--pico-muted-color);margin-right:.2rem}
			.tiles .astro{margin-top:.45rem}.tiles .astro small{display:block}
			.tiles svg.chart{display:block;width:100%;height:4.5rem;margin-top:.75rem;overflow:visible}
			:root{--vh-s2:#d9622b;--vh-s3:#6b4fc8;--vh-s4:#b8860b}
			@media (prefers-color-scheme:dark){:root{--vh-s2:#d95926;--vh-s3:#9085e9;--vh-s4:#c98500}}
			.s2{--c:var(--vh-s2)}.s3{--c:var(--vh-s3)}.s4{--c:var(--vh-s4)}
			.tiles>article.group{grid-column:span 2}
			.tiles .trend{display:grid;grid-template-columns:auto 1fr auto;column-gap:.5rem;align-items:baseline;margin-top:.5rem}
			.tiles .trend .key{width:.7rem;height:.7rem;border-radius:.2rem;background:var(--c,var(--pico-primary))}
			.tiles .trend .name{grid-column:2}.tiles .trend.solo .name{grid-column:1/3}.tiles .trend.solo small{grid-column:1/-1}
			.tiles .trend .value{font-size:1.35rem;font-weight:700;line-height:1.2;font-variant-numeric:tabular-nums;white-space:nowrap}
			.tiles .trend small{grid-column:2/-1}
			.tiles .legend{display:grid;grid-template-columns:repeat(auto-fit,minmax(8rem,1fr));gap:0 .75rem}
			.tiles .legend .trend{grid-template-columns:auto 1fr;align-content:start}.tiles .legend .value{grid-column:2;white-space:normal}
			.tiles .plot{position:relative;margin-bottom:1rem}.tiles .plot:last-child{margin-bottom:0}
			.tiles .plot.with-now{padding-top:1.1rem}
			.tiles .plot>.now{position:absolute;top:0;transform:translateX(-50%);font-size:.7rem;line-height:1.1rem;color:var(--pico-muted-color)}
			.tiles .plot.with-now svg.chart{margin-top:.5rem}
			svg.chart .now{stroke:var(--pico-muted-color);stroke-width:1;vector-effect:non-scaling-stroke}
			svg.chart .line{fill:none;stroke:var(--c,var(--pico-primary));stroke-width:2.25;vector-effect:non-scaling-stroke;stroke-linejoin:round;stroke-linecap:round}
			svg.chart .band{fill:var(--c,var(--pico-primary));opacity:.16}
			svg.chart .bar{fill:var(--c,var(--pico-primary));opacity:.85}
			svg.chart .base{stroke:var(--pico-muted-border-color);stroke-width:1;vector-effect:non-scaling-stroke}
			svg.chart .day{stroke:var(--pico-muted-border-color);stroke-width:1;stroke-dasharray:2 3;vector-effect:non-scaling-stroke}
			button,[role=button],input,select,textarea{transition:background-color .15s,border-color .15s,box-shadow .15s}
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
			@media (max-width:768px){.cal{grid-template-columns:2.4rem repeat(3,minmax(0,1fr));column-gap:.2rem;font-size:.8rem}.cal-legend{margin-left:0}}
			@media (max-width:576px){
			.tiles{grid-template-columns:repeat(2,minmax(0,1fr));gap:.6rem}
			.tiles>article{padding:.8rem .85rem;border-radius:.85rem}
			.tiles h3{font-size:.68rem;letter-spacing:.04em}
			.tiles h3 .icon{width:.95rem;height:.95rem;padding:.3rem}
			.tiles .big{font-size:1.45rem}
			.tiles small{font-size:.75rem;line-height:1.3;display:block}
			.tiles svg.chart{height:3.25rem}}
			@media (prefers-reduced-motion:reduce){*{transition:none!important}.tiles>article:hover{transform:none}}""";

	/** The pages of the admin menu, in this order. */
	private static final List<String[]> MENU = List.of(new String[] { "/", "Overview", "layout-dashboard" },
			new String[] { "/admin", "Start", "house" }, new String[] { "/variables", "Variables", "sliders-horizontal" },
			new String[] { "/calendar", "Calendar", "calendar-days" },
			new String[] { "/calendar-feeds", "Calendar feeds", "rss" }, new String[] { "/weather", "Weather", "cloud-sun" },
			new String[] { "/trends", "Trends", "chart-line" }, new String[] { "/triggers", "Triggers", "clock" },
			new String[] { "/presence", "Presence", "user-round" },
			new String[] { "/cameras", "Cameras", "cctv" }, new String[] { "/radio", "Radio", "radio" },
			new String[] { "/news", "News", "newspaper" },
			new String[] { "/settings", "Settings", "settings" },
			new String[] { "/changes", "Event log", "scroll-text" }, new String[] { "/help", "Help", "circle-help" });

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
				.append(Icons.svg(item[2]))
				.append(item[1])
				.append("</a></li>");
		}
		return """
				<div class="layout">
				<aside>
				<span class="brand">%s Virtual Housekeeper</span>
				<input type="checkbox" id="menu-toggle"><label for="menu-toggle" class="menu-button secondary outline" role="button">%sMenu</label>
				<nav class="side"><ul>%s</ul></nav>
				<form method="post" action="/logout">
				<p class="muted">Logged in as %s<br><button type="submit" class="secondary outline">%sLog out</button></p>
				</form>
				</aside>
				<div class="content">
				%s
				<main>
				%s
				</main>
				</div>
				</div>""".formatted(Icons.svg("house"), Icons.svg("menu"), menu, escape(user), Icons.svg("log-out"), topBar(),
				rest);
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

	/** Head of a tile: title and an icon from {@link Icons}. */
	static String tileHead(String title, String icon) {
		return "<h3><span>" + escape(title) + "</span>" + Icons.svg(icon) + "</h3>";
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
