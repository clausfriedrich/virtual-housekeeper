# Calendar feeds

Many calendars are offered under an internet address, e.g. waste collection, school holidays or the
matches of a club. On the page **Calendar feeds** you enter as many of them as you like and decide for
each one what happens with its entries. They switch nothing: only the [calendar](calendar.md) that
controls the housekeeper does.

## Adding a calendar

1. Look for a link to subscribe to the calendar (often called *ICS*, *iCal*, *webcal* or *subscribe*)
   and copy its address. The address must give the calendar itself, not a web page.
2. **Calendar feeds** → **New calendar**: enter a name and the address (`https://`, `http://` or
   `webcal://`).
3. Tick what the calendar is used for, then **Add**.

| Setting | Meaning |
|---|---|
| Show the next dates on the overview | The section **Upcoming dates** on the overview shows the next 14 days. The overview can be read without login in the home network |
| The AI may read the entries | The AI gets the entries over MCP (`list_calendar_feed_entries`), if MCP access is on |
| Send a reminder to the phone | One message over [Pushover](phone-messages.md) for the entries that begin on a day |
| When, Time | On the day itself or up to 7 days before, and at what time. Default: the day before at 18:00 |

Nothing is ticked at first.

**Anyone who knows the address can read the calendar**, and the one for the waste collection may reveal
where you live. The housekeeper keeps it in its data directory (`calendar-feeds.json`), shows it only in
the edit form and gives it neither to the AI nor to the log.

## Reminders

The messages are in German, e.g. `Abfall morgen: Restmüll, Papier`. An entry with a time gets the time
in front. An entry of several days, such as holidays, is reported only for its first day. Without
entries there is no message.

If the housekeeper is off at the time of the reminder or could not read the calendar yet, the message
follows as soon as possible on the same day. If you enter a time that has already passed today, the first
reminder comes tomorrow. The name of the calendar and the titles pass the servers of Pushover.

## Reading

Each calendar is read every 6 hours, **Read now** does it at once. If it cannot be read, the page shows
why, it is tried again every 30 minutes, and the entries read last stay in use until the housekeeper is
restarted. After a day without success a warning appears, without the name of the calendar.

Repeating entries, exceptions and moved dates are taken into account. Entries are available from 31 days
ago to a year ahead. Calendars that need a login are not supported.
