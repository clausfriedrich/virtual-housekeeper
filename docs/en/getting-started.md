# Getting started

## 1. Start the container

All settings come from environment variables (see the README for the full list). The most
important ones:

| Variable | Purpose |
|---|---|
| `ADMIN_PASSWORD` | Password of the admin pages (at least 12 characters) |
| `MCP_AUTH_TOKEN` | Token for Claude over HTTP (at least 32 characters) |
| `CCU_URL`, `CCU_USER`, `CCU_PASSWORD` | Connection to the CCU |
| `LOCATION_LATITUDE`, `LOCATION_LONGITUDE` | Location for sunrise, sunset, the moon and the weather |
| `TZ` | Time zone, e.g. `Europe/Berlin` |

Optional: `HISTORIAN_MCP_URL` (values from the CCU-Historian), `CALENDAR_USER`,
`CALENDAR_PASSWORD`, `CALENDAR_NAME` (iCloud calendar), `CALENDAR_EXTRA_READ`,
`CALENDAR_EXTRA_WRITE`, `CALENDAR_EXTRA_DELETE` (further calendars for the AI), `MAIL_IMAP_HOST`,
`MAIL_USER`, `MAIL_PASSWORD` (inbox for the AI), `REOLINK_WEBHOOK_PORT` (cameras).

The admin pages run on HTTPS port 8443 and are meant for the home network only. The overview has
no login: never route this port to the internet.

## 2. Sign in

Open `https://<host>:8443/`, choose **Sign in** and log in with `ADMIN_USER` (default `admin`)
and `ADMIN_PASSWORD`. The first time the browser warns about the self-signed certificate; confirm
it once.

## 3. Create the variables

Everything the housekeeper switches is a variable. Create your own on **Variables**, below the
table: a key such as `eg.wohnen`, a group, the type (on/off, number, text) and the visibility
(public variables appear on the overview).

To let the CCU switch devices with a variable:

1. Create a system variable in the CCU first (type *logic* for on/off, *number* for numbers). The
   housekeeper never creates system variables.
2. On **Variables**, choose the **CCU system variable** when you create the variable; this also
   switches on **Send to CCU** and sets the type. For an existing variable, tick **Send to CCU**
   and choose the **CCU name** in the table (empty = the key). A system variable just created in
   the CCU appears in the list within about 10 seconds, after reloading the page.
3. Write a CCU program: *if system variable `eg.wohnen` is true, switch the light on*, and the
   same for false.

The CCU leads: a value changed in the CCU is taken over within 10 seconds. A change in the
housekeeper is written to the CCU at once. Until it is written, the CCU does not overwrite it.

## 4. Next steps

- Triggers for the evenings: [Presence simulation](presence-simulation.md)
- Holidays and planned days: [Calendar](calendar.md)
- Irrigation that respects rain: [Conditions and weather](conditions-and-weather.md)
- Letting Claude help: [AI and MCP](ai-and-mcp.md)
