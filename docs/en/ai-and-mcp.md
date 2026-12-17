# AI and MCP

Claude reaches the housekeeper over MCP. Everything is off until you allow it in **Settings**:

| Switch | Allows |
|---|---|
| The AI may use the variable tools over MCP | Reading variables, triggers and the simulation status; setting variables with "AI may set" |
| The AI may write to the calendar | Creating, moving and deleting calendar entries |
| The AI may read the log files over MCP | The tool `get_logs` (operations log, event log, camera log) |

On **Variables**, tick **AI may set** for each variable the AI may change. Starting and stopping
the simulation needs it on `presence.simulation`. Secret variables can never be released.

## What the AI can do

- Show variables, triggers and today's plan.
- Start and stop the presence simulation.
- Plan a day in the calendar: it writes `TR:` entries and the marker **Geplant**, so that the
  housekeeper does not plan that day itself. Entries written by the AI are marked as such.
- Read the logs to find the cause of an error together with you.
- If configured: read further calendars and write in them where allowed
  ([Calendar](calendar.md)), read the inbox without changing it ([Mail](mail.md)), and read
  the birthdays and anniversaries of the contacts ([Birthdays and anniversaries](contacts.md)).

The AI cannot change the switches in Settings and cannot edit triggers.
