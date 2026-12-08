#!/usr/bin/env python3
"""Build the website (site/) with the web flasher and download links.

    python tools/release/make_site.py <release-dir> <out-dir>

<release-dir> holds what the pages workflow fetched from the latest GitHub release:
  release.json              `gh release view --json tagName,publishedAt,url,assets`
  meshtrx-release.json      versions of each part (tools/release/release_info.py)
  meshtrx-firmware.json     + meshtrx-firmware-*.bin (tools/release/package_firmware.py)
Any of it may be missing (no release yet): the page then says so instead of failing.

Writes to <out-dir>:
  everything in site/
  firmware/*.bin + firmware/manifest-<board>.json   for ESP Web Tools (same origin:
                            GitHub release downloads can't be fetched by the browser)
  release.json              versions and download links for the page
  latest.json               the update check the Android and desktop apps read
"""
import json
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def load(path):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def site_url():
    owner_repo = os.environ.get("GITHUB_REPOSITORY", "drexjj/meshtrx")
    owner, repo = owner_repo.split("/")
    return "https://%s.github.io/%s/" % (owner.lower(), repo)


def classify(name):
    """Which download button an asset belongs to."""
    n = name.lower()
    if n.endswith(".apk"):
        return "android"
    if n.endswith(".exe"):
        return "windows"
    if "macos-arm64" in n:
        return "macos-arm64"
    if "macos-intel" in n:
        return "macos-intel"
    if "linux-arm64" in n or "linux-aarch64" in n:
        return "linux-arm64"          # Raspberry Pi, 64-bit
    if "linux" in n and (n.endswith(".tar.gz") or n.endswith(".appimage")):
        return "linux"
    return None


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    rel, out = sys.argv[1], sys.argv[2]
    if os.path.exists(out):
        shutil.rmtree(out)
    shutil.copytree(os.path.join(ROOT, "site"), out)
    fwdir = os.path.join(out, "firmware")
    os.makedirs(fwdir, exist_ok=True)

    release = load(os.path.join(rel, "release.json")) or {}
    versions = load(os.path.join(rel, "meshtrx-release.json")) or {}
    firmware = load(os.path.join(rel, "meshtrx-firmware.json"))
    assets = {a["name"]: a for a in release.get("assets", [])}

    page = {
        "tag": release.get("tagName"),
        "published": release.get("publishedAt"),
        "url": release.get("url"),
        "versions": versions,
        "downloads": {},
        "firmware": None,
    }

    for name, a in assets.items():
        key = classify(name)
        if key:
            page["downloads"][key] = {"name": name, "url": a.get("url"), "size": a.get("size")}

    if firmware:
        boards = []
        for b in firmware["boards"]:
            parts = []
            for p in b["parts"]:
                shutil.copyfile(os.path.join(rel, p["file"]), os.path.join(fwdir, p["file"]))
                parts.append({"path": p["file"], "offset": p["offset"]})
            manifest = {
                "name": "MeshTRX for " + b["name"],
                "version": firmware["version"],
                # Leaves saved settings (call sign, channel, key) alone unless "Erase" is ticked
                "new_install_prompt_erase": True,
                "builds": [{"chipFamily": b["chip"], "parts": parts}],
            }
            with open(os.path.join(fwdir, "manifest-%s.json" % b["id"]), "w") as f:
                json.dump(manifest, f, indent=2)
            full = assets.get(b["full"], {})
            boards.append({"id": b["id"], "name": b["name"],
                           "full": {"name": b["full"], "url": full.get("url"), "size": full.get("size")}})
            print("  %-6s %d parts" % (b["id"], len(parts)))
        page["firmware"] = {"version": firmware["version"], "band": firmware.get("band"), "boards": boards}

    with open(os.path.join(out, "release.json"), "w") as f:
        json.dump(page, f, indent=2)

    # The apps' update check (UpdateChecker.kt, update_check.py): same shape as the
    # original project's latest.json, pointing at this page.
    if versions:
        site = site_url()
        latest = {
            "app": {"version": versions["android"]["version"], "code": versions["android"]["code"],
                    "url": site + "#download"},
            "firmware": {"version": versions["firmware"]},
            "desktop": {"version": versions["desktop"], "page": site + "#download"},
        }
        with open(os.path.join(out, "latest.json"), "w") as f:
            json.dump(latest, f, indent=2)

    print("Site written to %s (release %s)" % (out, page["tag"] or "none yet"))


if __name__ == "__main__":
    main()
