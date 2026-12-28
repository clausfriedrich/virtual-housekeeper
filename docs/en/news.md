# News

The housekeeper collects the news of the feeds you choose (RSS 2.0 and Atom), so that the AI can
put together an overview, for example "What happened over Christmas?". The news are not shown on
the pages of the housekeeper.

It works without setup: at the first start the housekeeper creates a list of feeds of large German
media and begins to fetch them.

## Feeds

On the **News** page you add, change, switch off and delete feeds:

| Field | Meaning |
|---|---|
| Source | The medium, e.g. `Tagesschau` |
| Section | Feed or section, e.g. `Ausland` |
| Address | Address of the feed, `http://` or `https://`. Feeds that need a login are not supported |
| Active | Only active feeds are fetched |

The table shows for each feed whether it can be read, the last success, the last error and how many
items in the archive appeared in it. **Fetch now** fetches all active feeds at once; saving does so
too. A feed that cannot be read does not affect the others and is tried again at the next interval.

## Interval and archive

- **Fetch every … minutes** (default 30, at least 5). If nothing has changed, most servers only say
  so and send nothing.
- **Keep items for … days** (default 7, at most 31). The time of publication counts; if a feed gives
  none, the time of the first fetch. Older items are deleted at the next fetch.

A feed holds only its newest items, some only 15 or 20. If a feed holds nothing but items newer than
the last fetch, others may have come and gone in between. The page then says "items may be missing";
a shorter interval helps.

## What is stored

Only what the feed delivers: source, section, id, title, link, summary, time of publication and
time of the first fetch. Articles are not loaded.

An item that appears in several feeds of the same source is stored once, with all its sections. If
its title or text changes, the stored item is updated. Two sources that report the same event give
two items.

The settings are in `news.json` in the data directory, the items in the folder `news`, one file per
day.

## What the AI gets

- `list_news`: the items, newest first, filtered by period, source, section and text; 100 at a time,
  at most 500.
- `list_news_feeds`: the feeds and their state.

Like all tools they answer only while MCP access is switched on in **Settings**. They only read, so
they need no write access.
