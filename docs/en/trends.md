# Trends

Trend tiles are small charts on the overview, below the four tiles on top: for example the
temperature of the kitchen over the last 48 hours as a line, or the rain forecast for the next 48
hours as bars. No tile is built in; you add them on the **Trends** page.

## A tile

| Field | Meaning |
|---|---|
| Title | Shown on the tile |
| Source | **CCU-Historian** (archived values) or one of the **Open-Meteo forecasts** (see below) |
| CCU-Historian data point | Type part of the name, room or id and choose the data point from the list (from the CCU-Historian, refreshed every hour). Its id can still be typed by hand. |
| Chart | **Line**, **Line with min/max band** or **Bars** |
| Past | How far back from now, e.g. `48h` or `7d` (Open-Meteo: at most 7 days); empty: no past |
| Forecast | How far ahead, e.g. `48h` (only Open-Meteo, at most 48 h); empty: no forecast |
| Interval | Width of one value: `15m`, `1h`, `1d`; at most 400 values per chart |
| Value | `mean`, `min`, `max` or `delta` (increase of a meter, e.g. a rain counter) for the CCU-Historian; for forecasts see below |
| Unit, decimals | How the numbers are shown. A forecast without a unit gets its own. |
| Order | Position among the trend tiles |
| Group | Trends with the same group share one tile; empty: an own tile |

The big number shows the latest value, for a forecast the one of the current interval; for `delta`
and `sum` it shows the total of the period. With past and forecast it shows two totals, e.g.
`3.2 / 5.0 mm`: until now and from now on. The current hour counts in both.
Below it are the lowest and highest value of the chart. Dotted lines mark midnight. Intervals
without values stay empty.

## Forecasts

Open-Meteo gives these values per hour, for at most 48 hours ahead and 7 days back:

| Forecast | Unit | Value | Meaning |
|---|---|---|---|
| Rain | mm | `sum` | Rain, showers and snow |
| Rain probability | % | `mean`, `min`, `max` | Probability of more than 0.1 mm in the hour |
| Temperature | °C | `mean`, `min`, `max` | 2 m above ground, at the full hour |
| Wind | km/h | `mean`, `min`, `max` | Wind speed 10 m above ground, at the full hour |
| Gusts | km/h | `mean`, `min`, `max` | Highest gusts of the hour, 10 m above ground |
| Solar radiation | W/m² | `mean`, `min`, `max` | Mean radiation on a horizontal surface |
| Evapotranspiration | mm | `sum` | Water a well watered lawn loses (reference evapotranspiration ET₀, FAO-56); commonly used to estimate irrigation |

With the interval `1h`, `mean`, `min` and `max` are the same. They differ with a wider interval,
e.g. `max` for the highest gusts in `3h`.

With **Past** and **Forecast** filled in, the trend runs on without a break, and a line marks the
current time. The past part shows what Open-Meteo calculated for these hours, over the same period as a CCU-Historian tile. These are archived forecasts for the location,
not measurements, and not the forecast as it was two days before.

## Several trends in one tile

Give trends the same **Group**, e.g. `Rain` for the measured rain and the rain forecast. They then
share one wider tile with the group as title, at the position of the first of them; **Order** also
sorts them within the tile. Each trend keeps its number, period and lowest and highest value.

- Trends with the same unit share one chart on one time axis, each in its own colour (at most four
  per chart). Totals and bars also need the same interval, because mm per hour and mm per day do not
  compare.
- All charts of a tile show the same period, from the earliest start to the latest end of its trends.
  Where a trend has no values, its chart stays empty.
- Other units, and trends without a unit, get their own chart below in the same tile.
- If a tile shows both past values and a forecast, a line in every chart marks the current time. In the current
  hour the measured and the forecast rain stand side by side.
- A group with only one trend looks like a tile of its own, with the title of the trend.

## Examples

- Kitchen temperature: source CCU-Historian, id of the sensor, chart line, past `48h`, interval
  `1h`, value `mean`, unit `°C`.
- Rain forecast: source Open-Meteo, chart bars, forecast `48h`, interval `1h`, value `sum`, unit
  `mm`.
- Temperature, measured and forecast in one chart: a tile with source CCU-Historian (temperature of
  the weather station), chart line, past `48h`, value `mean`; a second one with source Open-Meteo
  temperature forecast, chart line, forecast `48h`, value `mean`. Both with interval `1h`, unit `°C`
  and the group `Temperature`.
- Compare forecast and measurement: two tiles with past `48h` and the same interval, unit and group, one
  with source CCU-Historian and one with the matching Open-Meteo forecast. With forecast `48h` in the
  second one it also shows what is ahead.
- Wind: in the same way, unit `km/h`, with the Open-Meteo wind and gusts forecasts in one group.
- Rain measured by a HomeMatic weather station: source CCU-Historian, id of its rain counter, chart
  bars, past `48h`, interval `1h`, value `delta`, unit `mm`. The station must be archived by the
  CCU-Historian.

## Where the values come from

Values of the CCU-Historian (`HISTORIAN_MCP_URL`) are fetched every 10 minutes and right after a
tile was saved; the overview only shows what was fetched and never waits for the CCU-Historian.
Values older than 30 minutes are not shown. The forecasts come from the hourly Open-Meteo
fetch of the weather (needs `LOCATION_LATITUDE` and `LOCATION_LONGITUDE`). A tile without current
values shows a grey dot and the reason.

The tiles are stored in `trends.json` in the data directory.
