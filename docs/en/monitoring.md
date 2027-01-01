# Overview, status and logs

## Overview

The overview (`/`) is readable without login, in the home network only. On top it shows tiles:

- **Presence:** at home or away (variable `presence.home`, see [Presence](presence.md)) and the day
  status of today from the calendar, e.g. *Urlaub*.
- **Simulation:** whether `presence.simulation` is on, and whether it started by itself, by the calendar or
  by hand.
- **Weather forecast:** rain, minimum and maximum temperature and weather of today from Open-Meteo. Below
  them sunrise and sunset, moonrise and moonset of today and the current moon phase with its
  illuminated share, calculated by the housekeeper itself from `LOCATION_LATITUDE` and
  `LOCATION_LONGITUDE` (without a location these lines are left out). A "–" means the moon does not
  rise or set that day, which happens about once a month.
- **Weather station:** today's measured rain, if a station variable is set.
- **Air conditioners:** one tile per Sensibo device with room temperature, mode and humidity, if set up
  ([Air conditioners](climate.md)).

For logged-in users, a section **Triggers** follows with the triggers that may be switched there
(see [Presence simulation](presence-simulation.md#switching-triggers-on-the-overview)).

Below: the trend tiles, the calendar of yesterday, today and tomorrow, the **upcoming dates** of the
[calendar feeds](calendar-feeds.md) marked for the overview (next 14 days), today's plan with the
upcoming switching times, the warnings and the public variables. The page reloads every 10 seconds.

The **calendar** shows the controlling calendar only (not the further calendars), one column per
day: all-day entries on top, below them a time grid with the timed entries as blocks and a red
line at the current time. The colours say what an entry is: trigger entry (blue), day status
(green), the *planned* marker (purple), other entries (grey) and trigger entries that are ignored,
e.g. because they name no calendar trigger (orange). The grid shows 06:00 to 23:00 and widens for
earlier or later entries. Without a configured calendar the section is missing. Anyone in the home
network sees the titles of these entries.

## Warnings

Warnings appear on the overview and in the bar on top of the admin pages, e.g. CCU not
reachable, calendar not readable, ignored calendar entries, Open-Meteo or Sensibo not
readable, a Sensibo device offline, a calendar feed not readable for more than a day.

## Status for monitoring

`/status` answers in JSON with the state of every part (`ok`, `warn`, `down`), e.g. for Uptime
Kuma. It answers with HTTP 503 when the housekeeper is down.

## Log files

In `DATA_DIR/logs`:

- **Operations log:** what the housekeeper does, errors and warnings.
- **Event log:** every change of a variable, for cameras and presence with the reason, one file per day; shown on **Event log**.
- **Camera log:** the raw camera messages.
- **Pictures log:** the values measured in the [camera pictures](cameras.md#covered-cameras), no pictures.
