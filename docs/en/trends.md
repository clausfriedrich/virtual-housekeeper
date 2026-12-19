# Trends

Trend tiles are small charts on the overview, below the four tiles on top: for example the
temperature of the kitchen over the last 48 hours as a line, or the rain forecast for the next 48
hours as bars. No tile is built in; you add them on the **Trends** page.

## A tile

| Field | Meaning |
|---|---|
| Title | Shown on the tile |
| Source | **CCU-Historian** (archived values) or **Open-Meteo rain forecast** |
| CCU-Historian data point | Type part of the name, room or id and choose the data point from the list (from the CCU-Historian, refreshed every hour). Its id can still be typed by hand. |
| Chart | **Line**, **Line with min/max band** or **Bars** |
| Period | `48h` or `7d` back from now (CCU-Historian), `next48h` ahead (Open-Meteo, at most 48 h) |
| Interval | Width of one value: `15m`, `1h`, `1d`; at most 400 values per chart |
| Value | `mean`, `min`, `max` or `delta` (increase of a meter, e.g. a rain counter) for the CCU-Historian; `sum` for Open-Meteo |
| Unit, decimals | How the numbers are shown |
| Order | Position among the trend tiles |

The big number shows the latest value; for `delta` and `sum` it shows the total of the period.
Below it are the lowest and highest value of the chart. Dotted lines mark midnight. Intervals
without values stay empty.

## Examples

- Kitchen temperature: source CCU-Historian, id of the sensor, chart line, period `48h`, interval
  `1h`, value `mean`, unit `°C`.
- Rain forecast: source Open-Meteo, chart bars, period `next48h`, interval `1h`, value `sum`, unit
  `mm`.
- Rain measured by a HomeMatic weather station: source CCU-Historian, id of its rain counter, chart
  bars, period `48h`, interval `1h`, value `delta`, unit `mm`. The station must be archived by the
  CCU-Historian.

## Where the values come from

Values of the CCU-Historian (`HISTORIAN_MCP_URL`) are fetched every 10 minutes and right after a
tile was saved; the overview only shows what was fetched and never waits for the CCU-Historian.
Values older than 30 minutes are not shown. The rain forecast comes from the hourly Open-Meteo
fetch of the weather (needs `LOCATION_LATITUDE` and `LOCATION_LONGITUDE`). A tile without current
values shows a grey dot and the reason.

The tiles are stored in `trends.json` in the data directory.
