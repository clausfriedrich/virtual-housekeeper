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
manipulation from a defect. A camera that is covered, sprayed or turned still answers and is **not**
noticed.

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
