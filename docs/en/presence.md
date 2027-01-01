# Presence

The housekeeper can detect whether **anybody** is at home (not who). The result goes to the variable
`presence.home` and to the tile **Presence** on the overview. If you switch it on, the presence simulation
starts by itself when nobody is at home, see [Automatic simulation](#automatic-simulation). Nothing else is
switched because of it, there is no alarm.

Two sources are asked once a minute. Somebody is at home if **one** of them says so; nobody only if
**all** sources in use say so.

## Phones in the WLAN

The housekeeper asks the Omada controller which devices are connected.

- A phone in the list is at home at once.
- It is away only after it has been missing for 10 minutes (adjustable), because phones drop out of
  the WLAN for a moment while they sleep.
- If the controller cannot be reached, e.g. during a backup, the last state stays and the operations
  log gets a warning. The 10 minutes start again when the controller is back.

## Motion and outer doors

Read from the CCU-Historian (`HISTORIAN_MCP_URL`).

- **Motion** proves that somebody is there. No motion proves nothing (sleeping, sofa, rooms without
  sensor), so the state stays.
- When an **outer door** opened and closed again, it is checked anew. Motion after that means somebody
  is there. If it stays quiet for 15 minutes (adjustable), nobody is. Until then the old state stays.
- The end of a motion does not count, only a new message. The sensors report at most every 4 minutes,
  and a message exactly at the end of these 4 minutes can stem from somebody who was just leaving. After
  a door it does not count yet; whoever is still there causes the next one.

## Automatic simulation

On **Presence**, section **Automatic simulation**, tick **Start the presence simulation when nobody is at
home**. It is off by default.

- It starts after nobody has been at home for 2 hours (adjustable, from half an hour). The page shows
  since when nobody is at home and when it starts.
- It needs at least one phone **and** the motion sensors and outer doors, because either alone is wrong
  too often. A camera assigned to `presence.home` counts as somebody at home during its hold time.
- It ends as soon as somebody comes home. Lights that are on **stay on** and are not switched off at the
  planned time either. Radio and air conditioners of the simulation end, also a variable that goes with
  them. A switch-off time in the CCU still applies.
- What you switch on by hand (CCU, AI) or the calendar switches on is left alone, also if it happens
  while the automatic simulation runs. In the CCU this is possible only while the simulation is off,
  because switching on what is on already changes nothing there.
- If you switch the simulation off while nobody is at home, it stays off until somebody has been back.
- While the Omada controller or the CCU-Historian cannot be read, it does not start; after that it waits
  until a phone could have been missing long enough (10 minutes, adjustable). A simulation that already
  runs goes on.
- A restart of the housekeeper neither loses nor repeats the waiting time.
- If you switch the automatic off, a simulation it started ends, with its lights.

It switches `presence.simulation`, so only triggers with **Only during the presence simulation** follow.
With **Message to the phone** you get a short message at start and end (see
[Messages to the phone](phone-messages.md)). The overview shows whether the simulation started by itself,
by the calendar or by hand.

Lights of the simulation do not count as presence: system variables cannot be chosen as sensors. Do not
choose the switch of a light as a door either.

## Setup

1. In the Omada controller, create an application for the **Open API** with the mode *Client*
   (called *Endgerät* in the German interface). The right
   to view the clients of the site is enough (*Site Clients Manager View Only*).
2. Enter the values in the file `.env` next to `docker-compose.yml`:

   ```
   OMADA_URL=https://omada.example
   OMADA_ID=Omada ID
   OMADA_CLIENT_ID=client id of the application
   OMADA_CLIENT_SECRET=client secret of the application
   OMADA_SITE=name of the site, only needed if there are several
   ```

   The certificate is always checked. If the controller has a self-signed one, use the address of a
   reverse proxy with a valid certificate.
3. `docker-compose.yml` must pass them on. If yours is older than version 0.19.0, add under
   `environment`:

   ```yaml
   OMADA_URL: ${OMADA_URL:-}
   OMADA_ID: ${OMADA_ID:-}
   OMADA_CLIENT_ID: ${OMADA_CLIENT_ID:-}
   OMADA_CLIENT_SECRET: ${OMADA_CLIENT_SECRET:-}
   OMADA_SITE: ${OMADA_SITE:-}
   ```

4. Run `docker compose up -d`.
5. If there is no variable `presence.home` yet, create it on **Variables** (type boolean).
6. On **Presence**, add the phones with name and MAC address. An iPhone uses a "private WLAN address" of
   its own in every WLAN; enter all of them. Do not let it change regularly ("rotating").
7. Tick the motion sensors and the outer doors. Sensors that have been silent for more than 7 days are
   marked.

Each phone gets an on/off variable, e.g. `presence.phone_anna`. It is visible only behind the login and to
the AI. Tick **Send to CCU** on **Variables** to have it in the CCU and the CCU-Historian.

## If it does not work

The page **Presence** and the operations log name the error of the controller.

- `error -44106: The Client Id Or Client Secret is Invalid`: check the mode of the application (step 1),
  then `OMADA_CLIENT_ID` and `OMADA_CLIENT_SECRET`. Run `docker compose up -d` after every change of `.env`.

## Good to know

- Every change is in the **event log** with its reason: which phone, sensor or door.
- After a **restart** the stored state counts. Doors and motion from the time in between are read later.
  The messages of newly chosen sensors are read for the last 7 days.
- A change of `presence.home` by hand, by the CCU or the AI is overwritten by the next query.
- A **camera** may set `presence.home` too. It then counts for the hold time of its assignment and
  never sets the variable to false while the detection says that somebody is at home.
- Whoever leaves through a door without a contact is not noticed by the second source. Whoever sits still
  for 15 minutes after a door, with no phone in the WLAN, counts as away until the next motion.
- MAC addresses are shown only on the page **Presence**.
