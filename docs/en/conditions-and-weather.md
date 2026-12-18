# Conditions and weather

## Conditions

A trigger can have conditions, one per line on the Triggers page. All must be fulfilled.

| Condition | Meaning |
|---|---|
| `garten.regen_ausreichend off` | An on/off variable is off (`on` for on) |
| `temperatur.aussen < 5` | A number variable is below 5 (`>` for above) |
| `historian:32 min 24h < 5` | The minimum of CCU-Historian data point 32 over the last 24 hours is below 5 (`min`, `max` or `mean`) |

Conditions are checked before the trigger switches on and while it runs. If one is not fulfilled,
the trigger does not start, or it ends early and stays off for the rest of the window.

A value that is not known (empty, CCU-Historian not configured or not reachable) counts as
fulfilled: the trigger runs as planned. The CCU-Historian needs `HISTORIAN_MCP_URL`.

You need not look up the data point number: below the conditions, "Add a CCU-Historian condition"
suggests the data points while you type part of the name, room or id. Choose one, set min, max or
mean, the hours, `<` or `>` and the number; on saving, the line is added to the conditions. Below
the text field, the names of the data points used in the conditions are shown.

## Weather and rain logic

With `LOCATION_LATITUDE` and `LOCATION_LONGITUDE` set, the housekeeper asks Open-Meteo for the
forecast once an hour. The **Weather** page shows yesterday, today and the next two days.

The rain logic sets one on/off variable of your choice, e.g. `garten.regen_ausreichend`:

- **on** if the rain of yesterday plus the forecast rain of today reaches the threshold, or if the
  weather station has measured at least the threshold today;
- **off** otherwise, also if Open-Meteo cannot be reached.

Set it up on **Weather**: the rain variable, the threshold in mm and, optionally, the weather
station variable (a number variable with today's rain in mm, filled by a CCU program).

## Example: irrigation

1. Variables: `garten.bewaesserung` (on/off, the day status), `garten.regen_ausreichend` (on/off,
   for the rain logic) and one variable per zone, e.g. `garten.zone1`.
2. Day status in Settings → Calendar: `Bewässerung aktiv = garten.bewaesserung`.
3. Weather page: rain variable `garten.regen_ausreichend`, threshold e.g. 5 mm.
4. One trigger per zone with its own times, one after the other, with the conditions

   ```
   garten.bewaesserung on
   garten.regen_ausreichend off
   ```

5. An all-day entry **Bewässerung aktiv** in the calendar for the days with irrigation.

The trigger then waters as planned, does not start when enough rain is expected or has fallen, and
stops when the weather station measures enough rain. Without Open-Meteo and without a weather
station it simply runs.
