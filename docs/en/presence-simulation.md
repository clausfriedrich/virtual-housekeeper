# Presence simulation

The presence simulation makes the house look lived in: lights go on and off at slightly different
times every day. It is built from **triggers**.

## The main switch

`presence.simulation` is the main switch. Switch it on and off by hand (CCU switch, admin page),
by the AI, or let the calendar do it on holidays (see [Calendar](calendar.md)). It cannot be the
target of a trigger or a camera.

## Triggers

A trigger is a time window in which a variable gets a value. Create it on **Triggers**:

- **Target variable** and **value**; the end value is the opposite for on/off variables.
- **Start and end:** a clock time, sunrise or sunset, each with an offset and a random scatter of
  up to ± the given minutes. If the end lies before the start, the window ends the next day.
- **End as duration:** instead of an end time, choose `duration` and enter the minutes. The window
  then ends that many minutes after the start (after its random scatter), e.g. 30 minutes per
  irrigation zone. A random scatter on the end makes the duration vary by up to ± those minutes.
- **Weekdays** on which the window starts.
- **Random pauses** (optional): on and off phases of random length within the window, e.g. on for
  20 to 60 minutes, then off for 5 to 15 minutes.
- **Only during the presence simulation:** the trigger switches only while
  `presence.simulation` is on.
- **Conditions** (optional): see [Conditions and weather](conditions-and-weather.md).
- **Calendar trigger:** the trigger only runs at the times of its calendar entries, see
  [Calendar](calendar.md).

Random values are drawn anew every day. **Today's switching times** on the Triggers page show
what is planned, the **last actions** what happened.

## Several triggers on one variable

Several triggers and camera assignments may switch the same variable. It is switched off only when
the last of them ends: two overlapping windows keep the light on until the later one ends.

A change by hand (CCU, admin, AI) holds nothing: a trigger that starts or ends afterwards still
sets its value.

## Writing to the CCU

At its start a trigger writes its value to the CCU even if the variable already has it. While it is
switched on, it writes the value again every 10 minutes, so that a CCU program that switches the
variable off after a while does not end it early. This keep-alive appears only at DEBUG in the
operations log, not in the event log. If the variable was changed by hand in between, the
keep-alive leaves it alone.

## Example: evenings in the living room

| Field | Value |
|---|---|
| Name | Living room evening |
| Target variable | `eg.wohnen` |
| Start | Sunset, offset 0, random 15 |
| End | 22:30, random 20 |
| Weekdays | all |
| Pauses | on 30–90 min, off 5–15 min |
| Only during the presence simulation | yes |
