# PlatformIO post-build step for the release boards: lists what goes where in flash.
#
# Writes .pio/build/<env>/flash_parts.json: the bootloader, partition table and
# boot_app0 with their offsets (as the platform itself would flash them), plus the
# app at its offset. scripts/package_firmware.py reads it to name the release files,
# build the merged "full" image and the web flasher's manifest.
#
# It only reads build settings and never touches the build itself: if anything here
# goes wrong it prints a warning and the firmware build carries on.
Import("env")  # noqa: F821  (provided by PlatformIO)
import json
import os


def write_parts(source, target, env):
    try:
        build_dir = env.subst("$BUILD_DIR")
        parts = []
        for offset, image in env.get("FLASH_EXTRA_IMAGES", []):  # bootloader, partitions, boot_app0
            parts.append({"offset": int(str(env.subst(offset)), 0), "file": env.subst(image)})
        app_off = env.subst("$ESP32_APP_OFFSET") or "0x10000"
        parts.append({"offset": int(app_off, 0),
                      "file": env.subst("$BUILD_DIR/${PROGNAME}.bin"), "app": True})
        info = {
            "mcu": env.BoardConfig().get("build.mcu", "esp32s3"),
            "flash_size": env.BoardConfig().get("upload.flash_size", ""),
            "parts": parts,
        }
        with open(os.path.join(build_dir, "flash_parts.json"), "w") as f:
            json.dump(info, f, indent=2)
        print("flash_parts.json:", ", ".join("0x%x %s" % (p["offset"], os.path.basename(p["file"])) for p in parts))
    except Exception as e:  # noqa: BLE001
        print("flash_parts.py: could not list flash parts:", e)


env.AddPostAction("$BUILD_DIR/${PROGNAME}.bin", write_parts)  # noqa: F821
