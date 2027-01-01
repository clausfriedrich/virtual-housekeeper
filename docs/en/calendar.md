# Calendar

An iCloud calendar of its own controls the housekeeper. Every entry in it means one of four
things; the **Calendar** page shows the entries with their meaning.

## Setup

1. Create a calendar of its own in iCloud, e.g. *Family*, only for the housekeeper.
2. Create an app-specific password at appleid.apple.com.
3. Set `CALENDAR_USER` (Apple ID), `CALENDAR_PASSWORD` (the app-specific password) and
   `CALENDAR_NAME` (the name of the calendar) and restart.

The calendar is read every 15 minutes, from a week ago to four weeks ahead.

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
`TR: Living room evening` from 19:00 to 21:00.

Instead of `TR:` a **symbol** can stand before the name, e.g. `💧 Irrigation 1`. Choose it for each
trigger on **Triggers**, field **Symbol in the calendar**:

| Symbol | Meant for |
|---|---|
| 💧 | Irrigation |
| 💡 | Light |
| 🪟 | Shutters and blinds |
| 🌡️ or 🔥 | Heating |
| 📷 | Camera |
| 🏠 | Presence simulation |
| 🔌 | Sockets |
| 📻 | Radio |
| ❄️ | Air conditioning, e.g. cooling (for heating there is also 🔥) |

The housekeeper then writes the symbol in the entries it creates; entries that already exist keep
their title. When reading, `TR:` and every symbol of the list are understood, whichever is chosen
for the trigger. The name alone, without a symbol or `TR:`, never plays a trigger, so an
appointment that happens to have the same name switches nothing.

Upper or lower case does not matter. Random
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

All-day trigger entries and unknown trigger names are ignored and shown as a warning. An unknown
name after a symbol that no calendar trigger uses is an ordinary appointment without a warning. The calendar
overrides a change by hand: when an entry starts or ends, the trigger sets its value.

### What actually happened

The calendar itself shows what really ran. The housekeeper adds a sign at the end of the title:

| Title | Meaning | Times of the entry |
|---|---|---|
| `💧 Irrigation 1` | still to come, or running | as planned |
| `💧 Irrigation 1 ✅` | ran to the planned end | as planned |
| `💧 Irrigation 1 ✅`, shorter | started, but stopped early, e.g. because of rain | shortened to the actual end |
| `💧 Irrigation 1 ⏭️` | did not start, e.g. because it had rained | as planned |

The sign is no part of the name: an entry with a sign still plays its trigger, e.g. when you copy
it or move it to another day. If a trigger starts after all, the sign disappears until the end. An
entry is never deleted, and its start is never changed.

An entry is shortened at once when a condition stopped the trigger, because it then stays off. If
it may start again (simulation stopped, trigger changed), the entry is shortened only after its
planned end. If you change the times of the entry in the meantime, your times stay.

The details are added as lines below the entry's notes, which stay as they are, e.g.

```
Planned by the housekeeper on 2026-12-18 18:00.
11:03 started – ga.bewaesserung on: true, garten.regen_ausreichend off: false
11:40 ended early (planned until 12:30): condition no longer met (garten.regen_ausreichend off) – ga.bewaesserung on: true, garten.regen_ausreichend off: true
```

The times are the actual ones, with the random scatter. Each condition is shown with the value it
was tested against (`unknown` if there was none; the condition then counts as fulfilled). Possible lines:

- `started` with the conditions, or `start failed: ...` if the value could not be set
- `not started: condition not met (...)` with the condition that blocked it, or
  `not started: simulation not running` for a trigger marked "only during simulation"
- `ended early (planned until ...)` with the planned end and the reason: `condition no longer met (...)`,
  `simulation stopped` or `trigger changed`
- `ended: calendar entry changed` if you shortened the running entry yourself
- `ended` at the planned end; `(skipped: still held by ...)` if another trigger or camera still holds the variable

Pauses are not noted. After a restart during a running entry, `started` may appear a second time,
and an entry stopped shortly before by a stopped simulation or a changed trigger keeps its planned times.
If the calendar cannot be written, the housekeeper tries again every minute as long as the
entry is among the entries it reads (up to a week back); switching never waits for it.

## Planning at 18:00

At 18:00 the housekeeper plans the next day: from the own times and weekdays of every calendar
trigger it creates trigger entries (including the offset, without the random scatter) and an all-day entry **Geplant**. If the day already has
**Geplant**, e.g. because the AI planned it, the housekeeper leaves it alone. If the end of a trigger
lies before its start only because of the season (e.g. sunset +60 min to 22:30 in June), it gets no
entry for that day, and **Triggers** lists it as a problem on the day itself. The created entries
are ordinary calendar entries: move or delete them in the calendar app as you like.

### Duration by temperature

A calendar trigger can adjust the length of its entry to the weather, e.g. to water longer on hot
days. Tick **Adjust the duration to the temperature** at the trigger on **Triggers** (off by
default) and enter:

| Field | Meaning | Example |
|---|---|---|
| Base | temperature at which the normal duration (start to end) applies | 20 °C |
| Percent per degree | longer per degree above the base, shorter per degree below, in percent of the normal duration | 5 |
| Shortest | never shorter, however cold it is | 45 min |
| Longest | never longer, however hot it is | 150 min |

What counts is the highest temperature Open-Meteo forecasts for the next day when the housekeeper
plans it at 18:00. With the example and a normal duration of 90 minutes:

| Forecast | Duration |
|---|---|
| 10 °C | 45 min (−50 %) |
| 20 °C | 90 min |
| 24 °C | 108 min (+20 %) |
| 34 °C | 150 min (+70 % would be 153, limited to the longest duration) |

- Only the entry changes, never the trigger. The start stays, the end moves. The entry's notes give
  the reason, e.g. `Duration 108 min instead of 90 min: up to 24 °C forecast, +20 % (5 % per degree
  from 20 °C).`
- Whether the trigger runs at all is still up to its conditions, e.g. the rain. Rain does not
  change the duration.
- Without a forecast the normal duration applies; this is noted in the entry, too.
- Entries created by hand or by the AI keep their times, and a later change of the forecast does
  not change an entry that is already planned.
- With several zones one after the other, leave enough time between their starts for the longest
  duration, as the starts do not move.

## Other entries

Anything else is information only and switches nothing.

## Time zone of written entries

Entries the housekeeper writes, at 18:00 or through the AI, carry the time zone from
**Settings**, e.g. `Europe/Berlin`, so the calendar app shows them in that zone. All-day entries
have no time zone.

## When the calendar cannot be read

The entries read last stay in use, and a warning appears on the overview.

## Further calendars

Other calendars of the same account (e.g. a shared family calendar or a work calendar) can be
given to the AI, for example so that it sums up the appointments in a daily briefing. They switch
nothing in the housekeeper and are kept apart from the calendar above: the AI reaches them with
tools of their own, and they do not appear on the **Calendar** page.

Name them in the Compose file, each group a list separated by commas:

| Variable | The AI may |
|---|---|
| `CALENDAR_EXTRA_READ` | read only |
| `CALENDAR_EXTRA_WRITE` | read, create and change entries, not delete |
| `CALENDAR_EXTRA_DELETE` | read, create, change and delete entries |

They use the login of `CALENDAR_USER` and `CALENDAR_PASSWORD`. A calendar may be named only once,
and not the calendar that controls the housekeeper. The AI reads the days it asks for, from four
weeks ago to four weeks ahead.

When the AI changes an entry, only its title, description or times are replaced; place, alarms,
attendees and everything else stay as they were. Entries the AI creates say so in their
description. Repeating events can be read, but not changed or deleted by the AI.

If a further calendar cannot be read (e.g. the login is refused), the answer names it as not
readable, so that a briefing does not report it as free.
