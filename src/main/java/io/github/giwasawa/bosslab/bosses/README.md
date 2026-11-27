# Adding a boss

Nothing in `core/` names a specific boss, and nothing should. A boss is a spec plus a
module plus an engine adapter plus a dashboard tab. If you find yourself wanting to add
a boss name to anything under `core/`, that is a sign the spec needs another field
instead.

## The four pieces

**1. `bosses/<boss-id>/spec.yaml`** — the data. Rates, quantities, valuation rules, chat
patterns and game ids. Validate it with `python3 tools/validate.py`. Every numeric value
needs a `source`; a value that cannot be verified stays `null` and is marked, so a gap is
visible rather than silently wrong. Start from `bosses/duke-sucellus/spec.yaml`, which is
a stub laid out for exactly this.

**2. A module here, `bosses/<id>/<Name>Module.java`** — implements `BossModule`. It
decides where the boss is and what its events mean, and nothing else. It may only talk to
the `RunContext` it is handed. Keep it small: `DoomModule` is the reference, and the
whole of it is turning game signals into `beginBoundary` and `closeBoundary` calls.

**3. `engine/bosses/<id>.py`** — the adapter, and a line in `engine/bosses/__init__.py`.
It turns runs and spec data into the tables the dashboard reads. `DoomAdapter` is the
reference.

**4. A dashboard tab** — out of scope here; see `dashboard/README.md`.

Then register the module in `BossLabPlugin.startUp()` and regenerate the plugin's spec
resource with `python3 tools/build_plugin_spec.py`. CI fails if that resource is stale.

## What a module may and may not do

A module gets a `RunContext` and that is the whole of its reach. It cannot write a file,
price an item, or see anything the context does not expose. That is deliberate: it keeps
the data-only rules enforceable in one place rather than trusted in many.

It may call `startRun`, `beginBoundary`, `closeBoundary`, `cancelBoundary`,
`recordLootPile`, `recordChestValue`, `recordUnique`, `recordPb`, `recordDeepDelves`,
`recordDeathFee`, `endRun`, and `capture` while capture mode is on.

Write a module so that every signal is safe to receive twice, late, or not at all. The
game often announces one thing two ways, and until a capture-mode run confirms the
order, nothing should depend on it. `closeBoundary` ignores a repeated clear and
`beginBoundary` ignores a repeated start for exactly this reason.

Hard rules, from Jagex's third-party client guidelines and RuneLite's Plugin Hub rules.
A module must not:

- draw anything, anywhere, at any time, including between runs
- add or change a menu entry
- generate input or automate anything
- record anything about another player, including their name or their chat
- make a network request
- use reflection, JNI, an external program, or code fetched at runtime
- record a location outside the boss area
- do real work on the client thread; copy small values and hand off

## Depth bosses and kill bosses

`boundaries.kind` in the spec is `depth` or `kill`.

A **depth** boss, like Doom, has one run with many numbered boundaries that get harder,
rates that improve with depth and then cap, and a player choice about when to stop. Set
`rate_cap_at` and `scoreboard_cap_label`.

A **kill** boss, like Duke Sucellus or Vorkath, has one boundary per run. Set
`rate_cap_at: 1` and give each unique a single rate keyed `1`. Most of the engine's
depth machinery then collapses to the trivial case on its own.

## Getting the game ids

Do not guess them, and do not read them off a wiki page that does not state them.

1. Set the ids you do not know to `null` in the spec. The plugin treats `null` as "not
   known yet" and falls back to chat parsing, so it degrades rather than breaking.
   Before that, look in RuneLite's `gameval` constants (`NpcID`, `InterfaceID`,
   `InventoryID`, `VarPlayerID`) and in its own plugins for the boss. They are generated
   from the game cache, and for Doom they held nearly everything.
2. Turn on **Capture unmapped ids** in the plugin's config and play a few runs.
3. The ids land in `unknown_events` in the run log.
4. Put them in the spec, regenerate the resource, and turn capture mode off. It makes
   log files much larger, so it is for setting a boss up, not for everyday play.

Chat patterns work the same way. They start `verified: false` and the engine says so in
its export until a capture-mode log confirms the exact wording. The wiki does not
document in-game message text, so this is usually the only way to get it right.

## Before submitting to the Plugin Hub

- `cd plugin && ./gradlew build test` passes
- `python3 tools/validate.py` passes
- `python3 tools/build_plugin_spec.py --check` passes
- the plugin draws nothing and adds no menu entries
- no network code anywhere, and prices come only from `ItemManager`
- no personal data in a log file; `tools/validate.py --logs DIR` checks for it
- ask in the RuneLite Discord `#development` channel if anything is unclear
