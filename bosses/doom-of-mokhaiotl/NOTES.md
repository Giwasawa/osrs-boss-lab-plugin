# Doom of Mokhaiotl — mechanics notes, sources and open questions

Everything in `spec.yaml` carries a `source`. This file records the reasoning behind
the values, the places the wiki and the project brief disagreed, and what still has to
be answered in game.

Rate and quantity data is from the [Old School RuneScape Wiki](https://oldschool.runescape.wiki/w/Doom_of_Mokhaiotl),
available under CC BY-SA. Verified 2026-11-26 against page wikitext through the
wiki's own API, because the plain article URLs return 403 to automated fetches.

## How a run works

A run is a sequence of delves. After each cleared delve the player chooses to claim the
loot and leave, or descend and risk it. Loot accumulates across the run and is only
banked on a claim. Dying forfeits all of it. Claiming, dying or teleporting out resets
the delve level to 1.

Delves get harder up to 8. Past that, each further delve repeats delve-8 mechanics with
the Doom at 625 hitpoints, and hazards from earlier levels persist. These are "deep
delves" and the scoreboard counts them in a single `8+` row, separate from its `8` row.

Hitpoints by delve, 1 to 8: 525, 550, 575, 600, 625, 650, 650, 675. Deep delve: 625.

## Five places the brief and the wiki disagreed

The brief was written from memory in places. Where it differed from the wiki, the wiki
won, and the differences matter to the numbers.

**Uniques do not all unlock at delve 1.** The cloth starts at delve 2, the Eye of Ayak
at 3, the Avernic treads at 4, and the pet at 6. Delve 1 rolls no uniques at all.
Treating every delve as rolling every item would overstate expected drops badly at low
depths. The legacy pipeline already had this right.

**Deep-delve loot is not a flat ×1.2.** The wiki gives
`Q_n = Q_3 + trunc(Q_3 × M_n)`, where `trunc` discards the fraction towards zero and
`M_n` is the delve's multiplier (`0.2` for every delve past 8). The truncation is per
item, so it is not the same as multiplying. The wiki's own worked example is the test:
2 to 4 dragon platelegs at delve 3 become 2 to 3 at delve 2, and
`engine/core/spec.py` reproduces exactly that.

**There are four untradeables in the loot besides the cloth, not two.** Verified one at
a time from each item's `tradeable` infobox field:

| Item | Id | Note |
|---|---|---|
| Spirit seed | 5317 | the brief did not expect this one |
| Sun-kissed bones | 29378 | |
| Tooth half of key (moon key) | 30105 | **not** the ordinary one |
| Clue scroll (elite) | varies | matched by name, since the id differs per clue |

Plus the cloth itself (31109) and the pet (31130).

**The moon key trap.** "Tooth half of key (moon key)" is item 30105 and is untradeable.
The ordinary "Tooth half of key" is item 985 and *is* tradeable. They share a display
name. Valuing the wrong one would quietly inflate or deflate every run that drops one,
so there is a unit test pinning both.

**The Eye of Ayak is only tradeable uncharged.** The drop is the uncharged staff,
31115, which is tradeable. The charged staff, 31113, is untradeable, so a charged one
must never be valued from its own price. The Avernic treads are likewise tradeable as
dropped but become untradeable as soon as the first boot upgrade is applied.

An independent check: the weekly price pipeline fetched prices for all 37 items named
in the specs, and the six that came back with no price are exactly the six untradeables
listed above. That agreement is reassuring, but the plugin still tests
`ItemComposition.isTradeable()` rather than inferring from a missing price, because a
tradeable item can legitimately have no price and that is a gap to flag, not a zero.

## Demon tears

Guaranteed from delve 3: 50 tears, then 10 more per delve, capped at 100 from delve 8
on. Cumulative through delve 8 is 450, and 550 or more once deep delves start.

A player carrying an Eye of Ayak silently gains 10 to 20 extra charges per floor
cleared, with **no game message**, whether the eye is uncharged or holds tear charges.
Only one eye is charged if several are carried. The plugin cannot observe this, so
tears absorbed by the eye are not tracked. Worth knowing when a tear count looks low.

Total tear sink for a full kit: 10,000 for the gauntlets plus 12,000 for the three boot
upgrades, 22,000 in all. An uncharged Eye of Ayak dismantles back into 10,000 tears.

## Valuing the Mokhaiotl cloth

The cloth is untradeable, so `ItemManager` returns 0 for it. Valuing it at 0 would be
wrong, so the spec carries a `crafted_value` rule:

```
confliction gauntlets − tormented bracelet − 10,000 × demon tear − GE tax (2%, capped 5M)
```

Confirmed from the Confliction gauntlets recipe: one tormented bracelet, one Mokhaiotl
cloth and 10,000 demon tears, needing Crafting 83 and Smithing 70, done in a bank area,
not reversible.

Each part is priced at the moment of the event, so a cloth logged today keeps today's
figure for good. At the legacy pipeline's 2026-11-23 prices this came to 37.44M. At the
prices fetched on 2026-11-26 it came to 39.82M. Both are correct for their moment; that
is the point of not revaluing.

## The scoreboard

Found in the Ruins of Mokhaiotl, with Read, General-stats and Delve-stats options.
General stats records the player's and global deepest delve, deaths, best time and deep
delves conducted. Delve stats records completions and best time per delve. Times show
to the second, or to the millisecond with RuneLite's "Enable precise timing" setting,
which is why the chat patterns accept optional fractional seconds.

Unusually, this boss's kill count *is* its deep delve count. So the kill count does not
appear on the HiScores until five deep delves are done, and the whole collection log
can be finished without ever registering a kill. The collection log has 6 items.

## Open questions

Five of the six open questions still need the game. One closed itself, see item 3.

**1. The chat line wording is unverified.** The wiki documents none of the delve or
personal-best lines. The three patterns in `spec.yaml` are transcribed from the author's
own game and are marked `verified: false`. They parse every example line correctly,
including the precise-timing variant, but only a capture-mode log can confirm the exact
text. Until then the engine's export says so in its `meta` block.

Specifically unconfirmed: whether a delve with no personal best yet omits the
"Personal best:" clause entirely. The pattern treats it as optional either way.

**2. Region ids are not in the spec, on purpose.** The wiki gives the lobby at
`1311, 9520` with `mapID = -1`, meaning instanced. The lobby works out to region 5268,
but the delves themselves are instanced, so their region id is not fixed and cannot be
relied on. The plugin therefore identifies the area from the boss itself: the boss NPC
appearing, the end-of-delve interface opening, or a delve line in chat. It lets go when
the player leaves the instance. Capture mode records the template regions actually
seen, so they can be added later as a faster first check.

**2a. How a run's shape is detected, and what is still inference.** RuneLite's own loot
tracker handles this boss, which settles the important parts: the claim is
`ScriptID.DOM_LOOT_CLAIM` (7928), the accumulated loot is `InventoryID.DOM_LOOTPILE`
(923), and the interface title reads "Level N Complete!". Those are used as RuneLite
uses them. Two things are inferred and want confirming in a capture-mode run: that the
boss NPC (14707, "Doom of Mokhaiotl" in the cache) spawns at the start of each delve,
and that the interface closing with the run still open means the player descended. The
plugin is written so that either being wrong degrades the timing of a delve, not the
outcome, loot or supplies of the run.

**2b. Five varps look useful and are deliberately unused.** `DOM_LAST_DELVE_LEVEL`,
`DOM_TOTAL_DURATION`, `DOM_LAST_LEVEL_DURATION`, `DOM_LEVEL_START_TIME` and
`DOM_CURRENT_LEVEL_TEMP` exist in the cache. Nothing confirms what they hold beyond
their names, so capture mode records their changes and nothing reads them.

**3. The loot chest widget ids are mapped. Closed 2026-11-26, no capture needed.**
RuneLite's own `gameval` constants already carry this boss's interfaces, generated from
the game cache, so they are as authoritative as it gets:
`net.runelite.api.gameval.InterfaceID$DomEndLevelUi` in runelite-api 1.13.8. A component
id packs its group in the high bits, so `60227604 >> 16` gives group 919.

| Constant | Id | Use |
|---|---|---|
| `LOOT_CONTENTS` | 60227603 | the item list, read for per-delve loot |
| `LOOT_VALUE` | 60227604 | the "Value: X GP" text |
| `EARNED_LOOT_HEADER` | 60227594 | captured for the record |
| `BTN_CLAIM` / `BTN_LEAVE` / `BTN_DESCEND` | 60227598 / 60227600 / 60227607 | the three choices |

The read is deferred by one tick, because a widget is not built when `WidgetLoaded`
fires and its children hold no text or items yet. The loot itself is read from the pile
container (see 2a), with the interface's item list only as a fallback.

The value text is still parsed loosely, taking the first run of digits, because the exact
wording is unconfirmed. An unreadable format records nothing rather than something wrong,
and capture mode notes the raw text so the parser can be corrected.

**Also found, not used:** `InterfaceID$DomScoreboard` (group 920) exposes per-delve
completion counts and best times as individual components, for the personal and global
columns both. A later version could read lifetime completions straight from the in-game
scoreboard instead of from screenshots, replacing the legacy input entirely. Out of scope
here. Before wiring it up, check it reads only the player's own column and nothing
identifying. `DBTableID$DomDelveLevel` and `DBTableID$DomDroptable` also exist, which
means the game's own delve and drop-table data is reachable in-client.

**4. A death shows no chest.** Confirmed in game on 2026-11-26: dying does not open
the chest interface at all. The value simply goes to zero, less the reclaim fee. So
`loot_lost` is the last value the chest showed before the death, carried forward, and
net on a death run is `−supplies − death_fee`. The brief's section 5 said net is
`−supplies`; the fee is recorded separately so either reading is available.

**5. The reclaim fee wording is unconfirmed.** The plugin matches a loose pattern for a
fee figure after a death, and holds a death's record open for about thirty seconds so a
fee line can still be attached to it. Capture mode will show the real text, and the brief notes the
fee is reduced 75% until 20 delves are completed, which the pattern does not assume.

**6. The chugging barrel is deliberately not tracked.** Out of scope per the brief. If a
run's supply figures look off and the barrel was used, that is the known reason.

## Changes to watch

- 1 October 2025: sunfire splinters removed from the loot table.
- 19 August 2026: "Eye of ayak" renamed to "Eye of Ayak".
- 6 August 2025: the burrow hole glows yellow on a unique roll.
- 20 August 2025: it no longer sparkles for a duplicate pet.
- 30 July 2025: clan broadcasts fire only on a personal best for waves 1 to 8.

A rate change means a new `version` in `spec.yaml`. Runs keep the version they were
logged under, so old runs are never silently rescored.
