# Boss Lab

A RuneLite plugin that passively records boss runs to local files, so they can be
analysed later. It shows nothing in game while you fight.

Doom of Mokhaiotl is the boss implemented today. Others plug in as modules.

## What it records

One JSON object per run, in `~/.runelite/plugin-data/boss-lab/<boss-id>/runs-YYYY-MM.jsonl`:

- when each delve started and ended, how long it took, and the idle time after it
- whether the run was claimed or died in, and how deep it got
- what each delve added to the loot pile, item by item
- supplies used, from inventory, equipment and rune pouch diffs
- the price of every item at the moment it was recorded

Roughly 5 KB per run, or 2.9 KB once older months are pruned to summaries.

## What it will not do

**It never helps you fight.** No overlay, no timer, no counter, no cue, no prayer hint,
no attack prediction, no highlighting. It adds no menu entries, changes no menus,
generates no input, automates nothing, and records nothing about other players. The
only interface is a side panel showing logging status and where the log folder is, with
one button that copies that path, one that copies your logged runs to the clipboard, and
one that opens the dashboard web page in your browser.

**It makes no network requests.** Prices come from RuneLite's `ItemManager`, a local
lookup in the table RuneLite maintains by itself, so this plugin adds zero requests to
the wiki or anyone else however many people install it. "Open dashboard" asks RuneLite
to open a link in your browser; the plugin passes it no data.

**It stores no personal data.** No character name, account hash or id, email, IP, chat
from other players, other players' names, or any location outside the boss area. Log
file names are generic.

## Seeing your stats

1. Click **Copy run data** in the Boss Lab panel.
2. Click **Open dashboard**, which opens <https://giwasawa.github.io/boss-lab/>.
3. Press Ctrl+V on the page.

The page works everything out in your browser. Your runs are not uploaded anywhere.

## Settings

| Setting | Default | What it does |
|---|---|---|
| Record runs | on | Write a line per run to a local file |
| Keep raw events for | 0, forever | Months of per-delve detail to keep. Older months keep their run summary and money totals, which are computed before the detail is dropped |
| Capture unmapped ids | off | Records the ids and message wording seen in the boss area, for adding a boss. Makes files much larger; for setup, not for play |

## Prices

Every item a run records carries the price in force at that moment, so a run's worth is
fixed in its own log line and is never recalculated. A price crash only affects events
from that moment on.

Items whose worth is not their own price are handled by a rule in the boss spec. For
Doom that is the Mokhaiotl cloth, which is untradeable and would otherwise read as zero:
it is valued as the confliction gauntlets it becomes, less the tormented bracelet and
the 10,000 demon tears consumed, less GE tax. A tradeable item with no price is recorded
as null and flagged, never guessed at as zero.

## Adding a boss

Nothing in `core/` names a specific boss. See
[`src/main/java/io/github/giwasawa/bosslab/bosses/README.md`](src/main/java/io/github/giwasawa/bosslab/bosses/README.md).

## Building

```
./gradlew build test
```

Java 11. `bosses/<id>/spec.yaml` is the single source of truth for the plugin's item
ids, valuation rules and chat patterns. `tools/build_plugin_spec.py` generates the JSON
resource the plugin reads from it, and `tools/build_plugin_spec.py --check` fails if
that resource is stale.

This repository is the published plugin only. It is exported from a larger private
project that also holds an analysis engine and a dashboard, so a few notes mention
`engine/`, `dashboard/` or other bosses that are not here.

## Credits

Drop rates, item quantities and tradeability from the
[Old School RuneScape Wiki](https://oldschool.runescape.wiki), available under
[CC BY-SA](https://creativecommons.org/licenses/by-sa/4.0/).

Built on the [RuneLite](https://runelite.net) plugin template. BSD 2-Clause licensed.
