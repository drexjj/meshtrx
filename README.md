# MeshTRX

**Decentralized voice mesh network over LoRa + BLE**

MeshTRX is an open-source communication system that provides PTT voice, text messaging, file transfer, and GPS tracking over LoRa radio — independent of cellular networks and internet.

```
[Phone A] <--BLE--> [Heltec A] <--LoRa 915MHz--> [Heltec B] <--BLE--> [Desktop B]
```

## Features

- **Voice** — Codec2 3200 bps, PTT and VOX modes, roger beep, noise gate; a
  single transmission is capped at 10 seconds so the half-duplex channel never
  stays occupied, with a countdown on the button and the same limit enforced in
  firmware
- **Desktop client** — Windows, Linux and macOS (Python + PySide6), same
  features over the same BLE protocol
- **Messaging** — Text chat up to 84 chars, broadcast or direct
- **Files** — Photo and file transfer up to 100 KB over LoRa (about 55 KB on Heltec V3)
- **Map & Radar** — OpenStreetMap + tactical radar with zoom and contrast, peer positions via GPS
- **Splash screen** — Animated launch screen with version info
- **Calls** — All-call, private, group (up to 8 members)
- **104 Channels** — US915 band (902–928 MHz), 250 kHz spacing, with a noise
  scan that shows where the band is quietest and a broadcast command that moves
  the whole group to a new channel at once, repeater included
- **Repeater** — Store & forward mode with WiFi web monitoring; it marks itself
  in its beacon, so radios nearby see it in the network summary on their main
  screen
- **Localization** — English and Russian

## Hardware

- **Device**: Heltec WiFi LoRa 32 [V3](https://heltec.org/project/wifi-lora-32-v3/) or V4 (ESP32-S3 + SX1262)
- **Also supported**: [LilyGO T-Deck / T-Deck Plus](https://lilygo.cc/products/t-deck-plus) as a
  standalone handset (keyboard, screen, mic and speaker: no phone needed; the Plus adds GPS), and the
  [Heltec Wireless Tracker](https://heltec.org/project/wireless-tracker/) V1.1 and V2 (GPS and a colour
  screen), the LilyGO T3-S3 (SX1262 version) and the Seeed XIAO ESP32S3 & Wio-SX1262 kit. All of
  them pair with the apps, and all boards talk to each other
- **Board revisions**: V4 comes as rev 4.2 (GC1109 front-end) and rev 4.3
  (KCT8103L). They need different firmware builds — see the table in the
  [User Guide](docs/USER_GUIDE.md#hardware)
- **Client**: Android 5.0+ with BLE, or a desktop running the Python client
- **Range**: measured in the field, not on paper. Solid voice up to ~1.2 miles, text
  further out; in dense city blocks voice starts dropping at around 0.6 mile. The
  3+ mile figure holds for true line of sight. Voice gives up before text does:
  speech needs a dozen packets in a row, a message needs one lucky gap

## Download and flash

**https://drexjj.github.io/meshtrx/** — flash the Heltec V3, V4, V4.3, Wireless Tracker or the
LilyGO T-Deck straight from
the browser (Chrome or Edge) and download the Android, Windows, macOS, Linux and
Raspberry Pi (64-bit) apps.

Releases are built by GitHub Actions: bump the versions, then push a tag such as
`v4.4.42`. `.github/workflows/release.yml` builds the firmware, the APK and the
desktop clients, publishes them as one release and updates the website.

## Quick Start

### Flash firmware

```bash
cd firmware
pio run -e heltec_wifi_lora_32_V3  --target upload --upload-port /dev/ttyUSB0   # V3
pio run -e heltec_wifi_lora_32_V4  --target upload --upload-port /dev/ttyUSB0   # V4 rev 4.2
pio run -e heltec_wifi_lora_32_V43 --target upload --upload-port /dev/ttyUSB0   # V4 rev 4.3
pio run -e lilygo_t_deck           --target upload --upload-port /dev/ttyACM0   # T-Deck / T-Deck Plus
pio run -e heltec_wireless_tracker --target upload --upload-port /dev/ttyACM0   # Wireless Tracker V1.1
pio run -e heltec_wireless_tracker_v2 --target upload --upload-port /dev/ttyACM0  # Wireless Tracker V2
pio run -e lilygo_t3s3             --target upload --upload-port /dev/ttyACM0   # T3-S3 (SX1262)
pio run -e seeed_xiao_s3           --target upload --upload-port /dev/ttyACM0   # XIAO ESP32S3 kit
```

### Build and install Android app

```bash
cd android/MeshTRX
./gradlew assembleDebug
adb install -r app/build/outputs/apk/site/debug/app-site-debug.apk
```

### Run the desktop client

```bash
python3 -m venv .venv
.venv/bin/pip install -r desktop/requirements.txt
.venv/bin/python desktop/run.py
```

### Connect

1. Open MeshTRX app → Settings → Connect
2. Press button on device (>1 sec) to show PIN
3. Enter PIN in app
4. Start talking!

## Project Structure

```
meshtrx/
├── firmware/              # ESP32 firmware (PlatformIO + Arduino)
│   ├── src/
│   │   ├── main.cpp       # FreeRTOS tasks, BLE commands, LoRa RX/TX
│   │   ├── lora_radio.*   # SX1262 driver, 23 channels
│   │   ├── ble_service.*  # NimBLE NUS, 40+ commands
│   │   ├── audio_codec.*  # Codec2 3200 wrapper
│   │   ├── oled_display.* # SSD1306 128x64
│   │   ├── packet.h       # All LoRa packet structures
│   │   ├── repeater.*     # Store & forward repeater
│   │   ├── wifi_monitor.* # HTTP status page for repeater
│   │   ├── battery.*      # ADC voltage reading
│   │   ├── beacon.*       # Periodic position beacon
│   │   ├── vox.*          # Voice-activated TX
│   │   ├── roger_beep.*   # End-of-transmission tone
│   │   └── call_manager.* # Call system (all/private/group)
│   └── lib/codec2/        # Codec2 1.2.0 (modes 1200 + 3200)
├── android/MeshTRX/       # Android app (Kotlin)
│   └── app/src/main/
│       ├── java/.../
│       │   ├── SplashActivity.kt        # Animated launch screen
│       │   ├── MainActivity.kt
│       │   ├── MeshTRXService.kt        # Foreground service
│       │   ├── BleManager.kt            # BLE connection
│       │   ├── AudioEngine.kt           # Record/playback + Codec2
│       │   ├── LocationHelper.kt        # GPS location provider
│       │   ├── model/Models.kt          # Data classes
│       │   └── ui/                      # UI fragments & views
│       │       ├── VoiceFragment.kt     # PTT/VOX tab
│       │       ├── MessagesFragment.kt  # Chat tab
│       │       ├── FilesFragment.kt     # File transfer tab
│       │       ├── MapFragment.kt       # OpenStreetMap tab
│       │       ├── SettingsFragment.kt  # Settings tab
│       │       ├── RadarView.kt         # Tactical radar view
│       │       ├── PttButtonView.kt     # Custom PTT button
│       │       └── CallPickerSheet.kt   # Call target picker
│       ├── jni/                         # Codec2 JNI (C/C++)
│       └── res/                         # Layouts, strings (en/ru)
├── web/                  # Public website (Next.js)
│   └── src/
│       ├── app/          # Pages: /, /download, /flash, /docs, /about
│       ├── components/   # React components
│       └── lib/          # Constants, i18n, flash utils
├── desktop/              # Desktop client (Python + PySide6)
│   └── meshtrx_desktop/
│       ├── protocol.py   # BLE packet formats — single source of truth
│       ├── link.py       # Connection, endless reconnect, transfers
│       ├── codec2.py     # Native codec via ctypes
│       ├── audio.py      # Mic and speaker, 20 ms frames
│       ├── client.py     # Core: network state, voice, files, calls
│       └── ui/           # Voice, messages, files, map, settings, diagnostics
├── docs/
│   ├── USER_GUIDE.md      # Full user documentation
│   └── ROADMAP.md         # What is next and what was deliberately dropped
├── MESHTRX_SPEC.md         # Technical specification
├── PROJECT_LOG.md           # Development log
└── README.md                # This file
```

## Radio Parameters

| Parameter | Value |
|-----------|-------|
| Frequency | 902.125–927.875 MHz (US915, FCC Part 15) |
| Channels | 104 (250 kHz spacing), default channel 60 — 917.125 MHz |
| Modulation | LoRa SF7 / BW250 / CR 4/7 |
| TX Power | 1–22 dBm (default 14) |
| Audio Codec | Codec2 3200 bps |
| Voice Packet | 39 bytes: 7 header + 32 payload |
| Speech per Packet | 80 ms (4 Codec2 frames of 20 ms) |
| Time on Air | ~53 ms per voice packet |

## Website

- **https://meshtrx.com** | **https://meshtrx.ru**
- Telegram: **https://t.me/MeshTRX**

## Documentation

- **[User Guide](docs/USER_GUIDE.md)** — full feature documentation, settings reference, usage scenarios
- **[Technical Spec](MESHTRX_SPEC.md)** — packet formats, BLE protocol, radio parameters
- **[Roadmap](docs/ROADMAP.md)** — what is planned, what is blocked and why
- **[Project Log](PROJECT_LOG.md)** — development history and changelog
- **[Desktop client](desktop/README.md)** — build, dependencies, internals

## Dependencies

### Firmware (PlatformIO)
- [RadioLib](https://github.com/jgromes/RadioLib) 6.4+ — SX1262 LoRa driver
- [NimBLE-Arduino](https://github.com/h2zero/NimBLE-Arduino) 1.4+ — BLE stack
- [U8g2](https://github.com/olikraus/u8g2) 2.35+ — OLED display
- [LovyanGFX](https://github.com/lovyan03/LovyanGFX) 1.2+ — colour screens (T-Deck, Wireless Tracker)
- [TinyGPSPlus](https://github.com/mikalhart/TinyGPSPlus) 1.1+ — GPS (T-Deck Plus, Wireless Tracker)
- ES7210 microphone driver from LilyGO's T-Deck examples (Espressif, MIT; in `firmware/lib/es7210`)
- [ArduinoJson](https://github.com/bblanchon/ArduinoJson) 7.0+ — JSON parsing
- [Codec2](https://github.com/drowe67/codec2) 1.2.0 — Voice codec (included)

### Desktop
- Python 3.10+, [PySide6](https://doc.qt.io/qtforpython/) — UI
- [bleak](https://github.com/hbldh/bleak) — cross-platform BLE
- [sounddevice](https://python-sounddevice.readthedocs.io/) — audio I/O
- libcodec2 from the system, loaded via ctypes

### Android
- Target SDK 34, Min SDK 21
- [osmdroid](https://github.com/osmdroid/osmdroid) — OpenStreetMap
- Codec2 via JNI (native C library included)

## License

This project is licensed under the **Creative Commons Attribution-NonCommercial 4.0 International License (CC BY-NC 4.0)**.

You are free to:
- **Share** — copy and redistribute the material in any medium or format
- **Adapt** — remix, transform, and build upon the material

Under the following terms:
- **Attribution** — You must give appropriate credit and indicate if changes were made
- **NonCommercial** — You may not use the material for commercial purposes

Full license text: https://creativecommons.org/licenses/by-nc/4.0/

## Contributing

Contributions are welcome! Please open an issue or pull request.

## Author

**Stanislav Butkovsky** — [GitHub](https://github.com/StanislavButkovsky)
