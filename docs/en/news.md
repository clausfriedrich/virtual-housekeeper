# News

The housekeeper collects the news of the feeds you choose (RSS 2.0 and Atom) together with the text
of the articles, and keeps them in an archive. The AI can search it and put together an overview, for
example "What happened over Christmas?". The news are not shown on the pages of the housekeeper.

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
| Top | An item that appears in a top feed is marked as top news, so that the AI can ask for the most important ones |

The table shows for each feed whether it can be read, the last success, the last error and how many
items in the archive appeared in it. **Fetch now** fetches all active feeds at once; changing the
feeds does so too. A feed that cannot be read does not affect the others and is tried again at the
next interval.

**Fetch every … minutes** (default 30, at least 5): a feed holds only its newest items, some only 15
or 20. If a feed holds nothing but items newer than the last fetch, others may have come and gone in
between. The page then says "items may be missing"; a shorter interval helps.

An item that appears in several feeds of the same source is stored once, with all its sections. Two
sources that report the same event give two items.

## Article texts

As soon as a feed delivers a new item, the housekeeper opens its link and stores the text of the
article, without pictures and formatting. Between two articles of the same source it waits
(**Pause**, default 5 seconds; longer if the site asks for it).

It uses no login and gets around no paywall, and it follows the `robots.txt` of each site. Links into
the home network are not opened. The page shows for each source how many texts have which status:

| Status | Meaning |
|---|---|
| complete | The whole text is stored |
| paywall | The article is not free; only its visible beginning is stored |
| pending | Not fetched yet |
| error | The page could not be read. It is tried again after 1, 6 and 24 hours |
| not allowed | The `robots.txt` of the site forbids programs like this one to open articles, e.g. Die Zeit |
| deleted | Removed by the cleanup |

If the feed delivers an item again with a newer date of change, another title or another summary, the
page is fetched again. The newest version is kept, together with the time of the change.

## Clean up the database

Two settings decide how long something is kept. The time of publication counts; if a feed gives none,
the time of the first fetch.

- **Delete article texts after … days** (default off): title, summary and link stay.
- **Delete everything after … days** (default 365): the whole item goes.

The cleanup runs every night at the given time (default 3:00). You can also start it on the page,
which says beforehand how many texts and items it would delete. **What is deleted cannot be brought
back.** At the end the file is made smaller. For a short time that needs up to twice the size of the
database as free space; if there is less, the file keeps its size and the log says so.

## Files

The settings are in `news.json` in the data directory, the archive is the SQLite database
`news/news.db`.

## What the AI gets

- `search_news`: the items, newest first, filtered by period, source, section, top news and words in
  title, summary and article text; 100 at a time, at most 500, without the article texts.
- `get_news_article`: one item with its text.
- `list_news_feeds`: the feeds and their state, the texts per source, the size of the database and the
  last cleanup.

Like all tools they answer only while MCP access is switched on in **Settings**. They only read, so
they need no write access.
