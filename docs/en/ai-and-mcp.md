# AI and MCP

Claude reaches the housekeeper over MCP. Everything is off until you allow it in **Settings**:

| Switch | Allows |
|---|---|
| The AI may use the variable tools over MCP | Reading variables, triggers and the simulation status; with write access also setting variables with "AI may set" |
| The AI may write to the calendar | Creating, moving and deleting calendar entries (with write access) |
| The AI may read the log files over MCP | The tool `get_logs` (operations log, event log, camera log, values of the camera pictures) |

### Write access for 24 hours

Everything that changes something (setting variables, starting and stopping the simulation,
creating, moving and deleting calendar entries, also in further calendars) additionally needs
**Write access for the AI** at the top of **Settings**. **Switch on for 24 hours** allows it; after
24 hours it switches off by itself, also across a restart of the housekeeper. **Switch off now**
ends it early, **Again 24 hours from now** extends it. Reading is not affected. Switching off MCP
access also ends the write access. Both changes are recorded in the event log
(`ai_write_granted`, `ai_write_revoked`), and the admin start page shows the state.

The switches above still apply on top: a variable needs **AI may set**, the calendar needs **The AI
may write to the calendar**.

On **Variables**, tick **AI may set** for each variable the AI may change. Starting and stopping
the simulation needs it on `presence.simulation`. Secret variables can never be released.

## What the AI can do

- Show variables, triggers and today's plan.
- Start and stop the presence simulation.
- Plan a day in the calendar: it writes trigger entries and the marker **Geplant**, so that the
  housekeeper does not plan that day itself. Entries written by the AI are marked as such.
- Read the logs to find the cause of an error together with you.
- If configured: read further calendars and write in them where allowed
  ([Calendar](calendar.md)), read the inbox without changing it ([Mail](mail.md)), and read
  the birthdays and anniversaries of the contacts ([Birthdays and anniversaries](contacts.md)).
- Read the calendar feeds released to it, e.g. waste collection or school holidays
  ([Calendar feeds](calendar-feeds.md)).
- If configured: read the state of the air conditioners ([Air conditioners](climate.md)); it cannot switch them.
- See the speakers and radio stations, and start or stop [radio](radio.md). Starting and stopping needs write access
  for the AI **and** "The AI may start and stop radio here" on the speaker. Triggers stay as they are.
- Search the archive of news and read the articles, e.g. for an overview ([News](news.md)).

The AI cannot change the switches in Settings and cannot edit triggers.
