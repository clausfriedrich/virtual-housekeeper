# Calendar

An iCloud calendar of its own controls the housekeeper. Every entry in it means one of four
things; the **Calendar** page shows the entries with their meaning.

## Setup

1. Create a calendar of its own in iCloud, e.g. *Family*, only for the housekeeper.
2. Create an app-specific password at appleid.apple.com.
3. Set `CALENDAR_USER` (Apple ID), `CALENDAR_PASSWORD` (the app-specific password) and
   `CALENDAR_NAME` (the name of the calendar) and restart.

The calendar is read every 15 minutes.

## Day status

An **all-day** entry whose title is a day status name switches a variable for the whole day.
The names are set in **Settings → Calendar**, e.g.:

| Name | Variable |
|---|---|
| `Urlaub` | `presence.simulation` |
| `Bewässerung aktiv` | `garten.bewaesserung` |

The variable is switched on at 00:00 of each day of the entry and off at 00:00 after its last day.
Switched off by hand (CCU, admin), it stays off until midnight and is switched on again the next
day.

## Trigger entries

An entry `TR: <trigger name>` with a start and an end plays that trigger at these times, e.g.
`TR: Living room evening` from 19:00 to 21:00. Upper or lower case does not matter. Random
scatter, pauses and conditions of the trigger still apply; its offset and weekdays do not (the
offset belongs to the trigger's own times, see the planning at 18:00).

As with every trigger, the housekeeper writes the trigger's value to the CCU at the start, even if the
variable already has it, and again every 10 minutes, so that a CCU program that switches the
variable off after a while does not end it early. A change by hand in between is left alone. If the
times of a running entry are changed, only the planned times are adjusted: the variable is not
switched off and on again. It is switched off only if the entry now starts later or has already
ended.

Only triggers with the checkbox **Calendar trigger** can be played this way. Without an entry they rest.
They need a status variable as condition, e.g. `presence.simulation on`. Entries may overlap.

All-day `TR:` entries and unknown trigger names are ignored and shown as a warning. The calendar
overrides a change by hand: when an entry starts or ends, the trigger sets its value.

## Planning at 18:00

At 18:00 the housekeeper plans the next day: from the own times and weekdays of every calendar
trigger it creates `TR:` entries (including the offset, without the random scatter) and an all-day entry **Geplant**. If the day already has
**Geplant**, e.g. because the AI planned it, the housekeeper leaves it alone. The created entries
are ordinary calendar entries: move or delete them in the calendar app as you like.

## Other entries

Anything else is information only and switches nothing.

## Time zone of written entries

Entries the housekeeper writes, at 18:00 or through the AI, carry the time zone from
**Settings**, e.g. `Europe/Berlin`, so the calendar app shows them in that zone. All-day entries
have no time zone.

## When the calendar cannot be read

The entries read last stay in use, and a warning appears on the overview.
