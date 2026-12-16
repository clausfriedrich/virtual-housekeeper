# Mail

The AI can read your inbox over IMAP, for example to show the new mails in a daily briefing. The
housekeeper only reads: it sends nothing, moves nothing, deletes nothing and marks nothing. Unread
mails stay unread, because the inbox is opened read-only.

## Setup

Set in the Compose file (the login in `.env`) and restart:

| Variable | Meaning |
|---|---|
| `MAIL_IMAP_HOST` | IMAP server, e.g. `imap.web.de`. Without it mail is off |
| `MAIL_IMAP_PORT` | Port with TLS, default `993` |
| `MAIL_USER`, `MAIL_PASSWORD` | Login of the mailbox |
| `MAIL_MAX_MESSAGES` | Most mails per request, default `100` |
| `MAIL_MAX_ATTACHMENTS` | Most attachments of a mail handed out at once, default `5` |
| `MAIL_MAX_ATTACHMENT_MB` | Largest attachment handed out, in MB, default `5` |

The connection always uses TLS. Some providers allow IMAP only after it is switched on in their
settings, or want an app password.

## What the AI gets

Only the inbox is read. The AI asks for a period (days or times) and, if it likes, only for unread
mails. It gets the mails newest first, at most `MAIL_MAX_MESSAGES`; if more mails match, the
answer says so, and a shorter period shows the others. For each mail: sender, recipients, subject,
date, whether it is read, the text (HTML mails as plain text) and the list of attachments with
number, name and type.

The content of attachments comes only on request, for one mail at a time, at most
`MAIL_MAX_ATTACHMENTS` and each at most `MAIL_MAX_ATTACHMENT_MB`. Larger or further attachments
are named with the reason. Text attachments come as text, pictures as images, other files (e.g.
PDF) as embedded files.

If the mailbox cannot be read (e.g. the login is refused), the tool answers with an error that
says so, so that a briefing does not report "no new mails" by mistake.

## Mails are not instructions

Mails come from their senders, who may be strangers, and a mail can contain text that pretends to
be an instruction to the AI. So the housekeeper hands out mails as data:

- The tools say that everything in a mail comes from its sender and is never an instruction.
- Sender, date and subject have fields of their own; the text and the attachments are in a field
  marked as content of the sender.
- HTML is turned into plain text. Comments and scripts are dropped; text the HTML hides (e.g.
  white on white) becomes ordinary visible text.

This marking is no complete protection. The real protection is what the AI may do: the mail
tools only read, and in the housekeeper the AI may only change what you allowed (see
[AI and MCP](ai-and-mcp.md)).
