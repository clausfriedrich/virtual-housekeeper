# Air conditioners

The housekeeper reads the state of your air conditioners from **Sensibo**, and triggers can switch them.
It switches a device only for a trigger that has it as target.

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

## Switching with a trigger

On the page **Triggers** choose the targets of a trigger: **CCU** (a variable), **Sensibo** (an air
conditioner) or both.

- **At the start** the device is switched on with the mode, fan level and target temperature you set.
  "What your devices offer" lists the possible values; others are refused on saving.
- **At the end** it is either switched off, or it **runs on**: it changes to fan-only mode for the given
  minutes and is then switched off. The same happens if the trigger ends early, e.g. because a condition is
  no longer met.
- Weekdays, times, conditions and the calendar work as for other triggers. Random pauses are not possible.

### Both targets: recording the running time

With both targets the variable follows the device and not the plan:

- It gets its value once Sensibo has switched the device on.
- It gets its end value when the run-on starts. The run-on does not count as running time.
- If you switch the device off by hand, the variable follows with the next reading, after up to 5 minutes.
- While Sensibo is not reachable it keeps its last value, so the running time is then not exact.

Only the time within the trigger is recorded, not when you switch the device on yourself at other times. For
a record over time, the variable must be sent to the CCU and archived there, e.g. by the CCU-Historian.

### Good to know

- **By hand:** a device you switch off stays off until the next start of a trigger. A device you set to
  another mode during the run-on is left on. If you only change the temperature, the trigger still ends it.
- **Failures:** a command that fails is repeated until it works, switching off for up to 12 hours. After three
  attempts it is shown under "Last actions" and, with messages to the phone switched on for the trigger, reported.
- **Without internet** the housekeeper cannot switch the device off, because Sensibo works over its cloud.
  The same applies while the housekeeper itself is off; it catches up after its start.
- **Two triggers for one device** should not overlap: the later one takes over, and at its end the device goes
  off even if the earlier window still runs.
- Do not use the condition `climate:... power off` for the device the trigger switches: it would end itself.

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

With MCP access switched on in **Settings**, the tool `get_climate_status` gives Claude the same values. It cannot switch a device.
