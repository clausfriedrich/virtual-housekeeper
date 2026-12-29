# Radio

The housekeeper can play internet radio on **Sonos** speakers. It talks to them directly in the home
network, without the cloud and without a Sonos account.

So far you enter speakers and stations here and listen to them. Triggers and the AI cannot play radio yet.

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

## What happens when radio plays

- A speaker is used only while it is **silent**. If something else is playing, it is left alone.
- The volume and the chosen source are remembered and put back afterwards. In a queue the track is chosen
  again, but not the position within it. Sources controlled from outside, such as Spotify Connect or
  AirPlay, and queues in the cloud cannot be put back.
- If somebody chooses something else on the speaker meanwhile, or changes the volume, that stays as it is.
- The speaker also gets a **sleep timer** that ends one minute later than planned. It stops the radio even
  if the housekeeper is off. A sleep timer that was set in the Sonos app is replaced.
- After a restart, the housekeeper stops what it had started and puts the volume back.
- If a speaker is not reachable at the end, stopping is tried again every 30 seconds, for up to 12 hours.

## Groups and stereo pairs

A stereo pair is one speaker; enter the address of either one. In a group the station plays in **all** its
rooms. Each room gets the volume entered for it, or that of the chosen speaker, and its old volume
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
