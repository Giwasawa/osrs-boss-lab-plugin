#!/usr/bin/env python3
"""Generate the plugin's spec resources from bosses/*/spec.yaml.

The plugin cannot read YAML without pulling in a dependency, and the Plugin Hub wants
plugins small and dependency-free. RuneLite already bundles Gson, so the plugin reads
JSON instead. This tool produces that JSON, which keeps spec.yaml the single source of
truth: nothing is hand-maintained in two places.

Only the fields the plugin actually needs are carried across. Drop rates, commons,
expected values and the legacy constants stay on the engine side, because the plugin
does no analysis.

    python3 tools/build_plugin_spec.py

Run it after editing any spec.yaml. tools/check_plugin_spec.py (used by CI and the
dev scripts) fails if the generated files are stale.
"""
import argparse
import json
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# Alongside the class that loads them, so the resource lookup stays relative and
# cannot drift if the package is ever renamed.
#
# The Gradle project is plugin/ in the development repository and the repository root
# in the published plugin repository, which the Plugin Hub requires. Same tool, both.
PLUGIN_DIR = os.path.join(REPO, "plugin")
if not os.path.isdir(PLUGIN_DIR):
    PLUGIN_DIR = REPO
OUT_DIR = os.path.join(PLUGIN_DIR, "src", "main", "resources",
                       "io", "github", "giwasawa", "bosslab", "core", "specs")

GROUP_NAME = re.compile(r"\(\?P<([A-Za-z][A-Za-z0-9]*)>")


def to_java_regex(pattern):
    """Translate a Python named group to Java's spelling.

    Python writes (?P<name>...), Java writes (?<name>...). The engine reads the YAML
    directly and wants the Python form, so the conversion belongs here rather than in
    the spec. Java also restricts group names to letters and digits, so a name with an
    underscore is rejected loudly instead of failing at runtime.
    """
    for name in re.findall(r"\(\?P<([^>]+)>", pattern):
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9]*", name):
            raise SystemExit(
                "chat pattern group name %r is not usable in Java: use letters and "
                "digits only, starting with a letter." % name)
    return GROUP_NAME.sub(r"(?<\1>", pattern)


BANNER = ("GENERATED FILE. Do not edit. Produced by tools/build_plugin_spec.py from "
          "bosses/<id>/spec.yaml, which is the single source of truth.")


def plugin_view(spec):
    """The subset of a spec the plugin needs at runtime."""
    return {
        "_generated": BANNER,
        "id": spec["id"],
        "name": spec["name"],
        "version": spec["version"],
        "boundary_unit": spec.get("run", {}).get("unit", "boundary"),
        "rate_cap_at": spec["boundaries"]["rate_cap_at"],
        "scoreboard_cap_label": spec["boundaries"].get("scoreboard_cap_label"),
        # Keys only: the plugin records which unique appeared, never its odds.
        "uniques": [
            {"key": u["key"], "name": u["name"], "item_id": u.get("item_id"),
             "min_boundary": u.get("min_boundary"), "is_pet": bool(u.get("is_pet"))}
            for u in spec.get("uniques", [])
        ],
        # Valuation. The plugin still asks ItemComposition whether an item is tradeable;
        # this list is the documented expectation, so a wrong assumption is visible.
        "untradeable_item_ids": sorted(
            e["item_id"] for e in spec.get("untradeable_zero_value", [])
            if e.get("item_id") is not None),
        "untradeable_names": sorted(
            e["name"] for e in spec.get("untradeable_zero_value", [])
            if e.get("item_id") is None),
        "crafted_value": [
            {"key": r["key"], "item_id": r["item_id"],
             "output_item_id": r["output"]["item_id"],
             "subtract": [{"item_id": p["item_id"], "qty": p["qty"]}
                          for p in r.get("subtract", [])],
             "ge_tax_rate": (r.get("ge_tax") or {}).get("rate", 0),
             "ge_tax_cap": (r.get("ge_tax") or {}).get("cap", 0)}
            for r in spec.get("crafted_value", [])
        ],
        "chat_patterns": [
            {"key": c["key"], "pattern": to_java_regex(c["pattern"]),
             "verified": bool(c.get("verified"))}
            for c in spec.get("chat_patterns", [])
        ],
        "ids": spec.get("ids", {}),
    }


def build():
    import yaml
    os.makedirs(OUT_DIR, exist_ok=True)
    written = []
    for boss in sorted(os.listdir(os.path.join(REPO, "bosses"))):
        path = os.path.join(REPO, "bosses", boss, "spec.yaml")
        if not os.path.exists(path):
            continue
        with open(path) as f:
            spec = yaml.safe_load(f)
        if spec.get("status") != "implemented":
            continue
        out = os.path.join(OUT_DIR, "%s.json" % spec["id"])
        text = json.dumps(plugin_view(spec), indent=1, sort_keys=True) + "\n"
        written.append((out, text))
    return written


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true",
                    help="exit non-zero if a generated file is missing or stale")
    args = ap.parse_args()
    bad = 0
    for out, text in build():
        rel = os.path.relpath(out, REPO)
        current = open(out).read() if os.path.exists(out) else None
        if args.check:
            if current != text:
                print("STALE %s  (run: python3 tools/build_plugin_spec.py)" % rel)
                bad += 1
            else:
                print("ok    %s" % rel)
        else:
            with open(out, "w") as f:
                f.write(text)
            print("wrote %s" % rel)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
