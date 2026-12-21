#!/usr/bin/env python3
"""Verify that rule versions in README.md and site/index.html match rules/*.json."""

from __future__ import annotations

import json
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
RULES_DIR = ROOT / "rules"
README_PATH = ROOT / "README.md"
SITE_HTML_PATH = ROOT / "site" / "index.html"


def load_rule_versions() -> dict[str, str]:
    versions: dict[str, str] = {}
    for path in sorted(RULES_DIR.glob("*.json")):
        data = json.loads(path.read_text(encoding="utf-8"))
        pkg = data.get("package")
        ver = data.get("version")
        if not pkg or not ver:
            raise ValueError(f"{path.relative_to(ROOT)} is missing 'package' or 'version'")
        versions[str(pkg)] = str(ver)
    if not versions:
        raise ValueError(f"No rule JSON files found in {RULES_DIR.relative_to(ROOT)}")
    return versions


def find_readme_version(text: str, pkg: str) -> str | None:
    pattern = re.compile(
        rf"^\|\s*[^|]+\|\s*`{re.escape(pkg)}`\s*\|\s*[^|]+\|\s*`([^`]+)`\s*\|",
        re.MULTILINE,
    )
    match = pattern.search(text)
    return match.group(1) if match else None


def find_site_version(text: str, pkg: str) -> str | None:
    pattern = re.compile(
        rf"<code>{re.escape(pkg)}</code>.*?<span\s+class=\"sf-ver\">([^<]+)</span>",
        re.DOTALL,
    )
    match = pattern.search(text)
    return match.group(1).strip() if match else None


def main() -> int:
    versions = load_rule_versions()
    readme_text = README_PATH.read_text(encoding="utf-8")
    site_text = SITE_HTML_PATH.read_text(encoding="utf-8")

    errors: list[str] = []
    for pkg, expected in versions.items():
        for label, actual in (
            ("README.md", find_readme_version(readme_text, pkg)),
            ("site/index.html", find_site_version(site_text, pkg)),
        ):
            if actual is None:
                errors.append(f"{label}: missing version entry for {pkg} (expected {expected})")
            elif actual != expected:
                errors.append(f"{label}: {pkg} has {actual}, expected {expected}")

    if errors:
        print("Rule version check failed:", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print("Rule versions match across rules/*.json, README.md, and site/index.html:")
    for pkg, ver in versions.items():
        print(f"  - {pkg}: {ver}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
