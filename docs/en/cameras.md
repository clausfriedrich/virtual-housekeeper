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
