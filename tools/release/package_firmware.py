#!/usr/bin/env python3
"""Package the release firmware for the GitHub release and the web flasher.

    python tools/release/package_firmware.py <out-dir>

Run it from the repository root after building the release boards:

    pio run -d firmware -e heltec_wifi_lora_32_V3 -e heltec_wifi_lora_32_V4 -e heltec_wifi_lora_32_V43 \
        -e lilygo_t_deck -e heltec_wireless_tracker -e heltec_wireless_tracker_v2 -e lilygo_t3s3 -e seeed_xiao_s3

For each board it reads .pio/build/<env>/flash_parts.json (written by
firmware/tools/flash_parts.py) and writes to <out-dir>:

  meshtrx-firmware-<board>-<version>.bin        the app, flashed at 0x10000 (updates)
  meshtrx-firmware-<board>-<version>-full.bin   everything merged, flashed at 0x0
                                                (fresh boards; wipes saved settings)
  meshtrx-firmware-<board>-bootloader.bin       \\
  meshtrx-firmware-<board>-partitions.bin        > the pieces the web flasher writes
  meshtrx-firmware-<board>-boot_app0.bin        /  one by one at their own offsets
  meshtrx-firmware.json                         what is where, for the web flasher

The merge uses esptool 4.x (pip install "esptool==4.8.1").
"""
import json
import os
import re
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
FIRMWARE = os.path.join(ROOT, "firmware")

BOARDS = [  # PlatformIO env, id in file names, name shown on the page
    ("heltec_wifi_lora_32_V3", "v3", "Heltec WiFi LoRa 32 V3"),
    ("heltec_wifi_lora_32_V4", "v4", "Heltec WiFi LoRa 32 V4 (rev 4.2)"),
    ("heltec_wifi_lora_32_V43", "v4.3", "Heltec WiFi LoRa 32 V4.3"),
    ("lilygo_t_deck", "tdeck", "LilyGO T-Deck / T-Deck Plus"),
    ("heltec_wireless_tracker", "tracker", "Heltec Wireless Tracker V1.1"),
    ("heltec_wireless_tracker_v2", "tracker-v2", "Heltec Wireless Tracker V2"),
    ("lilygo_t3s3", "t3s3", "LilyGO T3-S3 (SX1262)"),
    ("seeed_xiao_s3", "xiao-s3", "Seeed XIAO ESP32S3 & Wio-SX1262 kit"),
]
CHIP_FAMILY = {"esp32s3": "ESP32-S3", "esp32": "ESP32"}


def firmware_version():
    with open(os.path.join(FIRMWARE, "src", "version.h"), encoding="utf-8") as f:
        m = re.search(r'#define\s+FW_VERSION\s+"([^"]+)"', f.read())
    if not m:
        sys.exit("FW_VERSION not found in firmware/src/version.h")
    return m.group(1)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    version = firmware_version()
    boards = []
    for env, bid, name in BOARDS:
        bdir = os.path.join(FIRMWARE, ".pio", "build", env)
        listing = os.path.join(bdir, "flash_parts.json")
        if not os.path.isfile(listing):
            sys.exit("%s missing: build %s first" % (listing, env))
        with open(listing) as f:
            info = json.load(f)
        prefix = "meshtrx-firmware-%s" % bid
        parts, merge_args, app_file = [], [], None
        for p in info["parts"]:
            if p.get("app"):
                dest = "%s-%s.bin" % (prefix, version)
                app_file = dest
            else:
                dest = "%s-%s" % (prefix, os.path.basename(p["file"]))
            shutil.copyfile(p["file"], os.path.join(out, dest))
            parts.append({"file": dest, "offset": p["offset"]})
            merge_args += [hex(p["offset"]), p["file"]]
        full = "%s-%s-full.bin" % (prefix, version)
        mcu = info.get("mcu", "esp32s3")
        subprocess.check_call([
            sys.executable, "-m", "esptool", "--chip", mcu, "merge_bin",
            "-o", os.path.join(out, full),
            # keep the flash settings the bootloader was built with
            "--flash_mode", "keep", "--flash_freq", "keep", "--flash_size", "keep",
        ] + merge_args)
        boards.append({"id": bid, "env": env, "name": name,
                       "chip": CHIP_FAMILY.get(mcu, mcu.upper()),
                       "app": app_file, "full": full, "parts": parts})
        print("  %-26s %s, %d bytes" % (env, full, os.path.getsize(os.path.join(out, full))))
    with open(os.path.join(out, "meshtrx-firmware.json"), "w") as f:
        json.dump({"version": version, "band": "US915", "boards": boards}, f, indent=2)
    print("Firmware %s packaged in %s" % (version, out))


if __name__ == "__main__":
    main()
