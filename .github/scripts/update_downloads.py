#!/usr/bin/env python3
"""Rewrites the download tables in README.md from the project's GitHub releases.

Each module has its own releases (see .github/workflows/android.yml); this links the newest
version's APKs directly. Only the part between the DOWNLOADS markers is changed. New
plugin-* modules are picked up automatically, with their name and description taken from
their strings.xml.

Run from the project root: python3 .github/scripts/update_downloads.py
Environment: GITHUB_REPOSITORY (owner/name), GH_TOKEN (optional, avoids rate limits).
"""
import json
import os
import re
import sys
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
README = ROOT / "README.md"
REPO = os.environ.get("GITHUB_REPOSITORY") or "unofficialmohit/drive-deck-car-launcher-app"
START = "<!-- DOWNLOADS:START (made by .github/scripts/update_downloads.py: don't edit by hand) -->"
END = "<!-- DOWNLOADS:END -->"

ARM32, ARM64, UNIVERSAL, X86, X86_64 = "armeabi-v7a", "arm64-v8a", "universal", "x86", "x86_64"


def releases():
    out, page = [], 1
    while True:
        req = urllib.request.Request(
            f"https://api.github.com/repos/{REPO}/releases?per_page=100&page={page}",
            headers={"Accept": "application/vnd.github+json", "User-Agent": "update-downloads"},
        )
        token = os.environ.get("GH_TOKEN")
        if token:
            req.add_header("Authorization", f"Bearer {token}")
        with urllib.request.urlopen(req, timeout=30) as r:
            batch = json.load(r)
        out += [x for x in batch if not x["draft"] and not x["prerelease"]]
        if len(batch) < 100:
            return out
        page += 1


def newest(all_releases, prefix):
    """(version, {abi or "": asset}) of the highest <prefix>-v<version> that has APKs."""
    best = None
    for r in all_releases:
        m = re.fullmatch(re.escape(prefix) + r"-v(\d+(?:\.\d+)*)", r["tag_name"])
        if not m:
            continue
        version = m[1]
        apks = {}
        for a in r["assets"]:
            f = re.fullmatch(rf".+-{re.escape(version)}(?:-(.+))?-release\.apk", a["name"])
            if f:
                apks[f[1] or ""] = a
        key = tuple(int(n) for n in version.split("."))
        if apks and (best is None or key > best[0]):
            best = (key, version, apks)
    return best and best[1:]


def strings(module):
    path = ROOT / module / "src/main/res/values/strings.xml"
    if not path.exists():
        return {}
    return {
        s.get("name"): re.sub(r"\\(['\"])", r"\1", "".join(s.itertext()).strip()).replace("|", "\\|")
        for s in ET.parse(path).getroot().iter("string")
    }


def link(asset, label):
    if not asset:
        return "–"
    size = asset["size"]
    text = f"{size / 1e6:.1f} MB" if size >= 1e6 else f"{max(1, round(size / 1e3))} KB"
    return f"[**⬇&nbsp;{label}**]({asset['browser_download_url']}) ({text.replace(' ', '&nbsp;')})"


def build(all_releases):
    app = newest(all_releases, "drivedeck")
    if not app:
        sys.exit("No DriveDeck release with APKs found: README left as it is")
    version, apks = app
    lines = [
        "### DriveDeck (the launcher)",
        "",
        "| Version | Most head units (32-bit) | Newer units and phones (64-bit) | Not sure? (works on all) |",
        "|:---:|:---:|:---:|:---:|",
        f"| {version} | {link(apks.get(ARM32), 'Download')} | {link(apks.get(ARM64), 'Download')} | {link(apks.get(UNIVERSAL), 'Download')} |",
        "",
    ]
    intel = [f"[{abi}]({apks[abi]['browser_download_url']})" for abi in (X86, X86_64) if abi in apks]
    if intel:
        lines += [f"Intel-based units (rare): {' · '.join(intel)}", ""]

    rows = []
    for d in sorted(ROOT.glob("plugin-*")):
        if d.name == "plugin-api" or not (d / "build.gradle.kts").exists():
            continue
        found = newest(all_releases, d.name)
        if not found:
            continue
        s = strings(d.name)
        name = s.get("plugin_name") or d.name.removeprefix("plugin-").capitalize()
        rows.append((name, s.get("plugin_description", ""), *found))
    if rows:
        lines += [
            "### Plugins (optional)",
            "",
            "Install DriveDeck first, then any plugin you like: it appears in DriveDeck's **Plugins** tab.",
            "",
            "| Plugin | What it does | Version | Download |",
            "|---|---|:---:|---|",
        ]
        for name, description, v, files in sorted(rows, key=lambda r: r[0].lower()):
            any_cpu = files.get("") or files.get(UNIVERSAL)
            if any_cpu:
                download = link(any_cpu, "All units")
            else:
                download = "<br>".join(link(files[abi], label) for abi, label in ((ARM32, "32-bit"), (ARM64, "64-bit")) if abi in files)
            lines.append(f"| **{name}** | {description} | {v} | {download or '–'} |")
        lines.append("")

    phone = newest(all_releases, "device-control")
    if phone:
        v, files = phone
        lines += [
            "### For your phone",
            "",
            "| App | What it does | Version | Download |",
            "|---|---|:---:|:---:|",
            "| **DriveDeck Device Control** | Install it on your phone to use the Device Control plugin"
            f" | {v} | {link(files.get('') or next(iter(files.values())), 'Download')} |",
            "",
        ]
    return "\n".join(lines)


def main():
    text = README.read_text(encoding="utf-8")
    if text.count(START) != 1 or text.count(END) != 1 or text.index(START) > text.index(END):
        sys.exit("README.md needs the DOWNLOADS:START and DOWNLOADS:END markers, once each")
    before, rest = text.split(START)
    after = rest.split(END)[1]
    new = f"{before}{START}\n\n{build(releases())}\n{END}{after}"
    if new == text:
        print("README downloads already up to date")
        return
    README.write_text(new, encoding="utf-8")
    print("README downloads updated")


if __name__ == "__main__":
    main()
