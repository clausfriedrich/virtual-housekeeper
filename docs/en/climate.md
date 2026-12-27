# Air conditioners

The housekeeper reads the state of your air conditioners from **Sensibo**. It only reads: it cannot
switch them or change anything in Sensibo.

## Setup

1. Create an API key at [home.sensibo.com/me/api](https://home.sensibo.com/me/api).
2. Enter it in the file `.env` next to `docker-compose.yml`:

   ```
   SENSIBO_API_KEY=your key
   ```

   The key gives full control of your Sensibo account, Sensibo documents no read-only key. Keep it
   secret; you can delete it on the same page.
3. `docker-compose.yml` must pass it on. If yours is older than version 0.21.0, add under
   `environment`:

   ```yaml
   SENSIBO_API_KEY: ${SENSIBO_API_KEY:-}
   ```

4. Run `docker compose up -d`.

## Overview

The overview shows one tile per device with the room temperature. The dot is green while the air
conditioner is on. Below are mode, target temperature and humidity. Like the rest of the overview, the
tiles, including the room names, are readable without login in the home network.

- The state is read every 5 minutes, so a change can take that long to appear.
- It is the state that Sensibo reports.
- If a room sensor is the main sensor of the device in Sensibo, its values are shown.

## Conditions

Triggers can use the values, one condition per line on the Triggers page:

| Condition | Meaning |
|---|---|
| `climate:Wohnzimmer temp > 26` | the room is warmer than 26 °C (`<` for colder) |
| `climate:Wohnzimmer humidity > 60` | the humidity of the room is above 60 % |
| `climate:Wohnzimmer power off` | the air conditioner is off (`on` for on) |

Instead of `Wohnzimmer` write the name of the room as in the Sensibo app; it may contain spaces, upper and
lower case do not matter. The name is not checked when you save, so compare it with the tile.

A value that is not known counts as fulfilled, so the trigger runs as planned. This is the case if

- Sensibo has not been readable for 16 minutes,
- the device is offline,
- there is no room with this name, or several.

## Claude

With MCP access switched on in **Settings**, the tool `get_climate_status` gives Claude the same values.
