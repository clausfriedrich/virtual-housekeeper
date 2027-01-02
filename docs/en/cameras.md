# Cameras

Reolink cameras can send their events to the housekeeper (webhook on `REOLINK_WEBHOOK_PORT`). An
event sets a variable, e.g. *person at the driveway*.

Set it up on **Cameras**:

- **Cameras:** the names used in the webhook address, e.g. `einfahrt`. Every camera gets its own
  key. Under **Show** you find the webhook path with the key, e.g.
  `/hooks/reolink/einfahrt?key=Ab3dE5gH7jK9mN1p`. Enter `http://<host>:8768` followed by this path as
  the webhook URL in the camera. **New key** replaces the key at once; the camera then has to get the
  new address, otherwise its events are rejected. You can also type a key of your own (12 to 64
  letters and digits).
- **Camera types:** which event type counts as PERSON, FAHRZEUG (vehicle), TIER (animal) or
  SONSTIGES (other). An empty type catches all types not listed.
- **Assignments:** a camera and a category set an on/off variable for a hold time (default 60 s).
  Every further event starts the hold time again; after it the variable falls back to off.
  Optionally a number variable counts the visits.
- **Several variables per camera:** save another assignment with the same camera and category but
  another variable. Each has its own hold time and its own **Switches** setting. Example: a person in
  the basement sets `presence.home` for 300 s and, only in the dark, a variable for the basement light
  for 120 s. Saving the same camera, category and variable again replaces that assignment. To use
  another variable instead, delete the old assignment. Two assignments of the same camera and category
  cannot share a counter.
- **Switches** (per assignment): *Always*, *Only in the dark* (sunset to sunrise) or *Only in
  daylight* (sunrise to sunset). Outside the chosen time a detection neither switches nor counts; a
  hold time already running ends normally. You can change it directly in the table. It needs the
  location (`LOCATION_LATITUDE`, `LOCATION_LONGITUDE`); without it the assignment switches at any time.

The cameras repeat their message every 20 to 40 seconds while a detection lasts, so keep the hold
time at 60 seconds or more. `presence.simulation` cannot be assigned.
`presence.home` can: see [Presence](presence.md#good-to-know).

## Monitoring

The housekeeper notices when a camera is **gone**: cable pulled, no power, broken. It cannot tell
manipulation from a defect. A camera that is covered or sprayed still answers; for that see
[Covered cameras](#covered-cameras). A turned camera is **not** noticed.

Every minute it asks each watched camera directly. If one does not answer for 3 minutes (adjustable),
you get a message over [Pushover](phone-messages.md), and another one when it is back. Cameras that
fail together are reported in one message.

Set it up on **Cameras** under **Monitoring**:

1. Give the camera a fixed IP address.
2. Choose the camera, enter its IP address and press **Watch camera**. After reloading the page the
   state must be *reachable*. *never reached* means that the address is wrong or that the container
   cannot reach the camera. Any answer counts, even a refused connection, so the port rarely matters. The
   default is 9000, Reolink's media port; for another one write `192.168.0.50:443`.
3. Optional: the **MAC address**. The message then says whether the Omada controller still sees the
   camera (see [Presence](presence.md#setup) for the access). This never decides on its own, because
   the controller can report wired devices late or wrongly. If the controller itself cannot be read for
   10 minutes, that is a message of its own.
4. Optional: a **variable** (boolean) that is true during an outage, e.g. for a CCU program. Create it on
   **Variables** first. A variable set by detections cannot be used.
5. Test it: pull the cable of a camera and wait for the message. Then restart a camera; if that is
   reported too, raise the **waiting time**.

| Message | Meaning |
|---|---|
| `Kamera einfahrt nicht erreichbar seit 14:32, in Omada getrennt` | gone for the waiting time |
| `Kamera einfahrt wieder erreichbar nach 12 min` | it answers again |
| `Kamera einfahrt noch nie erreicht, bitte Adresse prüfen` | it has never answered at this address |
| `Omada-Controller nicht erreichbar seit 14:32, …` | the cameras are still asked directly |

If the power, the network or the internet of the whole house is gone, no message gets out.
The names of the cameras are part of the messages and pass the servers of Pushover.

## Covered cameras

The housekeeper can notice that a lens is **covered or sprayed**. Every minute it fetches a small still
picture of each chosen camera and measures how much of it is *empty*, that is without any structure. A
covered lens leaves almost everything empty. If that lasts 3 minutes, you get a message with the current
picture over [Pushover](phone-messages.md), and another one when the view is clear again.

Nobody can say in advance from which value on a camera is covered, least of all at night. So it only
**measures** at first; messages start when you enter a limit.

Limits of the method: fog, snow or a completely dark picture can look like a covered lens. A lens covered
for less than 3 minutes, a turned camera and the second lens of a camera are not noticed.

### Setup

1. At **every** camera, create a user for the housekeeper, with the same name and password everywhere, and
   switch on **HTTPS**; Reolink shows where in
   [its guide](https://support.reolink.com/articles/360007011233-How-to-Capture-Live-JPEG-Image-of-Reolink-Cameras-via-Web-Browsers/).
   Try a user without administrator rights first; whether that is enough for pictures is not tested.
2. Enter both in the file `.env` next to `docker-compose.yml`:

   ```
   REOLINK_USER=name of the camera user
   REOLINK_PASSWORD=its password
   ```

   `docker-compose.yml` must pass them on. If yours is older than version 0.28.0, add under `environment`:

   ```yaml
   REOLINK_USER: ${REOLINK_USER:-}
   REOLINK_PASSWORD: ${REOLINK_PASSWORD:-}
   ```

   Write a password with `$` or `#` in single quotes. Then run `docker compose up -d`.
3. **Cameras** → **Monitoring**: the camera needs its IP address there.
4. **Cameras** → **Pictures**: choose the camera, leave both limits empty and press **Check pictures**. After
   reloading the page the state must be *picture received*.
5. Press **Send picture to the phone** to test the way to Pushover.
6. Let it measure for some days. Cover each camera once by day and once by night for a few minutes and note the
   times. The values are in `logs/pictures-YYYY-MM-DD.log`; the AI can read them with `get_logs`.
7. Save the camera again with a **limit** for day and night that lies between the values of a clear and of a covered
   lens. Day is from sunrise to sunset; without a configured location the day limit always applies.

Optional: a **variable** (boolean) per camera that is true while the camera counts as covered, e.g. to switch on a
light through a CCU program. Create it on **Variables** first and tick *Send to CCU* there. Cameras may share one.
It becomes false when the view is clear again. Without a limit, or while there is no picture, it stays as it is. A
variable set by detections or used for outages cannot be chosen. Because fog or snow can cause false alarms, start with
something harmless and no siren.

### The measured value as a curve

Optional: a **number variable** per camera (*Variable empty %*) that gets the measured value every minute, 0 (structure
everywhere) to 100 (everything empty), also without a limit. This way the CCU-Historian can record it:

1. Create a system variable of type *number* in the CCU, minimum 0, maximum 100.
2. **Variables**: create a number variable, choose the CCU system variable and tick *Send to CCU*.
3. **Cameras** → **Pictures**: save the camera again with this variable. Every camera needs one of its own. Saving
   replaces the whole row: enter limits and variables together.
4. Once the CCU-Historian records the system variable, show it as a [trend](trends.md) with its historian id, unit `%`
   and the value `max`, so that a short cover stays visible.

While there is no picture the variable keeps its last value. An unchanged value is not written again. The changes
are not in the event log, because there would be up to one per minute; every value is in the log `pictures`.

With HTTPS the housekeeper remembers the certificate of the camera at the first save and accepts no other
one. *the camera shows another certificate than at setup* appears after a reset or perhaps an update of the camera: then
press **Accept the current certificate**. If you did not change anything, find out why first.

After a rejected login the housekeeper waits 30 minutes before it tries again, so that the camera does not lock the
user. After correcting the password in `.env`, `docker compose up -d` starts at once.

| Message | Meaning |
|---|---|
| `Kamera einfahrt vermutlich abgedeckt seit 14:32` | at or above the limit for 3 minutes; with the current picture |
| `Kamera einfahrt wieder freie Sicht nach 12 min` | two pictures in a row below the limit |

If there is no picture, the page and the status show it, but it never counts as covered. The housekeeper
stores no pictures. A picture sent to the phone passes the servers of Pushover, which according to
[Pushover](https://pushover.net/api) delete it once the phone has loaded it.
