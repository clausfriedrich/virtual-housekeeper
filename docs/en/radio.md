# Radio

The housekeeper can play internet radio on **Sonos** speakers. It talks to them directly in the home
network, without the cloud and without a Sonos account.

Triggers play it, e.g. during the presence simulation, so that the house is not only lit but also heard. The AI can
start and stop it on speakers you release for it.

## Setup

1. Give each speaker a **fixed IP address** in your router.
2. In the Sonos app for iOS or Android, **UPnP** must be on under the account symbol, *Privacy & Security*,
   *Connection security*. It is on by default.
3. On the page **Radio**, add each speaker with room, IP address and the volume for radio. The table then
   shows model, state, volume and group.
4. Add your stations with name and stream address. The address must be the one of the stream itself
   (`http://` or `https://`), not of the web page of the station.
5. **Listen** plays a station for 30 seconds on the chosen speaker.

A speaker shown as "not reachable" has no power, has another IP address, or port 1400 is blocked between
the housekeeper and the speaker, e.g. by a firewall or because the speakers are in another network. The
speaker fetches the stream itself, so it needs internet access.

## Radio by triggers

On the page **Triggers** choose **Sonos** as the target of a trigger. The target appears once there is a speaker.

- **Speakers** and **stations:** tick those that may be used. For each window one of each is drawn. Every
  speaker has its own volume for this trigger.
- **How often:** on which share of its days the trigger plays at all, e.g. 60 %. Today's table says when there is
  no radio today for that reason. A calendar trigger plays at every entry.
- **Random times:** use the random scatter of start and end. Example: start 08:00 ± 60 min and a duration of
  45 ± 15 min plays for 30 to 60 minutes, beginning between 7 and 9 o'clock.
- **Only during the presence simulation:** with this tick, radio plays only while the simulation runs and stops
  when it stops. Without it, the trigger plays by its times alone, e.g. as an alarm clock, and the end of the
  simulation does not touch it. Radio started by the AI also stops with the simulation. If you switch the
  simulation off by setting the variable, that takes up to 10 seconds.
- Times, speaker and station are drawn once a day. A restart does not change them, and a window that is still
  running goes on.

What happens in special cases:

| Case | Result |
|---|---|
| Something else plays on the drawn speaker | the window is skipped |
| The speaker is not reachable | another ticked speaker is taken; without one the window is skipped |
| The window begins in the quiet hours | the window is skipped |
| Somebody presses stop or chooses something else | the radio stays off for the rest of the window |

With **CCU** as a second target the variable has its value while the radio plays. Sonos and Sensibo in one
trigger, and random pauses, are not possible.

## Radio by the AI

With MCP access on, Claude can list speakers and stations. It can start and stop radio only if both are on:

1. **write access for the AI** in the Settings, which ends after 24 hours,
2. **"The AI may start and stop radio here"** on the speaker. In a group all its rooms need it.

The limits below apply. The AI can change neither speakers, stations, limits nor triggers.

## What happens when radio plays

- A speaker is used only while it is **silent**. If something else is playing, it is left alone.
- The volume and the chosen source are remembered and put back afterwards. In a queue the track is chosen
  again, but not the position within it. Sources controlled from outside, such as Spotify Connect or
  AirPlay, and queues in the cloud cannot be put back.
- If somebody chooses something else on the speaker meanwhile, or changes the volume, that stays as it is.
- The speaker also gets a **sleep timer** that ends one minute later than planned. It stops the radio even
  if the housekeeper is off. A sleep timer that was set in the Sonos app is replaced.
- After a restart, the housekeeper stops what it had started and puts the volume back, except for a trigger whose
  window is still running.
- If a speaker is not reachable at the end, stopping is tried again every 30 seconds, for up to 12 hours.

## Groups and stereo pairs

A stereo pair is one speaker; enter the address of either one. In a group the station plays in **all** its
rooms, also in those a trigger has not ticked. Each room gets the volume entered for it, or that of the chosen speaker, and its old volume
afterwards. The housekeeper does not change groups.

## Limits

They apply to everything the housekeeper plays:

| Limit | Start value |
|---|---|
| Quiet hours: nothing starts, and what is playing is stopped | 22:30 to 06:30 |
| Highest volume | 25 |
| Longest time | 120 min |

## Event log

The group `radio` shows each start and stop with room and station, what was skipped or failed and why, and
speakers that were not reachable when the housekeeper started.

Sonos does not document this interface officially, so an update of the speakers may change it.
