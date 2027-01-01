# Help

The virtual housekeeper switches **variables** at the right times: by triggers, by a calendar, by
camera events, by the weather and by the AI (Claude over MCP). The housekeeper never switches a
device itself. Variables that are sent to the CCU become CCU system variables, and your CCU
programs switch the lights, shutters or valves.

**Basic rule:** planned triggers simply run. Everything else (calendar, conditions, weather,
CCU-Historian) is optional. If extra information cannot be reached, a trigger runs as it was
planned.

## Contents

- [Getting started](getting-started.md): first setup, variables, the CCU program
- [Presence simulation](presence-simulation.md): triggers, random times and pauses, holiday
- [Presence](presence.md): whether anybody is at home, by phones, motion and doors
- [Calendar](calendar.md): day status, trigger entries, planning at 18:00
- [Calendar feeds](calendar-feeds.md): calendars from an address, e.g. waste collection, with reminders
- [Conditions and weather](conditions-and-weather.md): conditions, CCU-Historian values, rain logic, irrigation
- [Messages to the phone](phone-messages.md): when a trigger starts, does not start or stops early
- [Air conditioners](climate.md): state from Sensibo, as a condition, and switched by triggers
- [Radio](radio.md): internet radio on Sonos speakers, played by triggers during the presence simulation
- [Trends](trends.md): small charts on the overview
- [Cameras](cameras.md): variables from camera events
- [Mail](mail.md): reading the inbox for the AI
- [Birthdays and anniversaries](contacts.md): dates from the contacts for the AI
- [News](news.md): news feeds, collected for the AI
- [AI and MCP](ai-and-mcp.md): what the AI may do and how to allow it
- [Overview, status and logs](monitoring.md): what the pages show, warnings, log files

## The pages at a glance

| Page | What it is for |
|---|---|
| Overview | Presence, simulation, weather, trend charts, calendar of three days, today's plan and warnings; readable without login |
| Start | Version, MCP access, CCU connection |
| Variables | All variables, which the AI may set and which go to the CCU; own variables |
| Calendar | The calendar entries and what each means; new entries from presets |
| Calendar feeds | Calendars from an address (ICS), e.g. waste collection; what each is used for |
| Weather | Forecast, rain balance, settings of the rain logic |
| Trends | The trend tiles of the overview: small charts of CCU-Historian values and the rain forecast |
| Triggers | The triggers, today's switching times, the last actions |
| Presence | Whether anybody is at home and why; phones, motion sensors, outer doors |
| Cameras | Cameras, camera types, which variable an event sets, and the monitoring for outages and covered lenses |
| Radio | Sonos speakers with their state, radio stations to listen to, quiet hours and limits |
| News | The news feeds for the AI and their state; article texts and cleanup of the database |
| Settings | Switches for the AI, day status names, time zone, test message to the phone |
| Event log | Every change of a variable, per day |

The bar on top of the admin pages shows the connections to the CCU, the CCU-Historian and
Open-Meteo (green: fine, yellow: warning, red: down, grey: not configured) and the number of open
warnings. On a phone the menu opens with the **Menu** button.
