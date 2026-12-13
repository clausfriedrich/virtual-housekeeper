# Overview, status and logs

## Overview

The overview (`/`) is readable without login, in the home network only. On top it shows tiles:

- **Presence:** at home or away (variable `presence.home`, e.g. from a CCU switch) and the day
  status of today from the calendar, e.g. *Urlaub*.
- **Simulation:** whether `presence.simulation` is on.
- **Weather forecast:** rain, temperatures and weather of today from Open-Meteo.
- **Weather station:** today's measured rain, if a station variable is set.

Below: today's plan with the upcoming switching times, the warnings and the public variables. The
page reloads every 10 seconds.

## Warnings

Warnings appear on the overview and in the bar on top of the admin pages, e.g. CCU not
reachable, calendar not readable, ignored calendar entries, Open-Meteo not readable.

## Status for monitoring

`/status` answers in JSON with the state of every part (`ok`, `warn`, `down`), e.g. for Uptime
Kuma. It answers with HTTP 503 when the housekeeper is down.

## Log files

In `DATA_DIR/logs`:

- **Operations log:** what the housekeeper does, errors and warnings.
- **Event log:** every change of a variable, one file per day; shown on **Event log**.
- **Camera log:** the raw camera messages.
