# Birthdays and anniversaries

The AI can read the birthdays and anniversaries of your contacts, for example to name them in a
daily briefing. The housekeeper reads the contacts over CardDAV (iCloud) and only reads: it changes
nothing in the contacts. Of each contact it hands out only the name and the dates; addresses, phone
numbers, mail addresses and notes are never handed out.

## Setup

Set in the Compose file and restart:

| Variable | Meaning |
|---|---|
| `CONTACTS_DATES` | `true` switches it on. Off by default |
| `CONTACTS_URL` | CardDAV server, default `https://contacts.icloud.com` |

The contacts use the login of the calendar (`CALENDAR_USER` and `CALENDAR_PASSWORD`, for iCloud
an app-specific password), so the calendar must be set up too. All address books of the account
are read.

## What the AI gets

The tool `list_birthdays_and_anniversaries` gives the dates of a period of at most 12 months,
sorted by day. Each entry has:

- the day and the name of the contact,
- the type: birthday or anniversary,
- for anniversaries the label as written in the contact (Apple's own label is `Anniversary`;
  your own labels, e.g. "Kennengelernt", come as written),
- if the year is known, the year and the age reached (birthdays) or the years since
  (anniversaries).

Apple writes the year 1604 when a date was saved without a year; such dates get no year and no
age. A date on 29 February falls on 28 February in years without it.

Anniversaries are the further dates of a contact in the Contacts app (field "Date", e.g. wedding
day), not the birthday.

Like all tools it answers only while MCP access is switched on in **Settings**. If the contacts
cannot be read, e.g. because the login is refused, the tool answers with an error instead of an
empty list.
