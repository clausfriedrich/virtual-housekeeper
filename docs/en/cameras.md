# Cameras

Reolink cameras can send their events to the housekeeper (webhook on `REOLINK_WEBHOOK_PORT`). An
event sets a variable, e.g. *person at the driveway*.

Set it up on **Cameras**:

- **Cameras:** the names used in the webhook address, e.g. `einfahrt`.
- **Camera types:** which event type counts as PERSON, FAHRZEUG (vehicle), TIER (animal) or
  SONSTIGES (other). An empty type catches all types not listed.
- **Assignments:** a camera and a category set an on/off variable for a hold time (default 60 s).
  Every further event starts the hold time again; after it the variable falls back to off.
  Optionally a number variable counts the visits.

The cameras repeat their message every 20 to 40 seconds while a detection lasts, so keep the hold
time at 60 seconds or more. `presence.simulation` cannot be assigned.
