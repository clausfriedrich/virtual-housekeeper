# Conditions and weather

## Conditions

A trigger can have conditions, one per line on the Triggers page. All must be fulfilled.

| Condition | Meaning |
|---|---|
| `garten.regen_ausreichend off` | An on/off variable is off (`on` for on) |
| `temperatur.aussen < 5` | A number variable is below 5 (`>` for above) |
| `historian:32 min 24h < 5` | The minimum of CCU-Historian data point 32 over the last 24 hours is below 5 (`min`, `max` or `mean`) |
| `historian:1293 delta 7d < 10` | The counter with data point 1293 rose by less than 10 over the last 7 days, e.g. a rain counter in mm (see "Rain of the last 7 days") |
| `weather:temp_max > 28` | The Open-Meteo forecast: today's highest temperature is above 28 °C (see below) |
| `climate:Wohnzimmer temp > 26` | An air conditioner from Sensibo: the room is warmer than 26 °C (see [Air conditioners](climate.md)) |

Conditions are checked before the trigger switches on and while it runs. If one is not fulfilled,
the trigger does not start, or it ends early and stays off for the rest of the window.

A value that is not known (empty, CCU-Historian, Open-Meteo or Sensibo not configured or not reachable)
counts as fulfilled: the trigger runs as planned. The CCU-Historian needs `HISTORIAN_MCP_URL`.

You need not look up the data point number: below the conditions, "Add a CCU-Historian condition"
suggests the data points while you type part of the name, room or id. Choose one, set min, max,
mean or the increase of a counter, the period (`24h` or `7d`, at most 31 days), `<` or `>` and the number; on saving, the line is added to the conditions. Below
the text field, the names of the data points used in the conditions are shown.

## Weather and rain logic

With `LOCATION_LATITUDE` and `LOCATION_LONGITUDE` set, the housekeeper asks Open-Meteo for the
forecast once an hour. The **Weather** page shows yesterday, today and the next two days.

The rain logic sets one on/off variable of your choice, e.g. `garten.regen_ausreichend`:

- **on** if the rain of yesterday and today together reaches the threshold;
- **off** otherwise, also if there is neither a forecast nor a measured value.

How the rain is added up:

| | Yesterday | Today |
|---|---|---|
| Without a weather station | Open-Meteo | Open-Meteo forecast for the whole day |
| With a weather station | measured | measured until now, plus the Open-Meteo forecast for the rest of the day |

So nothing counts twice, and forecast rain that does not fall drops out of the sum during the day.
The current hour counts in proportion to the minutes left.

- A station value that is missing is replaced by Open-Meteo, separately for yesterday and today.
  This also happens if the housekeeper has not reached the CCU for 15 minutes.
- If Open-Meteo cannot be reached (or its values are older than 6 hours), only measured rain counts.

Set it up on **Weather**: the rain variable, the threshold in mm and, optionally, two weather
station variables (number variables, filled by the CCU): **rain today** and **rain yesterday**, in
mm. The page shows each part of the sum and where it comes from.

The CCU must move the rain from today to yesterday at **midnight**. If it does so later, e.g. at
7:00, the sum is wrong between midnight and that time.

## Weather conditions

Besides the rain logic, triggers can use values of the Open-Meteo forecast directly:

| Condition | Value |
|---|---|
| `weather:temp_max > 28` | highest temperature forecast for today, °C |
| `weather:temp_min < 0` | lowest temperature forecast for today, °C |
| `weather:wind < 20` | wind speed (10 m) forecast for the current hour, km/h |
| `weather:gusts < 40` | highest gusts (10 m) forecast within the current hour, km/h |

Like all conditions they are checked before the trigger switches on and while it runs; the wind
is the value of the hour in which this happens. The **Weather** page shows the current values and
the highest wind and gusts per day. If Open-Meteo cannot be reached (or its values are older than
6 hours), the value is not known and the trigger runs as planned.

## Rain of the last 7 days

A weather station with a rain counter (`RAIN_COUNTER`, a running total in mm) gives the rain of any
period: the increase of the counter. As a condition for irrigation:

```
historian:1293 delta 7d < 10
```

The trigger then runs only if less than 10 mm fell in the last 7 days; 1293 stands for the data
point of your rain counter. Seven days means the last 168 hours up to now, not calendar days. The
CCU-Historian takes care of overflows and resets of the counter.

- Only measured rain counts, no forecast. Combine it with the rain logic if expected rain is to count too.
- If the counter has been recorded for less than 7 days, the sum covers only the recorded time and is
  too low.
- The value is fetched every 10 minutes. If there is none at all for the period, or the CCU-Historian
  has not been reachable for 30 minutes, the condition counts as fulfilled and the trigger runs.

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
stops when measured and still expected rain reach the threshold. Without Open-Meteo and without a weather
station it simply runs.

Add `weather:wind < 20` so that it does not water in strong wind, and a second trigger with
`weather:temp_max > 28` for extra water on hot days. With calendar triggers, the duration can instead
follow the temperature by itself, see [Duration by temperature](calendar.md#duration-by-temperature).
