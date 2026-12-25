#!/usr/bin/env python3
"""Generate tools/shiina-open-commands.txt from Shiina's real route/feature/settings tables.

Run `python3 tools/gen-open-commands.py --check` in CI to catch drift.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "tools/shiina-open-commands.txt"


def commands():
    route_src = (ROOT / "app/src/main/java/com/example/shiina/ShiinaApp.kt").read_text()
    feature_src = (ROOT / "app/src/main/java/com/example/shiina/settings/FeaturePages.kt").read_text()
    settings_src = (ROOT / "app/src/main/java/com/example/shiina/settings2/SettingsDestinationIndex.kt").read_text()

    route_block = re.search(r"enum class Route \{(.*?)\}", route_src, re.S).group(1)
    routes = [n for n in re.findall(r"\b[A-Z]\w*\b", route_block) if n != "Feature"]

    consts = dict(re.findall(r'const val (\w+)\s*=\s*"([^"]*)"', feature_src))
    all_block = re.search(r"val all: Set<String> = setOf\((.*?)\)", feature_src, re.S).group(1)
    feature_names = re.findall(r"\b[A-Z][A-Z0-9_]*\b", all_block)
    features = [consts[n] for n in feature_names if n in consts]
    if len(features) != len(feature_names):
        raise SystemExit("Feature.all references an unknown constant")

    page_block = re.search(r"enum class SettingsPage \{(.*?)\}", settings_src, re.S).group(1)
    pages = re.findall(r"\b[A-Z]\w*\b", page_block)
    labels = dict(re.findall(r'SettingsPage\.(\w+)\s+to\s+"([^"]*)"', settings_src))
    if not all(p in labels for p in pages):
        raise SystemExit("a SettingsPage has no LABELS entry")

    def slug(value):
        return re.sub(r"[^a-z0-9]+", "-", value.lower()).strip("-")

    plain = {}
    for route in routes:
        plain["open_" + slug(route)] = None
    plain["open_mini-app"] = None
    plain["open_miniapp"] = None
    # KnowledgeRoot mounts via Feature.GUIDE; alias to the Guide feature
    # (mirrors UiCommands plain + commands maps).
    plain["open_knowledge"] = None
    plain["open_feature_knowledge"] = None
    for feature in features:
        plain.setdefault("open_" + slug(feature), None)
    for page in pages:
        plain.setdefault("open_" + slug(page), None)
        plain.setdefault("open_" + slug(labels[page]), None)
    result = dict(plain)
    for feature in features:
        result["open_feature_" + slug(feature)] = None
    for page in pages:
        result["open_setting_" + slug(page)] = None
        result["open_setting_" + slug(labels[page])] = None
    result["open_file <path>"] = None
    result["open_chat <id-or-title>"] = None
    result["switch_chat <id-or-title>"] = None
    # Action commands accepted by UiCommands.resolve (tap-free chat actions).
    # Keep in sync with UiCommands.allCommands().
    for action in (
        "new_chat", "send", "stop", "open_drawer", "close_drawer", "toggle_drawer",
        "fill_draft <text>", "send_in <chat-id-or-title> <text>", "status",
    ):
        result[action] = None
    return sorted(result)


def main():
    text = "\n".join(commands()) + "\n"
    if "--check" in sys.argv:
        if not OUT.exists() or OUT.read_text() != text:
            raise SystemExit("open-command list is stale: run python3 tools/gen-open-commands.py")
        print("open-command list is current")
        return
    OUT.write_text(text)
    print(f"wrote {OUT.relative_to(ROOT)} ({len(text.splitlines())} commands)")


if __name__ == "__main__":
    main()
