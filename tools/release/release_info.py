#!/usr/bin/env python3
"""Write what a release contains, read from the sources it was built from.

    python tools/release/release_info.py <tag> <json-out> <notes-out>

<json-out> (meshtrx-release.json, attached to the release) gives the website the
version of each part; <notes-out> is the top of the release description.
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def grab(path, pattern):
    with open(os.path.join(ROOT, path), encoding="utf-8") as f:
        m = re.search(pattern, f.read())
    if not m:
        sys.exit("%s: %s not found" % (path, pattern))
    return m.group(1)


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    tag, json_out, notes_out = sys.argv[1:]
    owner_repo = os.environ.get("GITHUB_REPOSITORY", "drexjj/meshtrx")
    owner, repo = owner_repo.split("/")
    site = "https://%s.github.io/%s/" % (owner.lower(), repo)
    info = {
        "tag": tag,
        "firmware": grab("firmware/src/version.h", r'#define\s+FW_VERSION\s+"([^"]+)"'),
        "android": {
            "version": grab("android/MeshTRX/app/build.gradle", r'versionName\s+"([^"]+)"'),
            "code": int(grab("android/MeshTRX/app/build.gradle", r"versionCode\s+(\d+)")),
        },
        "desktop": grab("desktop/meshtrx_desktop/__init__.py", r'__version__\s*=\s*"([^"]+)"'),
        "band": "US915",
        "site": site,
    }
    with open(json_out, "w") as f:
        json.dump(info, f, indent=2)
    with open(notes_out, "w") as f:
        f.write(
            "**Flash your radio from the browser and download the apps: %s**\n\n"
            "| Part | Version |\n|---|---|\n"
            "| Radio firmware (Heltec V3, V4, V4.3) | %s |\n"
            "| Android app | %s |\n"
            "| Desktop client (Windows, macOS, Linux, Raspberry Pi) | %s |\n\n"
            "Band: US 902–928 MHz (104 channels, 250 kHz).\n\n"
            "Firmware files: `-full.bin` flashes at `0x0` on a fresh board (it wipes saved "
            "settings); the plain `.bin` is the app alone, for `0x10000`.\n"
            % (site, info["firmware"], info["android"]["version"], info["desktop"]))
    print(json.dumps(info, indent=2))


if __name__ == "__main__":
    main()
