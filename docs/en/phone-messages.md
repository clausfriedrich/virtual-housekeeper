# Messages to the phone

The housekeeper can send a short message to your phone over [Pushover](https://pushover.net) when a
trigger starts, does not start or stops early. You choose per trigger, e.g. for the irrigation but
not for the lights. Reminders of dates, e.g. of the waste collection, are set up under
[Calendar feeds](calendar-feeds.md#reminders), messages about cameras that are gone or covered
under [Cameras](cameras.md#monitoring), those of the automatic simulation under
[Presence](presence.md#automatic-simulation); they use the same access.

## Setup

1. Install the Pushover app on the phone and sign in. Your **user key** is on the
   [dashboard](https://pushover.net/dashboard).
2. [Create an application](https://pushover.net/apps/build), e.g. with the name *Housekeeper*. You get
   its **API token**. The name of the application is the title of the messages.
3. Enter both in the file `.env` next to `docker-compose.yml`:

   ```
   PUSHOVER_TOKEN=API token of the application
   PUSHOVER_USER=your user key
   ```

   `docker-compose.yml` must pass them on. If yours is older than version 0.18.0, add under
   `environment`:

   ```yaml
   PUSHOVER_TOKEN: ${PUSHOVER_TOKEN:-}
   PUSHOVER_USER: ${PUSHOVER_USER:-}
   ```

4. Run `docker compose up -d`, so that the container gets the new values.
5. **Settings** → **Send a test message**. If something is wrong, the page shows the reason.
6. **Triggers** → edit the trigger → tick **Messages to the phone** → **Save trigger**.

If only one of the two values is set, the housekeeper does not start and names the problem in the log.

## The messages

The messages are in German:

| Message | When |
|---|---|
| `BEW Kreis 1 gestartet` | the trigger switched on; once per window, not after every random pause |
| `BEW Kreis 1 ausgefallen: Bedingung nicht erfüllt (garden.irrigation on)` | it did not switch on at its time |
| `BEW Kreis 1 vorzeitig gestoppt: Bedingung nicht mehr erfüllt (garden.rain_enough off)` | it stopped before the planned end |

Other reasons are a stopped simulation, somebody coming home (the light then stays on), a changed trigger,
and a changed or deleted calendar entry.
The planned end sends no message. Saving a trigger while it is running switches it off and on
again, so it reports both.

There is no message if the housekeeper itself was off during the whole window, or if there is no
calendar entry for a calendar trigger. After a restart within a window, "ausgefallen" may come a
second time.

## What goes to Pushover

The messages pass the servers of Pushover. Those of the automatic simulation say that it started, or that it
ended because somebody is at home. Those of triggers hold only the name of the trigger, what happened and
the reason with the condition as written at the trigger, no measured values. Only messages about covered cameras and the test on the
page **Cameras** carry a picture.

## When Pushover cannot be reached

The triggers run as usual; messages are sent separately. A message is tried five times, one minute
apart, then dropped with a warning in the operations log. The phone shows the time of the event, not
of the delivery. Messages that still wait when the housekeeper stops are lost.
