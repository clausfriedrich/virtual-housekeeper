# virtual-housekeeper

A virtual housekeeper: an MCP server for Claude.

The server infrastructure (transports, bearer token, health check, container image, build
pipeline) follows [ccu-historian-mcp](https://github.com/clausfriedrich/ccu-historian-mcp).
The user guide is in [docs/en](docs/en/index.md) and in the admin interface under `/help`.

## Tools

| Tool | Purpose |
|---|---|
| `get_version` | Name and version of the running server, plus the Java version |
| `list_variables` | All variables with type, value, last change and whether the AI may set them; secret values masked |
| `get_variable` | One variable, same fields |
| `set_variable` | Sets a value; only for variables with "AI may set", recorded in the event log |
| `start_presence_simulation` | Sets `presence.simulation` to true; running simulation windows switch on at once |
| `stop_presence_simulation` | Sets `presence.simulation` to false; running simulation windows get their end value at once |
| `get_presence_simulation_status` | Whether the simulation runs, today's planned switching times, the last actions, triggers that could not be planned |
| `list_triggers` | All triggers with weekdays, target variable, start, end and pauses |
| `list_calendar_entries` | The calendar entries from a week ago to four weeks ahead with what each means, the calendar triggers, day status names and warnings |
| `create_calendar_entry`, `update_calendar_entry`, `delete_calendar_entry` | Change the calendar; the tool writes the title and marks the entry as planned by the AI. Need "The AI may write to the calendar" |
| `list_extra_calendar_entries` | Entries of the further calendars (`CALENDAR_EXTRA_*`) for the days asked for, from four weeks ago to four weeks ahead; they switch nothing |
| `create_extra_calendar_entry`, `update_extra_calendar_entry` | Create or change entries in further calendars that may be written; a change keeps place, alarms and attendees. Only offered if such a calendar is configured |
| `delete_extra_calendar_entry` | Delete entries in further calendars that may be deleted in. Only offered if such a calendar is configured |
| `list_calendar_feed_entries` | Entries of the calendars read from an address (ICS) that the admin released to the AI, from 31 days ago to 366 days ahead; never the address |
| `list_mails` | Mails of the inbox in a period (optionally only unread), newest first, with text and the list of attachments; changes nothing in the mailbox. Only with `MAIL_IMAP_HOST` |
| `get_mail_attachments` | The attachments of one mail, limited in number and size |
| `list_birthdays_and_anniversaries` | Birthdays and anniversaries of the contacts for a period of up to 12 months: name, day, label, and year and age if known; nothing else of the contacts. Only with `CONTACTS_DATES=true` |
| `get_climate_status` | The air conditioners as Sensibo reports them: on or off, mode, target temperature, room temperature and humidity; switches nothing. Only with `SENSIBO_API_KEY` |
| `list_speakers`, `list_radio_stations` | The Sonos speakers with state, volume, group and what plays; the radio stations and the limits |
| `start_radio`, `stop_radio` | Plays a station on a speaker for some minutes, or stops what the housekeeper plays. Only on speakers released for the AI, within quiet hours, highest volume and longest time |
| `search_news` | News items from the archive, newest first, without the article text; filters: period, source, section, top news, words (full-text search), number of items |
| `get_news_article` | One news item with the text of the article and the status of the text |
| `list_news_feeds` | The configured feeds with last successful fetch, last error and number of stored items; article texts per source, size of the database, last cleanup |
| `get_logs` | Last lines of the operations log, the event log (per day), the raw camera log or the values measured in the camera pictures, filtered by level or text; needs its own switch |

All tools except `get_version` answer with an error until MCP access is switched on in the admin
interface (Settings); it is off by default. Starting and stopping the simulation sets the variable
`presence.simulation` as the AI, so it also needs "AI may set" on that variable. Neither switch can
be changed over MCP. `get_logs` also needs "The AI may read the log files over MCP"
(Settings, off by default). Triggers are edited only in the admin interface for now.

New tools get their own class in the package `tools` and are registered in
`VirtualHousekeeperServer.configure`. Errors are returned as tool results with `isError`,
so that Claude sees the message.

Transports: STDIO (default, for Claude Desktop) and Streamable HTTP with a bearer token
(for running in a container, e.g. for Claude Code in the home network).
Protocol: the older generation of the MCP Java SDK 2.2.0 ("legacy", specification 2024-11-05 to 2025-11-25).

## Requirements

- Java 25 (JDK), Maven 3.9 or newer

## Build

```powershell
mvn clean verify
```

Result: `target/virtual-housekeeper-<version>-all.jar`, a JAR with all dependencies.

### Testing the access to a real CCU

`CcuJsonRpcAccessTest` talks to a real CCU over the JSON-RPC interface of the WebUI
(`/api/homematic.cgi`). It runs only when `CCU_URL` is set, so it is skipped in CI and in a normal build.

| Variable | Meaning |
|---|---|
| `CCU_URL` | Address of the CCU, e.g. `http://ccu.local` |
| `CCU_USER`, `CCU_PASSWORD` | CCU user of the housekeeper |
| `CCU_TEST_SYSVAR` | Optional: name of a system variable to read |
| `CCU_TEST_WRITE` | Optional: `true` flips that variable (type logic only) and sets it back |

```powershell
$env:CCU_URL = "http://ccu.local"; $env:CCU_USER = "housekeeper"; $env:CCU_PASSWORD = "..."
$env:CCU_TEST_SYSVAR = "VH_Test"
mvn test -Dtest=CcuJsonRpcAccessTest
```

The test logs in, checks that the CCU offers the methods the housekeeper needs, lists all system
variables, reads the test variable and always logs out again. Without HTTPS the password travels
unencrypted through the home network.

`CcuXmlRpcEventTest` tests the event registration ("push") over XML-RPC. It starts a callback
server on this computer, registers it with `init` at each interface, prints the events that arrive
and deregisters again. It runs only when `CCU_XMLRPC_HOST` is set.

| Variable | Meaning |
|---|---|
| `CCU_XMLRPC_HOST` | Host name or IP of the CCU itself; the XML-RPC ports do not go through a web proxy |
| `CCU_USER`, `CCU_PASSWORD` | CCU user, sent as HTTP Basic authentication when authentication is on |
| `CCU_CALLBACK_HOST` | IP of this computer as the CCU reaches it |
| `CCU_CALLBACK_PORT` | Optional, port of the callback server, default `8767` |
| `CCU_EVENT_SECONDS` | Optional, how long to wait for events, default `60` |
| `CCU_INTERFACES` | Optional, default `BidCos-RF:2001,HmIP-RF:2010` |

The CCU must reach the callback port (local firewall), and the CCU firewall must allow this
computer to use the XML-RPC API.

## Configuration

Environment variables only, so that no addresses or keys end up in the repository:

| Variable | Required | Meaning |
|---|---|---|
| `MCP_TRANSPORT` | no | `stdio` (default) or `http` |
| `MCP_PORT` | no | HTTP port, default `8766` |
| `MCP_BIND_ADDRESS` | no | Address the HTTP server listens on, default `0.0.0.0` (all interfaces) |
| `MCP_AUTH_TOKEN` | for `http` | Bearer token clients must send; at least 32 characters |
| `MCP_LOCKOUT_FAILURES` | no | Wrong tokens after which an address is locked out of the MCP endpoint, default `10` |
| `MCP_LOCKOUT_WINDOW_MINUTES` | no | Within this many minutes, default `10` |
| `MCP_LOCKOUT_MINUTES` | no | How long the address stays locked, default `30` |
| `ADMIN_PASSWORD` | for the admin interface | Login password; at least 12 characters. Without it the admin interface does not start |
| `ADMIN_USER` | no | Login user name, default `admin` |
| `ADMIN_HTTP_PORT` | no | HTTP port of the admin interface (redirects only), default `8080` |
| `ADMIN_HTTPS_PORT` | no | HTTPS port of the admin interface, default `8443` |
| `ADMIN_PUBLIC_HTTPS_PORT` | no | HTTPS port the browser uses, for the redirect; default `ADMIN_HTTPS_PORT` (image: `443`) |
| `ADMIN_BIND_ADDRESS` | no | Address the admin interface listens on, default `0.0.0.0` |
| `DATA_DIR` | no | Directory for persistent data (configuration, values, TLS certificate, log files in `logs/`), default `data` (image: `/data`) |
| `CCU_URL` | no | Address of the CCU WebUI, e.g. `https://ccu.example`. Without it the housekeeper does not talk to the CCU |
| `CCU_USER`, `CCU_PASSWORD` | when the CCU requires authentication | CCU user of the housekeeper; level "user" is enough |
| `HISTORIAN_MCP_URL` | no | Address of the MCP endpoint of the CCU-Historian, e.g. `https://historian.example/mcp`. Needed for trigger conditions on historian values; without it they count as fulfilled |
| `HISTORIAN_MCP_TOKEN` | if the CCU-Historian requires it | Bearer token for `HISTORIAN_MCP_URL` |
| `CALENDAR_USER` | for the calendar | Apple ID (or CalDAV user) of the calendar that controls the housekeeper. Without it the calendar is off |
| `CALENDAR_PASSWORD` | with `CALENDAR_USER` | For iCloud an app-specific password (appleid.apple.com), not the Apple ID password |
| `CALENDAR_NAME` | with `CALENDAR_USER` | Display name of the calendar, e.g. `Family` |
| `CALENDAR_URL` | no | CalDAV server, default `https://caldav.icloud.com` |
| `CALENDAR_EXTRA_READ` | no | Further calendars of the same account the AI may only read, names separated by commas, e.g. `Arbeit, Feiertage`. They switch nothing |
| `CALENDAR_EXTRA_WRITE` | no | Further calendars the AI may read and write (create and change entries), but not delete in |
| `CALENDAR_EXTRA_DELETE` | no | Further calendars the AI may read, write and delete in |
| `CONTACTS_DATES` | no | `true` lets the AI read birthdays and anniversaries of the contacts (CardDAV, login of `CALENDAR_USER`). Off by default |
| `CONTACTS_URL` | no | CardDAV server, default `https://contacts.icloud.com` |
| `MAIL_IMAP_HOST` | for mail | IMAP server, e.g. `imap.web.de`. Without it mail is off. The inbox is only read, never changed |
| `MAIL_IMAP_PORT` | no | IMAP port with TLS, default `993` |
| `MAIL_USER`, `MAIL_PASSWORD` | with `MAIL_IMAP_HOST` | Login of the mailbox |
| `MAIL_MAX_MESSAGES` | no | Most mails per request, default `100` |
| `MAIL_MAX_ATTACHMENTS` | no | Most attachments per mail handed out at once, default `5` |
| `MAIL_MAX_ATTACHMENT_MB` | no | Largest attachment handed out in MB, default `5` |
| `PUSHOVER_TOKEN`, `PUSHOVER_USER` | for messages to the phone | API token of the Pushover application and user key. Both or neither; without them no messages are sent. See [docs/en/phone-messages.md](docs/en/phone-messages.md) |
| `OMADA_URL` | no | Address of the Omada controller for the presence detection, e.g. `https://omada.example`. Without it no phones are looked for. See [docs/en/presence.md](docs/en/presence.md) |
| `OMADA_ID`, `OMADA_CLIENT_ID`, `OMADA_CLIENT_SECRET` | with `OMADA_URL` | Omada ID and an Open API application in mode "Client" (German interface: "Endgerät") with view rights |
| `OMADA_SITE` | if there are several sites | Name of the site |
| `SENSIBO_API_KEY` | no | API key of the Sensibo account, to show the air conditioners and switch them with triggers. The key gives full control of the account. Without it they are not read. See [docs/en/climate.md](docs/en/climate.md) |
| `LOCATION_LATITUDE`, `LOCATION_LONGITUDE` | no | Location in degrees (north and east positive, decimal point) for the own sunrise and sunset calculation, the fallback for the astro data points of the CCU-Historian. Both or neither. Needed for triggers at sunrise or sunset; without it they are reported as "cannot be planned" |
| `TZ` | no | Time zone of the triggers, the pages and the log files, e.g. `Europe/Berlin`. The setting on the admin page Settings takes precedence; without both, `Europe/Berlin` |
| `LOG_LEVEL` | no | Level of the operations log: `TRACE`, `DEBUG`, `INFO` (default), `WARN`, `ERROR` or `OFF`. The event log is always written. Jetty (the web server) logs at most `INFO`, so that tokens and camera keys never reach the log |
| `REOLINK_USER`, `REOLINK_PASSWORD` | for the camera pictures | Login that exists at every Reolink camera. Both or neither; without them no pictures are fetched. See [docs/en/cameras.md](docs/en/cameras.md#covered-cameras) |
| `REOLINK_WEBHOOK_PORT` | for the camera webhook | Plain HTTP port of the webhook endpoint for camera events (Compose: `8768`). Without it the endpoint does not start |
| `REOLINK_WEBHOOK_BIND_ADDRESS` | no | Address the webhook endpoint listens on, default `0.0.0.0` |

## Admin interface

A web interface with an overview readable without login and an admin area for configuring the
housekeeper, separate from the MCP endpoint. It starts when `ADMIN_PASSWORD` is set, independent
of `MCP_TRANSPORT`. The pages are in English for now; localisation follows later.
They use [Pico CSS](https://picocss.com) (MIT licence), shipped in the JAR under `/assets/` (no CDN,
so the pages work without internet access), light or dark following the device. Admin pages have a
sidebar with the menu (a **Menu** button on phones, still without scripts) and a bar on top with
the connections to the CCU, the CCU-Historian and Open-Meteo (green ok, yellow warning, red down,
grey not configured) and the number of open warnings.

**Home network only.** The overview at `/` has no login. Never route the HTTPS port through the
Cloudflare Tunnel or any other way to the internet (see
[Docker Compose](#running-with-docker-compose-behind-a-cloudflare-tunnel)).

| Port | Purpose |
|---|---|
| `ADMIN_HTTPS_PORT` (8443) | HTTPS: overview `/`, `/status`, `/help` and `/assets/` (no login), `/login`, admin start page `/admin`, `/variables`, `/calendar`, `/calendar-feeds`, `/weather`, `/triggers`, `/presence`, `/cameras`, `/settings`, `/changes`, `/logout` |
| `ADMIN_HTTP_PORT` (8080) | HTTP: only redirects to `https://<host>:<ADMIN_PUBLIC_HTTPS_PORT>/`, so the password never travels unencrypted |

- **Overview** (`/`, no login): tiles for presence (`presence.home` if such a variable exists,
  and today's day status from the calendar, shown side by side), the simulation, the weather
  forecast of today and the weather station; for logged-in users the triggers marked "Can be
  switched on the overview" with a button to set them active or inactive (only while "Trigger
  switches on the overview" is on in the settings, POST `/overview/trigger`); below them today's upcoming switching times of public
  variables and the warnings (parts of `/status` that are not ok, CCU warnings). Then the public variables, one table per group, with value, unit,
  state towards the CCU ("in sync", "not in sync", "error") and description. On top: "The CCU is
  not reachable" and the newest 10 CCU warnings about public variables. Admin and secret
  variables, error details and the version are not shown. The page reloads every 10 seconds and
  has a "Sign in" link to the admin login; after login it links to the admin start page. At the
  bottom the section "System" shows the checks of [`/status`](#status-for-monitoring-uptime-kuma).
- **Start page** (`/admin`): version, number of variables, MCP access, CCU connection and the
  newest CCU warnings about all variables. Login leads here, logout back to the overview.
- **Variables** (`/variables`): one row per variable with type, current value and what the admin
  decides: "AI may set", "Send to CCU" with the name of the CCU system variable (empty = the key),
  fallback time and value, and the expiry time of pending changes (empty = global default).
  Secret and read-only variables cannot be released to the AI. Fallback time and value are
  stored but not used yet (see [CCU](#ccu)).
  Below the table, **own variables** are created (key, group, type, visibility, description),
  e.g. as targets of triggers, and deleted again. The CCU system variable is chosen from the list
  the CCU reports (types logic and number), in the table and for a new variable; there it also
  switches on "Send to CCU" and sets the type. Until the CCU was read once, the name is typed.
- **Triggers** (`/triggers`): the triggers by group and name, today's planned switching times and the last actions,
  plus the form to create a trigger; **Edit** opens the form to change or delete a trigger right
  below it in the list (see [Triggers](#triggers-and-presence-simulation)).
- **Presence** (`/presence`): whether anybody is at home and why, the watched phones, the motion
  sensors and outer doors from the CCU-Historian, the times and the automatic simulation (see [Presence detection](#presence-detection)).
- **Settings** (`/settings`): "The AI may use the variable tools over MCP" and "The AI may change
  the configuration over MCP", both off by default. No tool changes the configuration yet.
  "The AI may read the log files over MCP" (off by default) allows the tool `get_logs`.
  Below that the **time zone** (see [Logging](#logging)); a change takes effect after a restart.
- **Event log** (`/changes`): the event log of one day, chosen with a date field and filtered by
  group, newest first in pages of 200. Earlier days can be shown as long as their file exists.
  Lines with an unknown format version or broken JSON are skipped and counted.
- **Help** (`/help`, no login, last menu entry): the user guide from `docs/en/` (Markdown,
  shipped in the JAR). A German version can later go to `docs/de/`.
- **Login:** user name and password from `ADMIN_USER`/`ADMIN_PASSWORD`, independent of the MCP
  token. A failed attempt is answered after one second. After 10 failed logins within 10 minutes
  the address is locked for 30 minutes: the login page answers 429 and checks no password, even
  the right one. The locks are kept in memory (a restart lifts them). Each failed login
  (`admin_login_failed`) and each lock (`admin_login_locked`) appears in the event log (group
  admin) with the address. Sessions end after 30 minutes without activity or on logout.
- **Session cookie:** `HttpOnly`, `Secure` and `SameSite=Strict`, so other web pages cannot send
  forms with it. The pages contain no scripts and may not be shown in frames.
- **Certificate:** an own certificate in `<DATA_DIR>/tls/cert.pem` (certificate chain, PEM) and
  `<DATA_DIR>/tls/key.pem` (unencrypted private key, PKCS#8, `BEGIN PRIVATE KEY`) takes precedence.
  Otherwise a self-signed certificate is created on the first start
  (`self-signed-cert.pem`/`self-signed-key.pem`, EC P-256, valid 10 years) and reused, so that the
  browser exception you confirm once stays valid. A key in the older format (`BEGIN RSA PRIVATE KEY`,
  `BEGIN EC PRIVATE KEY`) can be converted with
  `openssl pkcs8 -topk8 -nocrypt -in old-key.pem -out key.pem`.

## Status for monitoring (Uptime Kuma)

`GET /status` on the HTTPS port of the admin interface (8443, no login, home network only) tells
monitoring tools such as [Uptime Kuma](https://github.com/louislam/uptime-kuma) whether the parts
of the housekeeper work. `/health` stays as it is: it only says that the MCP server answers, because
it is reachable through the tunnel and must reveal nothing.

The answer is JSON. HTTP 200 unless the overall state is `down`, then HTTP 503, so that a plain
HTTP monitor also notices an outage:

```json
{
  "status": "ok",
  "version": "0.5.0",
  "startedAt": "2026-12-12T08:00:00+01:00",
  "time": "2026-12-12T11:49:05+01:00",
  "checks": {
    "scheduler":     { "status": "ok", "message": "running", "lastTick": "2026-12-12T11:49:00+01:00" },
    "ccu":           { "status": "ok", "message": "reachable", "enabled": true, "reachable": true,
                       "lastContact": "2026-12-12T11:48:58+01:00", "recentWarnings": 0,
                       "variablesInError": 0 },
    "webhook":       { "status": "ok", "message": "running", "enabled": true, "running": true,
                       "lastRequest": "2026-12-12T10:12:03+01:00" },
    "dataDirectory": { "status": "ok", "message": "writable", "writable": true, "freeMegabytes": 51200 }
  }
}
```

Each check is `ok`, `warn` or `down`; `status` is the worst of them. No variable values, addresses
or camera names are shown. The overview at `/` shows the same checks in a section "System" at the
bottom.

| Check | `warn` | `down` |
|---|---|---|
| `scheduler` | – | no tick for more than 60 s (the scheduler ticks every 10 s) |
| `ccu` | not reachable for more than 5 minutes, a variable sent to the CCU in state "error", or a CCU warning in the last 15 minutes | – |
| `webhook` | – | the webhook server does not run |
| `presence` | Omada controller or CCU-Historian not readable, or `presence.home` missing (only if the detection is used) | – |
| `sensibo` | Sensibo not readable, or a device offline (only with `SENSIBO_API_KEY`) | – |
| `calendarFeeds` | a calendar feed not readable for more than 24 hours (without its name) | – |
| `cameraWatch` | a watched camera is gone (only their number), or the Omada controller is not readable for them | – |
| `cameraPictures` | a camera is probably covered or gives no picture (only their number) | – |
| `dataDirectory` | less than 500 MB free | a test file cannot be written (tested at most every 30 s) |

Without `CCU_URL` or `REOLINK_WEBHOOK_PORT` the check says `ok` with `"enabled": false`.

**Uptime Kuma:** monitor type "HTTP(s) - Json Query", URL `https://<host>:<port>/status`, JSON
query `status`, expected value `ok`. Switch on the option to ignore TLS errors if the admin interface uses the
self-signed certificate. A monitor per part is possible with the query `checks.ccu.status` and so on.
Uptime Kuma only knows up and down: with expected value `ok` a `warn` counts as down; to be told
only about `down`, use the monitor type "HTTP(s)" instead, which goes by the HTTP status code.

## CCU

With `CCU_URL` set, every variable with "Send to CCU" is kept in step with a system variable in
the CCU over the JSON-RPC interface of the WebUI (`/api/homematic.cgi`). The housekeeper never
creates system variables: create them in the CCU first.

- **Types:** boolean variables need a system variable of type logic, number variables one of type
  number. Strings cannot be written: the JSON-RPC interface has no method for that.
- **Writing:** a change by the admin, the AI or the housekeeper is written at once and read back.
- **Reading:** every 10 seconds all system variables are read. The CCU leads: a different value
  there is taken over with the source `CCU`. After a restart the values come from the CCU.
- **CCU not reachable:** changes stay allowed; the last value per variable is written once the
  CCU is back ("written late"), even if the CCU value changed meanwhile. Changes older than the
  expiry time (per variable, default 15 minutes) are dropped. Both are logged as warnings.
- A missing system variable or a wrong type is logged as an error; the variable is then not synchronised.
- **State:** the variables page shows per variable "synchronized", "not synchronized" or the
  error; the start page shows whether the CCU is connected and the newest warnings.
  `list_variables` and `get_variable` carry the state as `ccu`, and `set_variable` answers with
  `warnings` when the CCU cannot be reached or the variable is in error.

While a trigger is switched on, it writes its value again every 10 minutes, so that a fallback time in
the CCU does not end it early.

Not yet: device values pushed by the CCU over XML-RPC.

## Camera webhook

The Reolink cameras report detections with an HTTP POST to `POST /hooks/reolink/<camera>?key=<key>`
on `REOLINK_WEBHOOK_PORT`. The camera is identified by the path, not by the body. Camera names
consist of `a-z`, `0-9` and `-`; other paths are answered with 404.

Every camera has its own key, which it must send as query parameter `key` (the cameras cannot send
a header of their own). The housekeeper creates a random key of 16 characters (`A-Z`, `a-z`, `0-9`)
for every camera on the Cameras page; there it can be shown, replaced by a new one ("New key") or
set by hand (12 to 64 of these characters). A change takes effect at once: the old key is rejected
from then on. A request of an unknown camera or with a missing or wrong key gets 403, is logged as a
warning (without the key) and neither written to the raw log nor handed on. Cameras from an older
`cameras.json` get a key at the first start.

Every accepted request is answered with 200 at once, also when the body is not valid JSON. The body is read
as JSON whatever the `Content-Type` (the cameras send JSON with `application/x-www-form-urlencoded`).

### Variables from camera events

The admin page **Cameras** (`/cameras`) holds everything, stored in `DATA_DIR/cameras.json`:

- **Cameras:** the names used in the path, e.g. `keller`, `terrasse`, `einfahrt`. Events from other
  names are logged as a warning and ignored.
- **Camera types:** `alarm.type` → category `PERSON`, `FAHRZEUG`, `TIER` or `SONSTIGES`. Preset:
  `PEOPLE` → PERSON, `VEHICLE` → FAHRZEUG (seen at the cameras), `MD` (motion) and `TEST` →
  SONSTIGES. A row with an empty type catches every type not listed. Without it, types not in the
  table (e.g. the still unknown animal type) count as SONSTIGES and are logged with their type, so
  the table can be completed from the log. Delete the `MD` row to let motion fall under the
  catch-all row.
- **Assignments:** a camera and a category (PERSON, FAHRZEUG or TIER) set a writable boolean
  variable, with a hold time (default 60 s). On an event the variable becomes true; after the hold
  time without a further event of the same camera and category it falls back to false. Every event
  starts the hold time again. Several assignments and triggers may share one variable; it falls back
  when none of them holds it (shared hold rule, see Triggers). `presence.simulation` cannot be
  assigned. Optionally a number variable counts: it goes up by one every time the variable
  turns true (per visit, not per message) and is never reset; the CCU-Historian evaluates it like a
  meter reading. The cameras send no end message and repeat about every 20–40 s while a detection
  lasts, so the hold time must be longer than that.
- A camera and category may have **several assignments**, one per variable, each with its own hold
  time, switch time and counter; they do not affect each other. Saving the same camera, category and
  variable again replaces the assignment. Files from older versions stay valid; versions before
  0.20.0 do not start with a `cameras.json` that holds several assignments of one camera and category.
- The hold time should be longer than the CCU-Historian's cycle for system variables
  (`devices.device1.sysVarDataCycle`, default 30 s), otherwise short pulses are missing in the
  history; the page warns below 60 s.

To reach the CCU, create the variable on the Variables page with "Send to CCU" and the system
variable (type logic) in the CCU; the housekeeper creates neither. The CCU sync writes only on a
change of state, on its own thread: CCU errors are logged and never hold up the webhook. At every
start all assigned variables are set to false and written to the CCU again, so that no variable
hangs after a crash or a backup. Camera events are not stored; the page shows the last 20 since the
start.

### Monitoring

`CameraWatch` asks every watched camera once a minute over TCP; a refused connection counts as an
answer. Only this decides. The client list of the Omada controller (same access as the presence
detection, an `OmadaClient` of its own) only adds "in Omada getrennt / noch verbunden" to the message.
After the waiting time (3 minutes by default) one Pushover message and an event
(`camera`/`offline`, `camera`/`online`) are written and the optional variable becomes true. Settings
are in `DATA_DIR/camera-watch.json`, reported outages in `camera-watch-state.json`, so that a restart
reports nothing twice. Usage: [docs/en/cameras.md](docs/en/cameras.md#monitoring).

### Covered cameras

`CameraPictures` fetches a small still picture of each chosen camera once a minute (`ReolinkPictures`: `Login`,
`Snap`, `Logout` of the camera's HTTP API, first lens) and `PictureMeasure` counts the fields without structure. The
values go to the log `pictures`, the pictures are never stored. Only with a limit for day or night a camera can count
as covered, after 3 minutes; then one Pushover message with the current picture and an event are written and the
optional variable becomes true. An optional number variable gets the empty share of every picture (source `MEASUREMENT`:
no event, only DEBUG in the operations log), so that the CCU-Historian can record it. No picture never means covered and
leaves the variables as they are. Over HTTPS exactly the certificate stored at setup is accepted. Settings are in
`DATA_DIR/camera-pictures.json`, reported cameras in `camera-pictures-state.json`. The API was written after the source
of [reolink_aio](https://github.com/starkillerOG/reolink_aio) and tested against a fake camera only.
Usage: [docs/en/cameras.md](docs/en/cameras.md#covered-cameras).

### Raw log

Switch on the Cameras page, on by default. Every accepted request is written unchanged to its own
log file, except the key, which the query shows as `key=***`:

- File: `DATA_DIR/logs/reolink-raw.0.log` (image: `/data/logs/`). At 10 MB a new file starts; the
  older ones move to `.1.log` ... `.4.log`, five files in all. After a restart the log is continued.
- One JSON object per line: `receivedAt` (local time of the container with offset, see `TZ`),
  `camera`, `remoteAddress`, `method`, `path`, `query` (if present), `headers` (list of
  `[name, value]`), `bodyBytes`, `truncated`, `bodyIsJson` and `body` as text (or `bodyBase64` if the
  body is not UTF-8). Bodies over 1 MB are cut off.
- **Home network only.** The endpoint has no login apart from the key and uses plain HTTP. It runs on its own port so
  that the Cloudflare Tunnel, which forwards only the MCP port, never serves it. Do not
  add port 8768 to the tunnel or to a reverse proxy.

Test from another computer in the home network (replace `fca032` with the host name or IP of the
Docker host):

```bash
curl -i -X POST "http://fca032:8768/hooks/reolink/einfahrt?key=<key from the Cameras page>" \
  -H "Content-Type: application/json" \
  -d '{"alarm":{"alarmTime":"2026-12-12 06:30:00","channel":0,"channelName":"Einfahrt","device":"Reolink","deviceModel":"RLC-810A","message":"","name":"Einfahrt","time":"2026-12-12 06:30:00","type":"PEOPLE"},"secret":"","type":"alarm"}'
```

The answer is `200` with the text `ok`; the request then appears in the log:

```bash
docker compose exec virtual-housekeeper tail -n 5 /data/logs/reolink-raw.0.log
```

## Variables and data files

Everything the housekeeper knows is a variable in a central registry. The admin interface and the
MCP tools are generated from it, so a new variable needs no new pages or tools. What a variable is
(key, group, type, unit, writable, visibility: public, admin or secret) is fixed in code in
`variables/Variables.java`; the only built-in variable so far is `presence.simulation`. The admin
can add own variables in the admin interface. What the admin decides is stored separately. Files in
`DATA_DIR`:

| File | Content |
|---|---|
| `weather.json` | Settings of the rain logic |
| `config.json` | Global settings, the settings per variable and the own variables (written by the admin interface) |
| `triggers.json` | The triggers |
| `calendar-feeds.json`, `calendar-feeds-state.json` | The calendar feeds with their addresses; the last day of each reminder |
| `values.json` | Current values with time and source of the last change |
| `logs/` | Log files, see [Logging](#logging) |

- Files are written to a temporary file first and then moved into place, so a crash never leaves
  half a file.
- If `config.json`, `values.json` or `triggers.json` cannot be read (e.g. after a manual edit), the server does not
  start and leaves the file untouched; the log names the problem.
- Settings of variables that no longer exist in code are kept. A stored value or setting that no
  longer fits a changed definition is ignored with a warning.
- Up to version 0.3 value changes went to `changes.jsonl`. It is no longer written or read; the
  event log took its place. An existing file stays where it is and can be deleted.

## Presence detection

Sets `presence.home` from two sources, asked once a minute (`/presence`, settings in
`DATA_DIR/presence.json`, state in `DATA_DIR/presence-state.json`): phones in the WLAN over the Open API of
the Omada controller (paths of its "Online API Document", version 6.2.14, read only), and motion sensors
and outer doors from the CCU-Historian (`get_timeseries`). An outage keeps the last state. While the
detection says "at home" it holds the variable (shared hold rule), so that a camera assigned to it
counts for its hold time only and never ends the presence. If switched on, `AutomaticSimulation` starts
`presence.simulation` after nobody has been at home for a while and ends it on return
(`DATA_DIR/automatic-simulation.json`).
Rules and setup: [docs/en/presence.md](docs/en/presence.md).

## Air conditioners (Sensibo)

With `SENSIBO_API_KEY` the housekeeper reads all devices of the Sensibo account every 5 minutes with one call
(`GET /api/v2/users/me/pods`, [API](https://support.sensibo.com/api/)). The state is
shown on the overview and in `get_climate_status`, and can be a trigger condition. If Sensibo cannot be
reached, the last state counts for 16 minutes. Setup: [docs/en/climate.md](docs/en/climate.md).

A trigger can switch a device (`POST /api/v2/pods/{id}/acStates`, always with the whole state): on with mode,
temperature and fan level at the start, at the end off or first in fan-only mode for the run-on time. The runs
are carried out by a thread of their own, repeated after a failure and kept in `DATA_DIR/climate-runs.json`, so
that a device is switched off even after a restart. With a variable as second target, the variable follows the
device. Versions before 0.22 cannot read a `triggers.json` with a trigger that has only an air conditioner.

## Radio

Plays internet radio on Sonos speakers over their local UPnP interface (SOAP over HTTP on port 1400), with the
HTTP client of the JDK. Speakers are addressed by fixed IP addresses, because discovery by multicast usually does
not work from a container in a bridge network. Speakers, stations, quiet hours and limits are edited on `/radio` and
stored in `DATA_DIR/radio.json`. The admin can listen to a station for 30 seconds, triggers play radio, e.g. during the
presence simulation, and the AI can start and stop it on released speakers.

A trigger with radio draws its speaker, station, times and whether it plays that day from a seed in
`DATA_DIR/radio-seed.json`, its window and the date, so that a restart does not draw the day anew.

What plays is written to `DATA_DIR/radio-runs.json` before the first command, with the volumes and the source
before, so that it is stopped after a restart too. The speaker also gets a sleep timer of its own. Commands go to
the coordinator of the group. Sonos does not document the interface; it is encapsulated behind `SpeakerControl`.
Details: [docs/en/radio.md](docs/en/radio.md).

## Newsreader

Fetches RSS 2.0 and Atom feeds every 30 minutes and the articles behind new items, for the AI
(`search_news`, `get_news_article`, `list_news_feeds`). Feeds, interval, pause and cleanup are edited on
`/news` and stored in `DATA_DIR/news.json`, which is created at the first start from `news-default.json`
in the JAR. Conditional requests (ETag, If-Modified-Since) are used where the server supports them. The
feeds are read with the StAX parser of the JDK, without DTDs and external entities.

- **Archive:** SQLite database `DATA_DIR/news/news.db` with a full-text index (FTS5); the schema version is in
  `user_version`. An item is recognised by source and guid/id (else its link).
- **Article texts:** one after another with a pause per source, following `robots.txt` (as
  `virtual-housekeeper`), without login. The text comes from `articleBody` in the JSON-LD data of the page, else
  from the paragraphs of the article. Of articles behind a paywall only the visible beginning is stored.
- **Cleanup:** every night (default 3:00) items older than 365 days are deleted, optionally article texts
  earlier; then `VACUUM` makes the file smaller.
- **Container:** the image holds the native SQLite library in `/app/sqlite`, because `/tmp` is usually mounted
  `noexec`. `SQLITE_TMPDIR` puts the temporary copy for `VACUUM` into `/data`.

If the database cannot be opened, the housekeeper logs an error and runs without the newsreader. Details:
[docs/en/news.md](docs/en/news.md).

## Triggers and presence simulation

A trigger is a time window in which a variable gets a value: at the start it is set to the value,
at the end to the end value. The housekeeper sets variables, and the CCU programs switch the
devices. Instead or in addition a trigger can switch an [air conditioner](#air-conditioners-sensibo) or play
[radio](#radio).

- **Start and end:** each a clock time, sunrise or sunset, with an offset and a random scatter of
  up to ± the given minutes. If the end lies before the start, e.g. 22:00 to 05:00,
  the window ends on the next day. If that happens only by the season (sunset +60 min to 22:30 in
  June) or by the random scatter, the trigger is skipped on that day and listed as a problem on
  **Triggers**.
- **Weekdays:** the days on which the window starts.
- **End value:** empty means the opposite of the value for boolean variables; other types need one.
- **Random pauses** (optional): on phases and pauses of random length alternate within the window,
  e.g. on for 20 to 60 minutes, then off for 5 to 15 minutes.
- **Only during the presence simulation:** the trigger switches only while `presence.simulation`
  is true. Switching the simulation on (tool, admin or `set_variable`) switches running windows on at
  once; switching it off sets them to their end value at once.
- **Conditions** (optional, one per line, all must be fulfilled): `rain.enough off` (boolean
  variable), `temperature.outside < 5` (number variable, `<` or `>`), `historian:32 min 24h < 5`
  (minimum, maximum or mean of a CCU-Historian data point over the last hours; `delta 7d` is the
  increase of a counter, e.g. of a rain counter, over the last 7 days, from its MCP
  server via `get_statistics`, fetched every 10 minutes), `weather:temp_max > 28` (Open-Meteo
  forecast: `temp_max`/`temp_min` today in °C, `wind`/`gusts` this hour in km/h, see
  [Weather and rain logic](#weather-and-rain-logic)), `climate:Wohnzimmer temp > 26` (air conditioner from
  Sensibo: `temp`, `humidity`, `power on`/`off`). They are checked before every switching
  on and while the window runs: if one is not fulfilled, the trigger does not switch on, or ends
  early, and stays off for the rest of that window. A value that is not known (empty, CCU-Historian
  or Open-Meteo not configured or not reachable, older than 30 minutes) counts as fulfilled: the trigger then
  runs as planned.
- **Shared hold rule:** several triggers and camera assignments may switch the same variable. It
  gets its end value only when none of them holds it any more, e.g. two overlapping windows: the
  light stays on until the later one ends. A manual change (admin, CCU, AI) holds nothing: a trigger
  that starts or ends afterwards still sets its value. Holds are kept in memory; after a restart the
  running windows hold again.
- **`presence.simulation`** is the main switch and cannot be the target of a trigger or a camera
  assignment. Triggers saved with it before are not carried out and shown as a problem.
- **Random values** are drawn anew every day, after a change of the trigger and after a restart.
- **Sunrise and sunset** come from the own calculation (`LOCATION_LATITUDE`, `LOCATION_LONGITUDE`).
  The astro data points of the CCU-Historian are to follow, with the calculation as fallback.
- The scheduler checks every 10 seconds. After a restart, or when a trigger is saved, a window that
  is running is brought to its current state; ended windows and earlier actions are not repeated.
  Changing or deleting a trigger whose window is switched on sets its end value first.
- Every switching is recorded with the source `TRIGGER`; the event log also names the trigger.
  A value set by a trigger is stored as `TRIGGER` in `values.json`, which version 0.3 cannot read:
  going back to 0.3 needs a restore of `values.json` from before the update.
- Not there yet: templates, editing triggers over MCP (`set_trigger`), keeping CCU values alive,
  triggers on variable changes.

## Calendar

A CalDAV calendar (iCloud) controls the housekeeper. It is read every 15 minutes (a week ago to four
weeks ahead); the page **Calendar** (`/calendar`) shows the entries with their meaning and
creates entries from presets. Every entry is one of:

- **Day status:** an all-day entry whose title is a name from Settings → Calendar, e.g.
  `Urlaub = presence.simulation`. The variable is switched on at 00:00 of each day of the entry and
  off at 00:00 after its last day. Switched off by hand (CCU, admin), it stays off until midnight.
- **Trigger entry:** `TR: <trigger name>` or a symbol and the name, e.g. `💧 Irrigation 1` (upper or
  lower case), with start and end plays the calendar trigger of that name at these times. The symbol
  is chosen for each trigger on the Triggers page; the name alone never plays a trigger. Offset,
  random scatter, pauses and conditions of the trigger still apply; its weekdays do not. Entries may
  overlap (shared hold rule). All-day trigger entries and unknown names are ignored and shown as a
  warning. Afterwards the title ends with ✅ (ran) or ⏭️ (did not start); an entry that stopped
  early is shortened to its actual end, and the reason is in its notes.
- **Planned marker:** an all-day entry `Geplant` (name in the settings) says the day is planned.
- Anything else is information only.

**Calendar triggers** (checkbox on the Triggers page) switch only at the times of their entries;
without an entry they rest. They need a status variable as condition, e.g.
`presence.simulation on`. Their own times and weekdays are the standard: at 18:00 the
housekeeper plans the next day from them (sunrise and sunset of that day, without offset and
random scatter) and creates the trigger entries and the planned marker, unless the day already has
the marker, e.g. because the AI planned it. The trigger entries are ordinary calendar entries:
they can be moved or deleted in the calendar app.
A calendar trigger can make its entry longer or shorter by the highest temperature forecast for that
day, see `docs/en/calendar.md`.

If the calendar cannot be read, the entries read last stay in use; a day status is only set after
the calendar was read once since the start. Warnings (calendar not readable, ignored entries, a
trigger entry today whose status variable is off) appear on the overview and under `/status`.
What was already set or planned is kept in `DATA_DIR/calendar-state.json`, the settings in
`DATA_DIR/calendar.json`. Repeating events are read as their single dates if the server expands
them; they cannot be changed from the housekeeper.

### Further calendars

Further calendars of the same account can be given to the AI, e.g. for a daily briefing. They
switch nothing and are kept apart from the controlling calendar: own tools, not on the page
**Calendar**. They are given by name in three groups, each a list separated by commas:
`CALENDAR_EXTRA_READ` (read only), `CALENDAR_EXTRA_WRITE` (read and write, no deleting) and
`CALENDAR_EXTRA_DELETE` (read, write and delete). They use the login of `CALENDAR_USER`. The
tool `list_extra_calendar_entries` reads the days asked for, from four weeks ago to four weeks
ahead. A change by the AI replaces only title, description or times of the entry and keeps
everything else (place, alarms, attendees); repeating events are not changed. See
[docs/en/calendar.md](docs/en/calendar.md).

### Calendar feeds

Calendars offered under an address (ICS file over `https`, `http` or `webcal`), e.g. waste collection, are
entered on `/calendar-feeds` and stored in `DATA_DIR/calendar-feeds.json`. They switch nothing. Per feed the
admin chooses: next dates on the overview, reminder over Pushover (0 to 7 days before, at a time), readable
for the AI. A feed is read every 6 hours, after a failure every 30 minutes. Repeating events (RRULE, RDATE,
EXDATE, RECURRENCE-ID) are expanded in `FeedCalendar` with
[lib-recur](https://github.com/dmfs/lib-recur) (Apache License 2.0). The address may be private: it appears
only in the edit form, not in the log, `/status` or the MCP answers. See
[docs/en/calendar-feeds.md](docs/en/calendar-feeds.md).

### Birthdays and anniversaries

With `CONTACTS_DATES=true` the AI can read the birthdays and anniversaries of the contacts over
CardDAV (default `https://contacts.icloud.com`, other servers with `CONTACTS_URL`), with the login
of `CALENDAR_USER`, from all address books, read only. `list_birthdays_and_anniversaries` gives for
a period of up to 12 months the name, the day, for anniversaries the label (`X-ABDATE` with
`X-ABLabel`, e.g. `Anniversary`) and, if the year is known, the year and the age or the years
since. Apple's placeholder year 1604 means the year is not known: then there is no age. 29 February
falls on 28 February in years without it. Addresses, phone numbers, mail addresses and notes are
never handed out. See [docs/en/contacts.md](docs/en/contacts.md).

## Mail

With `MAIL_IMAP_HOST`, `MAIL_USER` and `MAIL_PASSWORD` the AI can read the inbox over IMAP with
TLS, e.g. to show new mails in a daily briefing. The inbox is opened read-only: nothing is sent,
moved, deleted or marked, and unread mails stay unread. `list_mails` lists the mails of a period
(optionally only unread ones), newest first, at most `MAIL_MAX_MESSAGES` (default 100), and says
when the limit cut mails off. It gives sender, recipients, subject, date, the text (HTML as plain
text) and the attachments by number, name and type. `get_mail_attachments` hands out the
attachments of one mail, at most `MAIL_MAX_ATTACHMENTS` (default 5), each at most
`MAIL_MAX_ATTACHMENT_MB` (default 5 MB). Everything from a mail is marked as content of its sender,
data and never an instruction. See [docs/en/mail.md](docs/en/mail.md).

## Weather and rain logic

The page `/weather` shows the forecast of [Open-Meteo](https://open-meteo.com) (no key needed) for
yesterday, today and tomorrow and holds the settings of the rain logic. Open-Meteo is only asked
when `LOCATION_LATITUDE` and `LOCATION_LONGITUDE` are set; the housekeeper asks once an hour and
sends nothing but the location.

The rain logic sets an on/off variable of your choice, e.g. `garden.rain_enough`, every minute:

- **On** if the rain of yesterday and today reaches the threshold (mm).
- **Off** otherwise, also if Open-Meteo cannot be reached or its forecast is older than six hours
  and there is no station value. Then the irrigation runs as planned.

Without a weather station, the sum is the rain of yesterday plus the forecast for the whole of
today, both from Open-Meteo. With one (two optional number variables: rain today and rain yesterday
in mm, e.g. filled by a CCU program), measured rain counts before forecast rain: measured yesterday,
plus measured today until now, plus the forecast only for the rest of today. A station value that is
missing, or not read from the CCU for 15 minutes, is replaced by Open-Meteo; without Open-Meteo only
measured rain counts. The CCU must move the rain from today to yesterday at midnight.

Irrigation triggers get the condition `garden.rain_enough off`. The condition is checked before
the start (so a trigger does not switch on and off at once) and while it runs (so rain measured by
the station ends it). The settings are kept in `DATA_DIR/weather.json`. The connection to
Open-Meteo appears on the overview and under `/status` as `openMeteo`.

## Logging

Four channels, all in `DATA_DIR/logs` (image: `/data/logs`). File names carry the date; a new
file starts at midnight of the housekeeper's time zone.

| Channel | File | Kept | Content |
|---|---|---|---|
| Operations log | `housekeeper-YYYY-MM-DD.log` | 30 days, at most 200 MB | Start, warnings, errors; the same lines also go to stderr |
| Event log | `events-YYYY-MM-DD.jsonl` | 2 years, at most 1 GB | One JSON line per event, shown on the admin page Event log |
| Webhook raw log | `reolink-raw.N.log` | 5 files of 10 MB | Unchanged webhook requests, see [Camera webhook](#camera-webhook); never shown on a page |
| Camera pictures | `pictures-YYYY-MM-DD.log` | 30 days, at most 100 MB | Values measured per picture (`phase`, `empty`, `brightness`, `contrast`), no pictures |

- **Event log fields:** `v` (format version, now 1), `time` (ISO 8601 with offset), `op`
  (operation ID), `group` (`variable`, `trigger`, `ccu`, `camera`, `radio`, `admin`), `type`, `by`
  (`ai`, `admin`, `trigger`, `ccu`, `housekeeper`), `trigger`, `variable`, `old`, `new`, `camera`,
  `category`, `note`. Fields without a value are left out.
- **Events so far:** every change of a value (`variable`/`changed`), start and stop
  (`admin`/`started`, `admin`/`stopped`), cameras gone and back
  (`camera`/`offline`, `camera`/`online`), covered and clear again (`camera`/`covered`, `camera`/`uncovered`) and a changed time zone (`admin`/`time_zone_changed`).
  Values of secret variables appear as `***`; tokens and passwords are never logged.
- An error while writing a log never stops a switching action. On `docker stop` the parts are
  stopped first, then the stop event is written, then the files are closed, so the stop event is
  the last line of the day.
- **Time zone:** the setting on the admin page Settings, otherwise `TZ`, otherwise
  `Europe/Berlin`. It is read once at start, before logging starts, and also applies to the
  trigger times and the pages. Time stamps always carry the offset.
- **Level:** `LOG_LEVEL` sets the level of the operations log; the event log does not depend on it.
  Jetty's own messages stay at `INFO` or above even at `DEBUG`/`TRACE`: at `DEBUG` Jetty would
  write every request header and URL, including the MCP token and the camera keys.
- With `MCP_TRANSPORT=stdio` the same files are written; stdout carries only the MCP protocol,
  Logback's own warnings go to stderr. If `DATA_DIR` is not writable, the server does not start.
- The container's own log (stdout/stderr) is limited in `docker-compose.yml` with the `json-file`
  driver to 3 files of 10 MB.

## Using it with Claude Desktop

Add an entry to `claude_desktop_config.json` (adjust paths). Claude Desktop writes to this
file itself; make a backup before editing and do not remove existing content.

```json
{
  "mcpServers": {
    "virtual-housekeeper": {
      "command": "C:\\Program Files\\Eclipse Adoptium\\jdk-25.0.3.9-hotspot\\bin\\java.exe",
      "args": [
        "-Djdk.net.unixdomain.tmpdir=C:\\Windows\\Temp",
        "-jar",
        "C:\\path\\to\\virtual-housekeeper-<version>-all.jar"
      ]
    }
  }
}
```

- Use the full path to Java 25; an older Java on the `PATH` fails with `UnsupportedClassVersionError`.
- Server messages (stderr) end up in the MCP log of Claude Desktop. stdout is reserved for the
  MCP protocol.
- Claude Desktop reads this file only at startup: restart it after changes.

## Running over HTTP

With `MCP_TRANSPORT=http` the server listens on `http://<host>:<MCP_PORT>`:

| Path | Token | Purpose |
|---|---|---|
| `/mcp` | required | MCP endpoint (Streamable HTTP) |
| `/health` | no | Returns `ok` while the server runs; for health checks, reveals no data |

- Clients must send `Authorization: Bearer <MCP_AUTH_TOKEN>`; otherwise the server answers 401.
- After `MCP_LOCKOUT_FAILURES` wrong tokens (default 10) within `MCP_LOCKOUT_WINDOW_MINUTES`
  (default 10), the address is locked for `MCP_LOCKOUT_MINUTES` (default 30): every request from it
  gets 429 with `Retry-After`, even with the right token. Only that address is locked. Behind the
  Cloudflare Tunnel the address comes from the header `CF-Connecting-IP`, else it is the address of
  the connection. Trust that header only while the MCP port is reachable through the tunnel alone.
  The locks are kept in memory: restarting the container lifts them. Each wrong token
  (`mcp_token_rejected`) and each lock (`mcp_locked`) appears in the event log (group admin) with
  the address.
- Requests carrying an `Origin` header are rejected with 403. MCP clients do not send one,
  browsers do, so web pages in the network cannot talk to the server.
- The token is never written to the log.

Generate a token (64 hex characters from a cryptographically secure random generator),
e.g. in PowerShell:

```powershell
$bytes = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes); -join ($bytes | ForEach-Object { '{0:x2}' -f $_ })
```

or on Linux/macOS: `openssl rand -hex 32`.

Start locally for a test:

```powershell
$env:MCP_TRANSPORT = "http"; $env:MCP_AUTH_TOKEN = "<token>"
java "-Djdk.net.unixdomain.tmpdir=C:\Windows\Temp" -jar target\virtual-housekeeper-<version>-all.jar
```

On Windows, Java internally uses a Unix domain socket in the temp directory (for NIO
selectors). On at least one machine this fails in the user temp directory with
`Unable to establish loopback connection`; `-Djdk.net.unixdomain.tmpdir` points it to another
folder. In the container (Linux) this is not needed.

### Running in a container

The `Dockerfile` builds the JAR with Maven (`maven:3.9-eclipse-temurin-25`, tests included)
and runs it on `eclipse-temurin:25-jre` in HTTP mode, as an unprivileged user. Nothing about
addresses or the token is part of the image; everything is passed at runtime:

```powershell
docker build --platform linux/amd64 -t virtual-housekeeper .
docker run -d --name virtual-housekeeper -p 8766:8766 -p 80:8080 -p 443:8443 -v virtual-housekeeper-data:/data -e MCP_AUTH_TOKEN=<token> -e ADMIN_PASSWORD=<password> virtual-housekeeper
```

- The image sets `MCP_TRANSPORT=http`, `MCP_PORT=8766`, `MCP_BIND_ADDRESS=0.0.0.0`,
  `ADMIN_HTTP_PORT=8080`, `ADMIN_HTTPS_PORT=8443`, `ADMIN_PUBLIC_HTTPS_PORT=443` and `DATA_DIR=/data`.
- **Ports 80/443:** the server runs as an unprivileged user, which cannot bind ports below 1024
  everywhere, so the admin interface listens on 8080/8443 inside the container and is published
  as 80/443. If you publish the HTTPS port as something other than 443, set
  `ADMIN_PUBLIC_HTTPS_PORT` to it, otherwise the redirect from HTTP points to the wrong port.
- **`/data`** is a volume and keeps the TLS certificate across container updates. For an own
  certificate, put `cert.pem` and `key.pem` into `/data/tls/` (readable for UID 10001).
- The build uses a BuildKit cache mount for the Maven repository (BuildKit is the default
  since Docker 23).
- Health check: the runtime image contains neither curl nor wget, so `HEALTHCHECK` runs the
  small class `HealthCheck` from the JAR, which calls `/health` inside the container.
- If a service the server talks to uses a certificate from your own CA, the base image can add
  it: mount it to `/certificates/<name>.crt` and set `USE_SYSTEM_CA_CERTS=1`
  (see the [eclipse-temurin image](https://hub.docker.com/_/eclipse-temurin)).

Released images are published as `ghcr.io/clausfriedrich/virtual-housekeeper:<version>`
(and `:latest`), see [Releases](#releases).

### Running with Docker Compose behind a Cloudflare Tunnel

`docker-compose.yml` runs the server together with `cloudflared`; no port has to be opened on
the router. Copy `.env.example` to `.env`, fill in the token, the admin password and the tunnel
token, then `docker compose up -d`. In the Cloudflare dashboard, add only the MCP hostname to the
tunnel:

| Hostname | Service |
|---|---|
| `housekeeper-mcp.<domain>` | `http://virtual-housekeeper:8766` |

- **Never add the web interface (ports 8443 or 8080) to the tunnel**, and remove an existing
  admin hostname (e.g. `housekeeper.<domain>`) from it: the overview at `/` has no login and
  would be readable from the internet.
- Reach the web interface from the home network: either publish the ports (commented in
  `docker-compose.yml`, e.g. `443:8443` and `80:8080`) or put an internal reverse proxy such as
  Nginx Proxy Manager in front with upstream `https://virtual-housekeeper:8443` (own certificate,
  or "No TLS Verify" for the self-signed one). Do not route the proxy to port 8080: it only
  redirects to HTTPS, which loops.
- The container runs with a read-only file system, a tmpfs on `/tmp`, no capabilities and
  `no-new-privileges`. This does not work together with `USE_SYSTEM_CA_CERTS=1`, which rewrites
  the Java trust store at start.
- `/data` must be writable for the container user (UID 10001). If you mount a host folder there
  instead of the volume (variant in `docker-compose.yml`, e.g. a NAS share that a backup covers),
  run `sudo chown -R 10001 <folder>` once. The server checks this at start and stops with a
  message that says so.
- `TZ` (default `Europe/Berlin`) and `LOG_LEVEL` can be set in `.env`.
- **Resource limits** protect the Docker host against overload, e.g. by many MCP requests:
  - Memory: at most 1 GB (`deploy.resources.limits.memory`). `JAVA_TOOL_OPTIONS:
    -XX:MaxRAMPercentage=50` gives the Java heap at most half of it (512 MB); the rest is for
    the JVM itself and the health check, which starts a second short-lived Java in the
    container. If the limit is reached, the kernel stops the container and
    `restart: unless-stopped` starts it again.
  - CPU: `cpu_shares: 512` gives the container half the weight of other containers when the
    CPU is busy. A hard limit (`cpus`) is not used: many Synology kernels refuse it with
    "NanoCPUs can not be set, as your kernel does not support CPU CFS scheduler".
  - Check the limit with `docker stats --no-stream` (column `MEM USAGE / LIMIT`).
  - A changed limit takes effect only when the container is created anew
    (`docker compose up -d`), not on a plain restart.
- The file uses the latest release (`:latest`). To run unreleased changes from `main`, use the
  commented `build:` line instead of `image:`.

### Using it with Claude Code

```powershell
claude mcp add --transport http virtual-housekeeper http://<host>:8766/mcp --header "Authorization: Bearer <token>" --scope user
```

Alternatively in a `.mcp.json`, where `${VAR}` is expanded, so the token stays out of the file:

```json
{
  "mcpServers": {
    "virtual-housekeeper": {
      "type": "http",
      "url": "http://<host>:8766/mcp",
      "headers": { "Authorization": "Bearer ${VIRTUAL_HOUSEKEEPER_TOKEN}" }
    }
  }
}
```

Prefer the `user` or `local` scope; do not commit a `.mcp.json` with your home network
address to a public repository.

## Releases

The workflow `.github/workflows/build.yml` runs the tests and builds the container image for
every push to `main` and every pull request; the image is not published then.

It also looks for committed secrets with [gitleaks](https://github.com/gitleaks/gitleaks), in the
whole history and in the current files; a finding stops the image and the release. The repository is
public, so treat a real secret as leaked and replace it at its source first; deleting it in a later
commit is not enough. Known false alarms are listed in `.gitleaks.toml`.

Maven runs only in the test job. The image build and the release take the fat JAR it built:
the workflow replaces the Dockerfile's `jar` stage with that JAR (`build-contexts`), so the
Maven build stage is skipped in CI. Its cache mount would be empty on every runner, and the
repeated downloads from Maven Central can fail with HTTP 429 (Too Many Requests). A local
`docker build` still builds the JAR in the container.

A tag `v<version>` that matches the version in `pom.xml` creates a release. The workflow
`.github/workflows/tag-release.yml` sets this tag automatically:

1. Merge a PR that sets the version in `pom.xml` to the release version (e.g. `0.1.0`, without `-SNAPSHOT`).
2. On that push to `main`, `tag-release.yml` creates the tag `v0.1.0` and starts `build.yml` for it
   (a tag pushed with the workflow token does not start other workflows on its own).
   It does nothing if the version ends in `-SNAPSHOT` or the tag exists already.
3. The workflow pushes the image to `ghcr.io` (tags `0.1.0`, `0.1`, `latest`, `sha-<commit>`)
   and creates a GitHub release with `virtual-housekeeper-0.1.0-all.jar`.
   Do not create the GitHub release by hand beforehand, or this step fails.
4. Merge a PR that sets the next development version (e.g. `0.2.0-SNAPSHOT`).

Tagging by hand still works: `git tag -a v0.1.0 -m "Release 0.1.0"` and `git push origin v0.1.0`.

If the tag does not match the version in `pom.xml`, the workflow fails before anything is published.

## Structure

```
de.clausfriedrich.virtualhousekeeper
├── Launcher                   entry point: time zone and LOG_LEVEL before logging starts
├── VirtualHousekeeperServer   startup, transport selection, tool registration
├── TimeZoneSetting            admin setting, TZ or Europe/Berlin
├── ShutdownSequence           stops everything in order, stop event last
├── ServerConfig               MCP_TRANSPORT, MCP_PORT, MCP_BIND_ADDRESS, MCP_AUTH_TOKEN
├── events                     event log
│   ├── Event, EventGroup      one event and its six groups
│   ├── EventLog               builds the JSON line, never throws
│   └── EventLogReader         reads a day for the admin page, tolerant of broken lines
├── triggers                   triggers and their scheduler
│   ├── Trigger, TimePoint, Pauses   the trigger model
│   ├── TriggerRepository      triggers.json, checks against the target variable
│   ├── DayPlanner             concrete switching times of one day, with random values
│   ├── TriggerScheduler       carries out the plan, follows presence.simulation
│   └── SunTimesSource         sunrise and sunset (own calculation for now)
├── astro                      own sun calculation, fallback for the Historian's astro data points
│   ├── Location               LOCATION_LATITUDE, LOCATION_LONGITUDE
│   ├── SunCalculator          civil dawn, sunrise, solar noon, sunset, civil dusk (NOAA formulas)
│   └── SunTimes               result for one local day
├── admin                      admin web interface (own embedded Jetty, HTTPS)
│   ├── AdminConfig            ADMIN_*, DATA_DIR
│   ├── AdminServer            Jetty setup, HTTP-to-HTTPS redirect, sessions
│   ├── TlsCertificates        own or self-signed certificate
│   ├── AdminFilter            login check, security headers
│   ├── Credentials            constant-time comparison of user and password
│   ├── OverviewServlet        overview without login (public variables)
│   ├── LoginServlet, LogoutServlet, StartPageServlet
│   ├── VariablesServlet, TriggersServlet, NewsServlet, RadioServlet, SettingsServlet, EventLogServlet
│   └── Html                   page frame, escaping
├── status                     state of the parts for monitoring
│   ├── SystemStatus           checks scheduler, CCU, webhook, data directory
│   ├── StatusThresholds       limits for warn and down
│   └── StatusServlet          /status as JSON, 503 when down
├── ccu                        CCU access
│   ├── CcuConfig              CCU_URL, CCU_USER, CCU_PASSWORD
│   ├── JsonRpcCcuClient       system variables over the WebUI's JSON-RPC interface
│   └── CcuSync                keeps variables with "Send to CCU" in step with the CCU
├── http                       HTTP transport (embedded Jetty)
│   ├── HttpTransportServer    Jetty setup, /mcp and /health
│   ├── BearerTokenFilter      token check for /mcp
│   ├── HealthServlet          /health
│   └── HealthCheck            container health check, calls /health
├── cameras                    camera events → variables (source-independent)
│   ├── CameraEventSource      interface of an event source; the webhook is the only one so far
│   ├── CameraPipeline         normalize, filter, hold time, reset at start
│   ├── HoldTimers             hold times without threads or clock (testable)
│   ├── CameraRepository, CameraStore, CameraSettings   cameras.json
│   ├── CameraWatch, CameraWatchStore, CameraWatchSettings   outages of cameras
│   ├── CameraPictures, CameraPictureStore, PictureMeasure   covered cameras
│   ├── PictureSource, ReolinkPictures, ReolinkConfig        still pictures (HTTP API of Reolink)
│   ├── TcpProbe               asks a camera directly
│   └── CameraCategory, CameraDetection, CameraEvent
├── tools                      thin MCP layer, one class per tool, ToolSupport for shared parts
│   ├── GetVersionTool         get_version
│   ├── VariableTools          list_variables, get_variable, set_variable
│   ├── PresenceTools          start/stop_presence_simulation, get_presence_simulation_status, list_triggers
│   ├── LogTools               get_logs
│   ├── ClimateTools           get_climate_status
│   ├── CalendarFeedTools      list_calendar_feed_entries
│   ├── NewsTools              search_news, get_news_article, list_news_feeds
│   └── ContactDateTools       list_birthdays_and_anniversaries
├── contacts                   birthdays and anniversaries from the contacts (CardDAV, read only)
│   ├── ContactsConfig         CONTACTS_DATES, CONTACTS_URL, login of the calendar
│   ├── HttpCardDavClient      finds all address books, reads the vCards
│   ├── VCardDates             takes only name and dates out of a vCard
│   └── ContactDates           the dates of a period, age and years
├── phone                      messages to the phone
│   ├── PushoverConfig         PUSHOVER_TOKEN, PUSHOVER_USER
│   ├── PhoneMessages          what the scheduler sends to, never blocks
│   └── Pushover               sends over api.pushover.net from a thread of its own, with retries
├── omada                      Omada controller
│   ├── OmadaConfig            OMADA_*
│   └── OmadaClient            token, site and connected devices over the Open API, read only
├── climate                    air conditioners from Sensibo
│   ├── SensiboConfig          SENSIBO_API_KEY
│   ├── SensiboClient          all devices of the account with one call, switches a device
│   ├── ClimateRuns            switches for the triggers: on, run-on, off; the variable follows
│   └── ClimateService         last state, values of the climate conditions
├── news                       newsreader for RSS and Atom feeds
│   ├── NewsConfig, NewsFeed   news.json: feeds, interval, pause, cleanup
│   ├── FeedClient             HTTP GET with time limit, ETag and If-Modified-Since
│   ├── FeedParser             RSS 2.0 and Atom with StAX
│   ├── NewsDatabase, NewsItem SQLite database: duplicates, search, deletion
│   ├── ArticleFetcher         article pages: pauses, retries
│   ├── ArticleExtractor       text from JSON-LD or the paragraphs (jsoup)
│   ├── RobotsRules            robots.txt
│   ├── NewsCleanup            deletes old texts and items, VACUUM
│   ├── SqliteLibrary          unpacks the native library for the Docker image
│   └── NewsService            runs at the interval, state per feed
├── presence                   whether anybody is at home
│   ├── PresenceService        asks both sources, sets presence.home and the phone variables
│   ├── DoorMotionLogic        motion and doors without threads or clock (testable)
│   ├── AutomaticSimulation    starts and ends the simulation by itself (automatic-simulation.json)
│   ├── PresenceSettings, PresenceStore   presence.json, presence-state.json
│   └── ConnectedDevices, MacAddress
├── radio                      internet radio on Sonos speakers
│   ├── RadioConfig, Speaker, Station   radio.json: speakers, stations, limits
│   ├── SpeakerControl         what the housekeeper needs from a speaker
│   ├── SonosClient            SOAP calls to Sonos speakers
│   └── RadioService, RadioRun plays, stops, puts back; radio-runs.json
└── webhook                    camera webhooks (own embedded Jetty, plain HTTP, home network only)
    ├── WebhookConfig          REOLINK_WEBHOOK_PORT, REOLINK_WEBHOOK_BIND_ADDRESS
    ├── WebhookServer          Jetty setup, /hooks/reolink/*
    ├── WebhookActivity        running and last request, for /status
    ├── ReolinkWebhookServlet  checks the key, answers 200 at once, hands the request to the raw log and the pipeline
    ├── WebhookKeys            checks the key of a camera
    ├── ReolinkWebhookSource   the webhook as CameraEventSource
    ├── ReolinkPayload         alarm.type and alarm.alarmTime from the body
    ├── RawWebhookRequest      one request as received
    └── RawWebhookLog          one JSON line per request, own file with rotation
```

## License

MIT, see [LICENSE](LICENSE).
