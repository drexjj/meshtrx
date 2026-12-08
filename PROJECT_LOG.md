# MeshTRX — Project Log

> This file is updated automatically as work on the project proceeds.
> Last update: 2026-08-28 (v4.4.4 in production, Telegram bridge on the server)

---

## Overview

**MeshTRX** — a decentralized voice mesh network over LoRa + BLE.
- Domain: meshtrx.com
- Android package: com.meshtrx.app
- BLE name: MeshTRX-XXXX

---

## Hardware

- **Device**: Heltec WiFi LoRa 32 V3 (ESP32-S3 + SX1262)
- **MAC of the connected one**: 10:51:DB:52:7E:88
- **USB port**: /dev/ttyUSB0 (CP2102)
- **Android phone**: Huawei HRX6R20C15006006 (connected over USB, authorized for ADB)

---

## Completed work

### 1. ESP32 firmware (firmware/) — DONE ✓

**Date**: 2026-03-17

**Files**:
- `platformio.ini` — PlatformIO config (Heltec V3, RadioLib 6.6.0, NimBLE 1.4.3, U8g2 2.36.18, ArduinoJson 7.4.3)
- `src/packet.h` — all LoRa packet structures (audio 0xA0, text 0xB0, files 0xC0-C3, beacon 0xD0, calls 0xE0-E6)
- `src/lora_radio.h/.cpp` — SX1262, 23 channels (863.15-869.75 MHz, 300 kHz step), SF7, BW250
- `src/ble_service.h/.cpp` — NimBLE NUS, 36+ BLE commands (0x01-0x24)
- `src/oled_display.h/.cpp` — SSD1306 128x64, Vext GPIO36 power, two modes + 60 s auto-sleep
- `src/audio_codec.h/.cpp` — Codec2 1200bps wrapper (6 bytes/frame, 8 frames/packet = 48 bytes)
- `src/vox.h/.cpp` — VOX state machine (IDLE→ATTACK→ACTIVE→HANGTIME)
- `src/roger_beep.h/.cpp` — 5 tone types (temporarily disabled — caused a BLE disconnect)
- `src/beacon.h/.cpp` — beacon task, CRC16-CCITT, PEER_SEEN
- `src/repeater.h/.cpp` — Store&Forward repeater, dedup 64×30 s
- `src/call_manager.h/.cpp` — ALL/PRIVATE/GROUP/EMERGENCY calls
- `src/main.cpp` — FreeRTOS tasks (LoRa Core 0, BLE Core 1, Beacon Core 1)
- `lib/codec2/` — Codec2 1.2.0 (minimal set for mode 1200) + all codebooks

**Size**: RAM 23.2%, Flash ~20%

**Build fixes** (chronologically):
1. `codec2/version.h` — created manually
2. `beacon.h`, `call_manager.h` — `#include <stddef.h>` for `size_t`
3. `audio_codec.cpp` — `#include <Arduino.h>` for Serial
4. `vox.cpp` — `timerStart` → `voxTimerStart` (conflict with the ESP32 HAL)
5. `lora_radio.cpp` — removed `radio.setDutyCycle()` (doesn't exist in RadioLib)
6. `ble_service.cpp` — NimBLE 1.4.x callbacks (`NimBLEConnInfo&` → `ble_gap_conn_desc*`)
7. `main.cpp` — `containsKey()` → `doc["key"].is<T>()` (ArduinoJson 7)
8. `platformio.ini` — `ARDUINO_USB_CDC_ON_BOOT=0`, `ARDUINO_LOOP_STACK_SIZE=16384`
9. `oled_display.cpp` — Vext GPIO36 LOW to power the OLED
10. `main.cpp` — `nvs_flash_init()` / `nvs_flash_erase()`
11. Codebooks generated with the `generate_codebook` utility (codebook.c, codebookd.c, codebookjmv.c, codebookge.c, codebooknewamp1*.c, codebooknewamp2*.c)
12. `audio_codec.h` — FRAME_BYTES=6 (not 8), FRAMES_PER_PKT=8 (Codec2 1200 = 48 bits = 6 bytes)
13. `main.cpp` — roger beep disabled on PTT_END (it blocked BLE → disconnect)
14. `main.cpp` — LED indication: TX=on, BLE=flash/5 s, no BLE=blink/300 ms
15. `oled_display.cpp` — screen auto-sleep after 60 s, `oledWake()`/`oledSleepTick()`/`oledOff()`
16. `main.cpp` — short press of the USER button = wakes the screen; OLED updated every 500 ms from bleTask

### 2. Renaming MeshTalk → MeshTRX — DONE ✓

**Date**: 2026-03-17

Replaced in all firmware and Android files. Call sign: MT- → TX-.

### 3. Android app (android/MeshTRX/) — DONE ✓

**Date**: 2026-03-17

**Files**:
- `build.gradle` (project) — Gradle 8.5, Kotlin 1.9.22, AGP 8.2.2
- `app/build.gradle` — minSdk 26, targetSdk 34, NDK 26.1.10909125, Codec2 JNI CMake
- `AndroidManifest.xml` — BLE, Audio, Location, FileProvider
- `app/src/main/jni/CMakeLists.txt` — native Codec2 build (24 .c files)
- `app/src/main/jni/codec2_jni.cpp` — JNI: init/encode/decode/free
- `app/src/main/jni/codec2/` — full copy of Codec2 + all codebooks
- `Codec2Wrapper.kt` — Kotlin JNI wrapper (6 bytes/frame, 8 frames/packet)
- `BleManager.kt` — BLE scan/connect/disconnect, NUS, @Synchronized send(), all commands
- `AudioEngine.kt` — recording/playback 8kHz mono, Codec2, RMS, PTT and VOX monitoring modes
- `VoxEngine.kt` — VOX state machine on Android (IDLE→ATTACK→ACTIVE→HANGTIME)
- `MainViewModel.kt` — MVVM, LiveData, PTT/VOX modes, peers, messages, BLE data handling
- `MainActivity.kt` — UI: PTT, VOX switch, VU meter, threshold/hangtime sliders, chat, channels
- `activity_main.xml` — layout with VOX controls
- `res/values/` — Material themes, strings
- `res/xml/file_paths.xml` — FileProvider
- `gradlew` + `gradle-wrapper.jar` — Gradle wrapper 8.5

**Build fixes**:
1. NDK 25 corrupted → NDK 26.1.10909125 specified in build.gradle
2. Missing codebook.c and codebookd.c (lsp_cb, lsp_cbd) — generated
3. `AudioEngine.kt` — `poll(TimeUnit, Long)` → `poll(Long, TimeUnit)`
4. `MainViewModel.kt` — `ByteArray.indexOf(Byte, Int)` → `indexOfFirst`
5. `Codec2Wrapper.kt` — FRAME_BYTES=6, FRAMES_PER_PACKET=8 (ArrayIndexOutOfBounds crash)
6. `MainViewModel.kt` — `sendPttEnd()` via a Thread with a 100 ms delay (BLE disconnect fix)
7. `BleManager.kt` — `send()` @Synchronized + try-catch

**APK**: builds, installs via ADB, the BLE connection works.

### 4. VOX system — DONE ✓

**Date**: 2026-03-17

Implemented on the Android side (the spec's recommendation for v1):
- `VoxEngine.kt` — state machine: IDLE→ATTACK(50 ms)→ACTIVE→HANGTIME(800 ms)→IDLE
- `AudioEngine.kt` — `startVoxMonitoring()` mode: the microphone listens constantly, RMS goes to VoxEngine, encoding only when `sendAudio=true`
- `MainViewModel.kt` — PTT/VOX switching, onTxActivated/onTxDeactivated callbacks
- `MainActivity.kt` — SwitchMaterial PTT/VOX, VU meter ProgressBar, threshold SeekBar (0-5000) and hangtime (200-2000 ms)
- In VOX mode the PTT button is hidden, the VU meter and settings are shown

### 5. OLED auto-sleep + LED indication — DONE ✓

**Date**: 2026-03-17

**OLED**:
- The screen turns off 60 s after the last activity (setPowerSave)
- Short press of the USER button (GPIO0) — wakes the screen for 60 s
- Incoming messages/peers wake the screen automatically (oledShowMessage calls oledWake)
- Updated every 500 ms from bleTask (channel, RSSI, SNR, BLE status, PTT/VOX)

**LED (GPIO35)**:
- TX active: steadily on
- BLE connected: a short flash every 5 s
- Waiting for BLE: fast blink every 300 ms

**USER button (GPIO0)**:
- Short press: turn the OLED on for 60 s
- Hold >3 s: toggle normal/repeater mode
- Hold >5 s (during SOS): cancel SOS

---

## Known issues / TODO

1. **Roger Beep** — disabled, causes a BLE disconnect (needs to be sent asynchronously through a queue)
2. **NVS errors** — `nvs_open failed: NOT_FOUND` on first launch (not critical, namespaces are created on the first write)
3. **Full voice test** — requires a second Heltec V3 device
4. **Android UI** — a single screen for now; the spec needs 4 tabs (Voice, Messages, Files, Network) + Settings + map
5. **File transfer** — not implemented in Android
6. **OpenStreetMap map** — not implemented
7. **Call system** — implemented in the firmware, the Android UI isn't done

---

## Installed tools

- PlatformIO 6.1.19
- CMake (pip3)
- Android SDK: /home/datasub/Android/Sdk (build-tools 34/35, platforms 31/34/35, NDK 26, CMake 3.22.1)
- ADB: works, the phone is authorized
- Gradle 8.5 (wrapper)

---

## Current plan: next stages

### STAGE: Background audio — NEXT
- Audio keeps playing while the app is minimized
- Notification actions: Mute, Disconnect

### STAGE: Call system UI
- IncomingCallOverlay, buzzer/vibration
- Volume control by listening mode

### STAGE: Roger Beep (asynchronous)
### STAGE: File/photo transfer
### STAGE: Map + GPS

### 6. BLE PIN authorization at the app level — DONE ✓

**Date**: 2026-03-18

- BLE security removed (NimBLE pairing didn't work reliably on Huawei)
- The PIN is checked at the app level: ESP32 command 0x25 PIN_CHECK / 0x26 PIN_RESULT
- The PIN is derived from the MAC, shown on the OLED when the USER button is pressed
- Authorized devices are saved in SharedPreferences (no repeated PIN needed)
- Long press "Connect" → "New device" → reset authorizations → 5 s scan → list → PIN
- Auto-connect to the last device on launch/onResume

### 7. Specification v2 updated — DONE ✓

**Date**: 2026-03-18

Added to MESHTRX_SPEC.md:
- §12: Listening modes (listen to all / mine only)
- §12.2: Call sound priority
- §12.3: Buzzer/vibration according to the AudioManager setting
- §12.4: Foreground Service (MeshTRXService)
- §12.5: The call process (sender/receiver)
- §13: Android v2 structure — multi-screen (4 tabs with wireframes)
- §14: v2 implementation stages (7 stages)

### 8. v2 architecture: Service + 4 tabs — DONE ✓

**Date**: 2026-03-18

- MeshTRXService (Foreground Service) owns BLE, Audio, VOX
- ServiceState singleton for service-to-UI communication
- 4 tabs: VoiceFragment, MessagesFragment, FilesFragment, SettingsFragment
- BottomNavigationView with show/hide of fragments
- MainViewModel removed, the logic is in the Service
- model/Models.kt: BleState, TxMode, ListenMode, Peer, ChatMessage, RecentCall

### 9. CallPickerSheet + Recent Calls + Peer Persistence — DONE ✓

**Date**: 2026-03-18

- CallPickerSheet BottomSheet: Stations/Groups tabs, RecyclerView
- Sorting: by signal / by name / by distance (Haversine)
- Peers from the PEER_SEEN beacon (full data + coordinates) and from text messages (minimal)
- Peers are saved in SharedPreferences and loaded at startup
- Auto-cleanup by timeout (configurable 15 min-24 h, 60 min by default)
- Peers in groups are protected from cleanup
- Recent calls: the last 5 on the Voice screen with a redial button, saved

### 10. Dark tactical theme — DONE ✓

**Date**: 2026-03-18

Per MESHTRX_DESIGN_SPEC.md:
- Colors.kt: full color palette
- PttButtonView: a custom round button IDLE/TX/RX/VOX with an animation of expanding waves by RMS
- VOX: the button shows "VOX", waves on voice, settings moved to Settings
- Header: call sign large (#e8e8e8) + device name in a half-tone (#555555)
- Colored RSSI (green/yellow/red)
- Buttons: ALL (blue) CALL (green) SOS (red) with a divider
- All backgrounds #141414, navbar #111111

### 11. Call sign from settings — DONE ✓

**Date**: 2026-03-18

- The call sign is set in Settings → "Apply"
- Saved in SharedPreferences + sent to the ESP32 via SET_SETTINGS callsign
- The ESP32 parses callsign from the JSON, saves it to NVS via beaconSetCallSign()
- The header shows the user's call sign, not the generated TX-XXXX
- Loaded automatically at launch

### 12. Incoming call system — DONE ✓

**Date**: 2026-03-18

- IncomingCallActivity: a full-screen overlay over the lock screen
  - PRIVATE: Accept/Decline buttons, green accent
  - ALL: Close button, blue accent
  - GROUP: Accept/Decline, yellow accent
  - EMERGENCY: red screen, SOS, coordinates, can't be closed with back
- CallRinger: buzzer/vibration according to the AudioManager mode
  - Normal → ringtone + vibration
  - Vibrate → vibration only
  - Silent → vibration for PRIVATE/EMERGENCY, nothing for ALL
  - Patterns: EMERGENCY alarm, PRIVATE 3 pulses, GROUP 2, ALL 1
- Parsing CMD_INCOMING_CALL (0x1F) with filtering by ListenMode
- Parsing CMD_CALL_STATUS (0x20) for cancellation
- acceptCall()/rejectCall() over BLE
- Audio RX takes callActive into account (PRIVATE_ONLY + an accepted call → audio plays)
- 30 s auto-dismiss timer
- CallType enum, IncomingCall data class

### 13. Asynchronous Roger Beep — DONE ✓

**Date**: 2026-03-18

- The Roger Beep is sent from loraTask (Core 0), not from the BLE callback
- PTT_END sets the `rogerBeepPending` flag, loraTask picks it up
- pcmBuf[6400] made static (it was 12.8 KB on the stack → crash)
- loraTask stack increased 8192 → 16384 (Codec2 encode ~4-6 KB)
- Fixed the Guru Meditation "Stack canary watchpoint triggered (lora)"
- PTT touch: requestDisallowInterceptTouchEvent — the ScrollView doesn't steal ACTION_UP
- Tested 30+ PTT cycles without a single crash

### 14. Both devices flashed with v2.7 — DONE ✓

**Date**: 2026-03-18

- MeshTRX-7E88 and MeshTRX-6770 on the same firmware
- Roger Beep, 16K loraTask stack, async beep, all fixes

### 15. Shared header + disabled states — DONE ✓

**Date**: 2026-03-18

- The header (call sign + device name + connection status) moved to activity_main.xml
- Visible on all 4 tabs, observers in MainActivity
- Removed the duplicate header from fragment_voice.xml
- Without a BLE connection these are disabled (gray):
  - PTT button, VOX toggle, call buttons (Voice)
  - Input field + send button (Messages)
  - "Apply" button (Settings)
- The connect button in Settings is always active

### 16. File/photo transfer — DONE ✓

**Date**: 2026-03-18

- ImageProcessor.kt: resize 160x120, JPEG 40%, EXIF rotate
- FilesFragment: photo picker, file picker, preview, sending
- Protocol: FILE_START header + FILE_CHUNK (200 bytes, 200 ms interval)
- Progress: local update on every chunk (setValue on the main thread)
- Resending updates the existing entry (doesn't duplicate it)
- Tapping a row: a dialog with a preview + Share/Retry/Delete
- Share via FileProvider + the standard Android intent
- History: saved in SharedPreferences, loaded at startup
- Settings: retention period 7/14/30/90 days
- Retry/delete buttons in the list row
- Receiving files: parsing FILE_RECV and FILE_PROGRESS from the ESP32

### 17. Storing files on disk + addressed transfer — DONE ✓

**Date**: 2026-03-19

**Data storage**:
- File data is saved in `files/transfers/` (internal storage)
- File name: `{timestamp}_{filename}` for uniqueness
- `localPath` is stored in SharedPreferences together with the metadata
- When removed from the list — the file is deleted from disk
- When the retention period expires — files are deleted automatically
- Retry/Share work after a restart (loaded from disk via `loadData()`)

**Addressed file transfer**:
- A `dest[2]` field added to `LoRaFileHeader` and `LoRaFileChunk` (packet.h)
- `0x0000` = broadcast, otherwise the last 2 bytes of the recipient's MAC
- The ESP32 filters: ignores packets that are neither for it nor broadcast
- Android: `FileDestPickerSheet` (BottomSheet + RecyclerView) — choose "All" or a peer
- Resending keeps the recipient automatically
- The file details show to whom/from whom

**File improvements**:
- Photo preview: 320×426, JPEG 70%, no metadata (EXIF)
- The photo name is taken from the gallery (the original file name)
- File limit: 100 KB, pause between chunks: 100 ms
- 60 KB is transferred in ~35 s (~1.7 KB/s)
- The LED blinks during file transfer (firmware: fileTxActive/fileRxActive)
- Retry/delete buttons removed from the list row (they remain in the details)
- Preview in the details: scaled proportionally (70% of the width, 40% of the screen height)
- Shown for all images (by the .jpg/.png/.webp/.bmp extension)

### 18. Messenger — complete rework — DONE ✓

**Date**: 2026-03-19

**UI**:
- RecyclerView with message bubbles (chat bubbles)
- Outgoing: right, blue background (#1a3a5c), rounded corners (tail on the right)
- Incoming: left, dark gray background (#2a2a2a), sender call sign, tail on the left
- Dark theme: #141414 background, #111111 panels
- Send button: green with a triangle icon (ic_send)
- "To" button: blue with an @ icon (like the "ALL" button)

**Addressed message sending**:
- The `@` button → FileDestPickerSheet (BottomSheet) → choose "All" or a peer
- "To: ..." is shown above the input field
- In the bubble's meta line: "→ TX-ABCD" for addressed ones

**Filter**:
- Spinner at the top: "All" + a list of contacts from the history
- Filters by sender (incoming) or recipient (outgoing)
- Auto-updates on new messages

**Persistence**:
- Messages are saved in SharedPreferences (tab-delimited)
- Loaded at service start
- Cleanup by date: 30 days (configurable)
- Fields: id, text, isOutgoing, senderId, senderName, destId, destName, rssi, status, time, timeMs

### 19. Map + Radar + GPS — DONE ✓

**Date**: 2026-03-19

**5th tab** "Map" with two modes:

**Map mode (osmdroid)**:
- OpenStreetMap tiles, automatic caching for offline use
- "Me" marker (GPS), peer markers with call signs and RSSI
- Dashed lines to peers, colored by age
- FAB: "Me" (center + zoom 16), "All" (zoom to fit)
- Auto-center when GPS is first received

**Radar mode (custom Canvas)**:
- Tactical style: black background, green rings
- Peers at the real bearing and distance (Haversine + bearing)
- Compass: TYPE_ROTATION_VECTOR, cardinal directions N/S/W/E
- Auto-scale by the farthest peer
- Pulsing dot in the center
- Dot size by RSSI, color by age

**GPS (LocationHelper.kt)**:
- Android LocationManager (not GMS — Huawei without Play Services)
- GPS + Network providers, 15 s interval
- Coordinates in ServiceState.myLat/myLon
- GPS status in the corner in both modes

### 20. ru/en localization — DONE ✓

**Date**: 2026-03-19

- values/strings.xml (English) + values-ru/strings.xml (Russian)
- Language switch in Settings → activity.recreate()
- LocaleHelper: attachBaseContext for the runtime locale
- All screens: PTT, Chat, Files, Map/Radar, Settings, CallPicker, IncomingCall
- Default: Russian

### 21. File transfer — full debugging — DONE ✓

**Date**: 2026-03-19

Bugs found and fixed while testing between two devices:
- **fileSessionId** wasn't saved by the sender → chunks were rejected (v3.4)
- **loraStartReceive()** was missing after receiving a chunk → the radio got stuck
- **ACK removed** — it blocked receiving the next chunk
- **CHUNK_SIZE 200→120** — it didn't fit into the 128 BLE MTU, the data was truncated
- **BLE protocol** CMD_FILE_DATA for data chunks ESP32→phone
- **BLE sending from bleTask** — from loraTask it caused a WDT crash
- **Bitmap of unique chunks** — excludes counting duplicates
- **File name** is truncated while keeping the extension (19 characters)
- **calloc** instead of malloc, a 10 s timeout on fileRxActive
- Chunk interval: 100 ms (the optimum, 98/98 with no losses)
- An 11 KB photo is transferred in ~10 s, the data intact

### 22. Voice — speakerphone, roger beep, volume, noise suppression — DONE ✓

**Date**: 2026-03-19

- **Speakerphone button** on the PTT screen (round, green/gray), on by default
- **Roger beep** is played locally on the phone (80 ms two-tone)
  - The ESP32 sends a LoRa packet with PKT_FLAG_PTT_END when PTT is released
  - The receiving phone plays the tone on receiving the flag
  - Not encoded through Codec2, not distorted
- **Receive volume** — a slider in Settings (50%-300%, 200% by default)
  - volumeBoost in AudioEngine, amplifies the PCM data
- **Noise suppression** — silence is not transmitted (RMS threshold 150)
- **SOS removed** — it duplicated the all-call
- BLE audio format: cmd + flags + senderId + payload (68 bytes)

### 23. Codec2 3200, volume, PTT RMS setting — DONE ✓

**Date**: 2026-03-20

**Codec2 1200 → 3200** — a significant improvement in speech quality:
- Frame: 160 samples (20 ms) / 8 bytes (was 320/40 ms/6 bytes)
- Payload: 64 bytes (was 48), LoRa packet: 71 bytes (was 55)
- Latency: 160 ms per packet (was 320 ms) — half as much
- Airtime: ~20 ms (was ~15 ms) at BW250/SF7
- codebook.c and codebookd.c added to the firmware (needed for mode 3200)

**Volume fixed** — AudioTrack switched from USAGE_VOICE_COMMUNICATION to USAGE_MEDIA:
- Removes the binding to the quiet STREAM_VOICE_CALL
- Disables AEC (echo cancellation), which was suppressing the level
- Playback now goes through the media stream — the volume is comparable to a music player

**PTT RMS** — noise suppression threshold control in Settings:
- Slider 0-1000, default 0 (off)
- ru: "PTT RMS: N (отсечка шума)", en: "PTT RMS: N (noise gate)"

**Roger beep fix** — the PTT_END packet (zero payload) is no longer decoded:
- Previously Codec2 decoded 48 zeros → noise before the tone
- Now on isLastPacket the roger beep plays right away without decoding

**Files changed** (firmware):
- `audio_codec.h` — FRAME_SAMPLES 160, FRAME_BYTES 8, PKT_BYTES 64
- `audio_codec.cpp` — CODEC2_MODE_3200
- `packet.h` — payload[64]
- `main.cpp` — BLE buffers 68 bytes, memcpy 64
- `lib/codec2/library.json` — CODEC2_MODE_3200_EN=1
- `lib/codec2/codebook.c`, `codebookd.c` — added

**Files changed** (Android):
- `Codec2Wrapper.kt` — MODE_3200, FRAME_SAMPLES 160, FRAME_BYTES 8
- `AudioEngine.kt` — MODE_3200, FRAME_SAMPLES 160, USAGE_MEDIA, squelchThreshold=0 var
- `MeshTRXService.kt` — BLE audio packet size 68
- `codec2_jni.cpp` — case 1 → CODEC2_MODE_3200
- `CMakeLists.txt` — CODEC2_MODE_3200_EN=1
- `fragment_settings.xml` — PTT RMS slider
- `SettingsFragment.kt` — PTT RMS handler
- `strings.xml` (en/ru) — ptt_rms string

**Testing**: voice quality "actually very good", volume on par with a music player.

### 24. v3.8 — UI, repeater, battery, button — DONE ✓

**Date**: 2026-03-20

**1. PTT screen — unique calls + a fixed layout:**
- Dedup without the 60 s limit — unique entries by deviceId+callType
- Root ScrollView → LinearLayout, the PTT button doesn't scroll
- A RecyclerView with weight=1 scrolls separately, up to 20 entries

**2. Channel moved to Settings, listen mode on PTT:**
- The channel Spinner moved from PTT → Settings ("Radio" section)
- Frequency + channel in the header on the right in green: "CH 5 · 864.65 MHz"
- An "All"/"Mine" toggle instead of the channel spinner on the PTT screen
- The listen mode RadioGroup removed

**3. Active tab highlight:**
- Color state list: selected=#4ade80, unselected=#444444

**4. Repeater — full implementation:**
- BLE command 0x28 SET_REPEATER (enable, ssid, pass, static_ip)
- BLE works in repeater mode (for control through the app)
- WiFi web monitor: SoftAP "MeshTRX-Repeater" or STA with a static IP
- Web page: uptime, channel, TX power, fwd/drop counters, RSSI, channel change
- UI in Settings: SSID, password, static IP, on/off buttons
- The 3 s button press to enable the repeater removed — only through the app
- A confirmation dialog before enabling

**5. Battery — a single module:**
- `battery.h/cpp` — one function for main and beacon
- GPIO37 enable, averaging over 8 readings
- Multiplier 5.32 (calibrated against real measurements: 4.09V/4.20V)
- OLED: 2 decimal places (4.09v instead of 4.1v)

**6. Button on the device:**
- Short press (<1 s) — turn the screen on
- Long (>1 s) — show the PIN + device name for 10 s
- The >3 s button for the repeater — removed

**Specification updated**: audio packet 71 bytes (Codec2 3200), BLE audio 68 bytes, file header 29 bytes, CHUNK_SIZE 120, BLE 0x28

---

### 25. Public website meshtrx.com — DONE ✓

**Date**: 2026-03-21

**Project website** on Next.js 14 + TypeScript + Tailwind CSS:
- Domains: meshtrx.com, meshtrx.ru (+ www), SSL Let's Encrypt
- Static export (`output: 'export'`), hosted on a VPS (nginx)
- Dark theme (#141414 + #4ade80), JetBrains Mono font
- Bilingual interface (RU/EN) with a switch in the header

**Pages**:
- **/** — landing: Hero with an SVG mesh diagram, statistics, 6 features, hardware, roadmap, CTA
- **/download/** — APK card, QR code, instructions, changelog
- **/flash/** — Web Serial wizard (esptool-js), flashing the Heltec V3 from the browser
- **/docs/** — USER_GUIDE rendered via react-markdown, sticky TOC
- **/about/** — description, license, GitHub, Telegram

**Stack**: Next.js 14, esptool-js, qrcode.react, react-markdown, remark-gfm

**Files**: `web/src/` — 32 files (app, components, lib, content)

### 26. Firmware power optimization + BLE reconnect + GPS beacon fix — DONE ✓

**Date**: 2026-03-21

**Firmware power optimization:**
- The battery is read every 5 s instead of every 500 ms (cache `getCachedBattery()`)
- OLED timeout: 60→30 s
- BLE LED flash: 100→70 ms (30% shorter)
- Battery calibration: multiplier 5.32→5.55 (average over 2 devices)
- Serial logs behind the LOG_D/LOG_F macros, disabled with the `-DNDEBUG` flag

**BLE auto-reconnect (Android):**
- On link loss — automatic reconnection (up to 10 attempts)
- Increasing delay: 3, 5, 7, 10 s
- Connection timeout 10 s (previously — waiting forever)
- `gatt.close()` on disconnect to free the BLE stack
- Status "Reconnecting #N in Xs..." in the UI
- A manual disconnect stops the reconnect

**GPS in the beacon (Android):**
- Added a `CMD_GET_LOCATION` (0x14) handler in MeshTRXService
- The ESP32 requests coordinates before sending a beacon — now Android answers
- Peers with GPS coordinates are shown on the radar and the map

### 27. v4.2 — Radar improvements, GPS in calls, splash screen, icon — DONE ✓

**Date**: 2026-03-21

**Radar:**
- +/− zoom buttons (bottom right corner), range 100 m–100 km
- Auto-scale by the farthest station with a nonzero RSSI, 5 km by default
- Contrast toggle button ☾/☀ (bottom left corner): normal and high-contrast modes for outdoors
- Dot and text brightness by RSSI level (strong = brighter, weak = dimmer)
- The call sign is shown on the peer's dot
- Dots of a fixed small size

**GPS in call packets:**
- GPS coordinates added to the LoRa ALL/PRIVATE/GROUP call packets (lat_e7/lon_e7)
- Android sends GPS to the ESP32 when BLE connects and on every update (every 10 s)
- Fixed a bug: the ESP32 discarded GPS from the phone (check len < 12 instead of < 11)
- A peer is added/updated on an incoming call, message, file and PTT_END
- Sender ID added to the BLE audio packet (66→68 bytes) and the file header (27→29 bytes)

**Android UI:**
- Fixed portrait orientation
- Splash screen: camouflage background + logo with a fade-in animation
- App icon from logo.png with a transparent background (all densities mdpi-xxxhdpi)
- "Listen to all"/"Mine only" buttons: autoSizeText 8-12sp (adjusts to the screen)

---

## Research (2026-04-01)

### Roger Beep — dead code in the firmware

- `rogerBeepPending` is declared and checked in loraTask (main.cpp:344), but **is never set to true anywhere**
- The only live call to `sendRogerBeep()` is from VOX deactivation (main.cpp:1013)
- The roger beep on the receiving side is implemented locally in Android (`AudioEngine.playEncodedPacket` on PKT_FLAG_PTT_END)
- **Decision**: remove roger_beep.h/cpp and all related calls from the firmware

### VOX on the ESP32 — dead code in the firmware

- The VOX state machine is fully implemented on the Android side (`VoxEngine.kt`)
- Android computes RMS in `AudioEngine` and passes it to `VoxEngine.process(rms)`
- When VOX activates, Android itself sends PTT_START/PTT_END over BLE
- `BLE_CMD_VOX_LEVEL` (0x13) on the ESP32 accepts RMS, but Android doesn't send it — a dead path
- The ESP32-side `vox.h/cpp` is not involved in the real data flow
- **Decision**: remove vox.h/cpp and all related handlers from the firmware's main.cpp

### Voice quality at distances >300 m

Problem: speech breaks up and becomes "robotic" at distances >300 m (suburbs).
Cause: LoRa packet loss → 320 ms audio gaps.

**Current parameters**: Codec2 3200 bps, 8 frames/packet (320 ms), BW250, SF7, CR 4/5, 71 bytes/packet, ~37 ms airtime.

**Codec2 1200 bps**: tested at close range — very poor speech quality, rejected.

**Improvement options**:
1. **CR 4/5 → 4/7** — more FEC, airtime ~60 ms (was 37), a one-line code change
2. **8 → 4 frames/packet** — a loss = 160 ms (not 320), packet 39 bytes, faster airtime
3. **Redundancy** — duplicate the last frame of the previous packet in each packet (+8 bytes)
4. **SF7 → SF8** — +3 dB of sensitivity (~×1.5 range), airtime ×2
5. **BW250 → BW500** — WON'T help, -3 dB of sensitivity (worse range)

**To check during testing**: RSSI/SNR on the OLED during the "robotization", Serial log — are there CRC errors.

---

### 28. v4.3 — Resilience, cleanup, reliable delivery — DONE ✓

**Date**: 2026-04-01

**Voice resilience:**
- CR 4/5 → 4/7 (more FEC, airtime ~25 ms instead of ~18 ms)
- 8 → 4 frames/packet: payload 64→32 bytes, packet 71→39 bytes, a loss = 80 ms (was 320)
- Changes: firmware (lora_radio.h, audio_codec.h, packet.h, main.cpp) + Android (Codec2Wrapper, AudioEngine, MeshTRXService)

**Header UI:**
- A BLE icon (green/gray) instead of the "Connected"/"Disconnected" text
- Device battery: an icon with the level (full/75/50/25/empty) + voltage, color by level
- STATUS_UPDATE extended: 6th byte = voltage × 10

**PTT screen — peer info:**
- To the left of the PTT button: call sign, device ID, RSSI/SNR while receiving audio
- ServiceState: lastRxCallSign, lastRxDeviceId, lastRxRssi, lastRxSnr, isReceiving
- The PTT button switches to the RX state while receiving

**Dead code removed from the firmware:**
- roger_beep.h/cpp — removed (rogerBeepPending was never set to true)
- vox.h/cpp — removed (VOX runs on the Android side)
- All references cleaned out of main.cpp (includes, variables, settings, BLE handlers)
- RAM: 34.2% → 30.3% (freed ~13 KB)

**Reliable delivery of text messages:**
- Addressed: LoRa ACK (PKT_TYPE_TEXT_ACK 0xB1), retry ×3 with a 2 s timeout, UI: SENDING→DELIVERED/FAILED
- Broadcast: blind repeat ×2 with a random 100-300 ms delay
- Dedup of incoming texts: a cache of 16 entries × 30 s (sender+seq)
- LoRaTextPacket extended: dest[2] for addressing
- BLE SEND_MESSAGE: new format [0x07, seq, dest_lo, dest_hi, text...]

**File transfer — addressed only + NACK:**
- Broadcast (dest=0x0000) removed from FILE_START and FILE_CHUNK
- NACK bitmap: after FILE_END the recipient sends ACK (OK) or NACK (a list of up to 50 missing chunks)
- LoRaFileAck reworked: status + dest + missing_count + missing[50]
- Android: "Send to all" hidden in FileDestPickerSheet for files (showBroadcast=false)

### 29. v4.3.1 — Addressed calls, callSign sync, UI fixes — DONE ✓

**Date**: 2026-04-02

**Critical bug: String.format byte sign extension:**
- `String.format("%02X", data[N])` for bytes >= 0x80 produced "FFFFFFXX" instead of "XX"
- All deviceIds were corrupted, matching between peers/calls could fail
- Fixed in all 5 places (CMD_AUDIO_RX, CMD_RECV_MESSAGE, CMD_PEER_SEEN, CMD_FILE_RECV, CMD_INCOMING_CALL): `.toInt() and 0xFF` added
- On load, old peers with "FFFFFF" in the ID are filtered out

**The addressed call (CALL_PRIVATE) didn't arrive:**
- targetId was stored as 4 hex (2 MAC bytes), and on sending padStart → `[00,00,XX,XX]`
- The ESP32 compares all 4 bytes with memcmp → it didn't match the real deviceId
- Fixed: targetId is now a full 8 hex (4 bytes), FileDestPickerSheet returns the full deviceId via the onSelectedFull callback
- Fixed all dependent places: redial, incoming call auto-target, isReceiving matching, destMac for PTT files

**CallSign sync phone ↔ ESP32:**
- Firmware GET_SETTINGS now returns `callsign` in the JSON reply
- Android on SETTINGS_RESP: compares the phone's callsign with the ESP32's, and if they differ, syncs it
- If the phone's is empty — takes the callsign from the device
- In CMD_PEER_SEEN: keeps the existing callSign if a beacon arrives with an empty field
- Removed the double callsign send in SettingsFragment (it was setCallSign + sendSettings)

**UI improvements:**
- Incoming call screen: a single OK button (close + stop the buzzer), 10 s timeout (was 30)
- The PTT button is locked while an addressed voice file is being received (new isReceivingFile state)
- The text under PTT goes back to "standby" after a voice message plays
- The PTT button goes to RX while an addressed voice message plays
- The recipient's call sign updates live when a beacon is received from peers
- Stale indicator in the call list: if a peer hasn't been seen for >15 min — a red ✗
- A "Clear peer list" button in settings (peers + recent calls)
- Dedup of recent calls: one ALL, one PRIVATE per deviceId

**Files**: MeshTRXService.kt, ServiceState.kt, VoiceFragment.kt, FileDestPickerSheet.kt, SettingsFragment.kt, IncomingCallActivity.kt, fragment_settings.xml, strings.xml (en/ru), firmware/main.cpp

### 30. Power Optimization — DONE ✓

**Date**: 2026-04-03 — 2026-04-04

**Research**: a full analysis of the consumption of all components (LoRa, CPU, BLE, OLED, Serial, PA).
Original idle: ~70-130 mA. Documentation: `docs/POWER_OPTIMIZATION.md`, `docs/HELTEC_V4_SPECS.md`.

**Event-driven LoRa task (saves 15-30 mA):**
- Replaced 1 ms busy polling with `ulTaskNotifyTake()` — the task sleeps until the DIO1 interrupt
- The `onRxDone` ISR wakes the task via `vTaskNotifyGiveFromISR()`
- With PTT active — a 5 ms timeout (for the TX queue), otherwise 50 ms

**BLE tuning (saves 7-12 mA):**
- Connection interval: 12 ms/12 ms → 60 ms/100 ms, slave latency 0→2
- Advertising: scan response disabled, interval increased (100-200 ms)
- TX power: P9 → P6 (+6 dBm instead of +9 dBm)

**OLED Vext full power-off (saves 1-5 mA):**
- On sleep: `digitalWrite(36, HIGH)` — removes Vext power completely
- On wake: `digitalWrite(36, LOW)` + a 50 ms delay before initializing the display

**Conditional Serial (saves 5-10 mA with NDEBUG):**
- `Serial.begin()` wrapped in `#ifndef NDEBUG`
- Created `debug.h` with the LOG_D/LOG_F/DBG_PRINT macros
- In platformio.ini: uncomment `-DNDEBUG` for release

**Main loop delay (saves 3-5 mA):**
- `delay(50)` → `delay(200)` — the button responds within 200 ms (acceptable)

**LoRa sleep without BLE (saves ~5 mA):**
- BLE not connected (and not a repeater) → LoRa SLEEP (~0 mA)
- Beacon TX continues every 5 min (the radio wakes for ~50 ms)
- When BLE connects → immediate switch to continuous RX
- The repeater is excluded — always continuous RX

**Long 32-symbol preamble:**
- `LORA_PREAMBLE` increased from 8 to 32 for all packets
- Adds ~12 ms to airtime — negligible
- Ensures compatibility with RX Duty Cycle (if it's enabled in the future)

**GC1109 PA control for the V4 (saves ~5-10 mA):**
- Added GPIO7 (PA_FEM_POWER) — PA power
- `loraPaEnable()` / `loraPaDisable()` — full PA on/off
- The PA is automatically turned off in SLEEP and on in continuous RX
- For beacon TX from sleep: the PA is turned on and off temporarily
- The V3 is not affected (#ifdef BOARD_V4)

**LoRa RX Duty Cycle API (implemented, not enabled):**
- `loraSetPowerMode(LORA_POWER_DUTY_CYCLE_RX)` — the SX1262 hardware duty cycle
- Left for the future for a standalone repeater without WiFi

**Totals:**
- V3 idle BLE connected: **~20-28 mA** (was ~70-130 mA, a **4-5x** improvement)
- V3 idle BLE disconnected: **~6-10 mA** (a **10-15x** improvement)
- V4 idle BLE connected: **~25-38 mA** (with PA management)
- V4 idle BLE disconnected: **~6-10 mA** (PA off)
- Runtime on 1200 mAh with BLE connected: **~43-60 hours** (was ~9-17)

**Files**: debug.h (new), main.cpp, lora_radio.h, lora_radio.cpp, ble_service.cpp, oled_display.cpp, beacon.cpp, call_manager.cpp

### 31. File Transfer v2 — buffering on the ESP32 — DONE ✓

**Date**: 2026-04-06

**Problem**: the old protocol lost ~30% of chunks — the phone sent BLE→LoRa directly, the ESP32 was a transparent bridge without any control.

**Solution**: the file is loaded into ESP32 RAM (~230 KB free), and the ESP32 autonomously manages LoRa sending with retry.

**New BLE protocol:**
- `FILE_UPLOAD_START` (0x30): phone→ESP32, file header (type, dest, size, name)
- `FILE_UPLOAD_DATA` (0x31): phone→ESP32, data chunks of 120 bytes (BLE delay 50 ms)
- `FILE_UPLOAD_STATUS` (0x32): ESP32→phone, status (ACCEPTED/BUSY/SENDING/DELIVERED/FAILED/NO_MEMORY)

**Autonomous LoRa sending (fileSendTask, Core 1):**
- FILE_START with a long 32-symbol preamble (loraSendWake)
- Chunks with a 50 ms pause, standard 8-symbol preamble
- FILE_END after the last chunk
- Waiting for ACK/NACK up to 30 s
- On NACK: resend the missing chunks (max 3 rounds)
- On ACK: DELIVERED to the phone
- On timeout: FAILED to the phone

**ACK/NACK reliability:**
- ACK/NACK are sent with a long preamble (loraSendWake) — this solved the ACK loss problem
- Reply cache on the receiver (30 s) — on a repeated FILE_END it resends from the cache
- DELIVERED is duplicated through bleTask (pendingUploadStatus)

**Radio mutex (loraRadioMutex):**
- A SemaphoreHandle_t protects loraSend() and loraStartReceive()
- Prevents an SPI conflict between fileSendTask (Core 1) and loraTask (Core 0)
- PTT voice and text work during a file transfer (the mutex serializes them)

**State machine:**
- FILE_STATE_IDLE → UPLOADING → SENDING → IDLE
- FILE_STATE_RECEIVING (receiving from LoRa)
- BUSY on an attempt to send/receive in a busy state
- Receiving takes priority over sending

**Configurable timeout:**
- `file_timeout` in NVS (30-180 s, 60 by default)
- Available through JSON settings (GET/SET)
- Android: 120 s timeout by default

**UI:**
- Progress: ⏳ (hourglass, yellow) during transfer
- Delivered: ✓ (green)
- Error: ✗ (red)
- Voice files (0x04, 0x05) are hidden from the "Files" tab

**Testing:**
- 21 KB photo: 179/179 chunks, 0 losses, ACK confirmed (RSSI -19)
- 23 KB photo: 194/194 chunks, 0 losses, ACK confirmed (RSSI -31)
- Test at minimum power (1 dBm): delivered successfully
- NACK on loss: 2 chunks missed → NACK sent (verified)

**Files:**
- Firmware: main.cpp (fileSendTask, state machine, BLE handlers, ACK cache), lora_radio.h/cpp (mutex, loraSendWake), ble_service.h (0x30-0x32)
- Android: BleManager.kt (CMD_FILE_UPLOAD_*), MeshTRXService.kt (sendFile v2, UPLOAD_STATUS handler), FilesFragment.kt (⏳ icon)
- Documentation: docs/TASK_FILE_TRANSFER_V2.md

### 32. Voice Messages — IN PROGRESS

**Concept**: a 🎤 button in the chat → record up to 10 s → Codec2 → send through the file protocol → playback in the chat.

**Size**: 10 s = 4 KB (Codec2 3200), transfer ~3.4 s over LoRa.

**Decisions**:
- Transport: FILE_TYPE_VOICE (0x04) through the existing file protocol
- UI: voice messages are visible only in the chat (not on the "Files" tab)
- Storage: 30 days (like files), a .c2 file on disk
- Recording: hold the button (like Telegram)

### Planned

**Integration tests between two devices (a Python script):**
- Two ESP32s connected over USB (/dev/ttyUSB0 + /dev/ttyUSB1)
- A Python script flashes a test firmware onto both and controls them over Serial
- Tests: LoRa TX→RX (send a packet, check reception), end-to-end file transfer,
  PTT voice (send audio packets, check reception), calls (CALL_ALL, CALL_PRIVATE),
  beacon visibility, NACK retry on losses
- The script reads the Serial of both devices, parses the logs, checks the result
- Run: `python test/test_integration.py`

**Migration to pioarduino (Path B — Light Sleep):**
- Move to Arduino 3.x + ESP-IDF 5.x for auto light sleep with BLE
- The tests (48 of them) will check compatibility after the migration
- See `docs/PLAN_LIGHT_SLEEP.md`

### 33. Firmware tests — DONE ✓

**Date**: 2026-04-07

**Native tests (20, pio test -e native):**
- CRC16-CCITT: empty buffer, single zero, known vector "123456789"→0x29B1, determinism, difference, large buffer
- Bitmap operations: clear, set/get, various positions, no duplicates, find_missing (none/some/all/max_limit), count_set
- Packet struct sizes: Audio(39), Beacon(36), FileHeader(35), FileAck(107), FileEnd(5)
- utils.h — pure functions (CRC16, bitmap) moved out for testability

**Embedded tests (28, pio test -e test_embedded):**
- CPU: 160 MHz frequency (the test passed, but BLE Advertising crashes — confirmation of the blocker)
- GPIO: LED(35), button(0), Vext(36)
- OLED: init, sleep/wake, show message
- Battery: voltage 3.0-4.5V, percent 0-255
- Heap: >100 KB free, malloc 200 KB + write pattern
- WiFi: safe shutdown WIFI_OFF
- LoRa (10 tests): init, mutex, set channel (valid/invalid), frequency mapping, TX power, start receive, send small packet, power mode continuous/sleep, send wake
- BLE: init, PIN <10000, not connected
- Beacon: init, callsign, send

**Files:** firmware/test/test_native/test_main.cpp (199 lines), firmware/test/test_embedded/test_hardware.cpp (289 lines)
**platformio.ini:** `[env:native]` test_build_src=false, `[env:test_embedded]` test_build_src=true + PIO_UNIT_TESTING

### 34. Migration to pioarduino + NimBLE 2.x + Power Optimization — IN PROGRESS

**Date**: 2026-04-08

**Context**: a field test showed 12 hours on 1200 mAh ≈ 100 mA average (20-28 mA was expected).
We connected Serial and found `[Power] esp_pm_configure failed: 0x106` (NOT_SUPPORTED).

**Cause**: `custom_sdkconfig` was in `[common]`, but was NOT inherited in `[env:heltec_wifi_lora_32_V3]`.
`CONFIG_PM_ENABLE` is missing from the prebuilt Arduino 3.x libs → esp_pm_configure() is a stub.

**Attempt to fix custom_sdkconfig**: added `custom_sdkconfig = ${common.custom_sdkconfig}` to the V3 env.
Result: pioarduino 55.03.37 doesn't compile IDF 5.5.2 from source:
- `esp_adapter.c`: `os_get_time`, `os_get_random` undeclared (include path bug)
- `eloop.c`: `os_reltime`, `os_semphr_give` undeclared (the same problem)
- `esp_insights`/`esp_rainmaker`: missing `.S` files from `target_add_binary_data`
- **Verdict**: custom_sdkconfig with pioarduino 55.03.37 + IDF 5.5.2 doesn't work. Light sleep postponed.
- Patching `esp_adapter.c` (forward declarations) solves one error, but dozens of others follow it.

**What was done (software optimizations, without light sleep):**

**platformio.ini:**
- `platform` → pioarduino (Arduino 3.x + ESP-IDF 5.x)
- `NimBLE-Arduino` 1.4.x → **2.5.0** (new API)
- `custom_sdkconfig` prepared in `[common]`, but commented out in the V3 env (see above)
- Added `gen_cert_stubs.py` — a workaround for pioarduino's `target_add_binary_data` (not needed yet)

**ble_service.cpp — NimBLE 2.x API migration:**
- `ble_gap_conn_desc*` → `NimBLEConnInfo&`
- `std::string` → `NimBLEAttValue` for getValue()
- `ESP_PWR_LVL_P6` → `NimBLEDevice::setPower(6)`
- `setScanResponse(false)` → `enableScanResponse(false)`
- `setMinPreferred/setMaxPreferred` → `setPreferredParams(160, 320)`
- Added `pServer->advertiseOnDisconnect(true)` (NimBLE 2.x doesn't restart advertising automatically)
- Removed the manual `NimBLEDevice::startAdvertising()` from onDisconnect

**main.cpp — Power Management + Duty Cycle + Wake Packet:**
- `setupPowerManagement()` calls `esp_pm_configure()` — for now it returns 0x106 (NOT_SUPPORTED without custom_sdkconfig)
- Added `esp_sleep_enable_bt_wakeup()`, GPIO wakeup: DIO1(14) + USER button(0)

**main.cpp — LoRa duty cycle (ENABLED):**
- After 10 s of idle with BLE connected → `LORA_POWER_DUTY_CYCLE_RX` (the SX1262 hardware duty cycle)
- On receiving any LoRa packet → an immediate return to `LORA_POWER_CONTINUOUS_RX`
- During PTT/file transfer → continuous RX (duty cycle doesn't engage)
- Without BLE → `LORA_POWER_SLEEP` (standby, beacon TX only)

**main.cpp — PTT wake packet:**
- On `BLE_CMD_PTT_START` an audio packet with `PKT_FLAG_PTT_START` + a **long preamble (32)** is sent
- Wakes receivers from duty cycle before the voice transmission starts
- The receiver gets the wake packet → switches to continuous RX → catches all following audio packets with the short preamble

**main.cpp — Timeouts optimized:**
- loraTask idle: 50 ms → **500 ms** (the CPU wakes up 10× less often, the DIO1 ISR still wakes it instantly)
- BLE STATUS_UPDATE: 2 s → **10 s** (wakes the BLE radio less often)
- Arduino loop(): 200 ms → **500 ms** (button/OLED)

**Testing 2026-04-08:**
- The Serial log confirms: BLE connected → CONTINUOUS_RX → idle 10 s → DUTY_CYCLE_RX ✓
- A beacon from the second device: received in DUTY_CYCLE (long preamble) → switch to CONTINUOUS_RX ✓
- Without BLE → STANDBY ✓
- Sending a file (24.6 KB, 206 chunks): ACCEPTED → SENDING → ACK received → **DELIVERED** in 42 s ✓
- PTT and messages: a field test at a distance is needed

**Expected consumption (without light sleep, with duty cycle):**
| State | Estimate | Runtime on 1200 mAh |
|-----------|--------|---------------------|
| BLE connected, idle (duty cycle) | ~40-60 mA | ~20-30 h |
| BLE disconnected (standby) | ~6-10 mA | ~120-200 h |
| With light sleep (future) | ~10-18 mA | ~67-120 h |

**Blocker for light sleep:**
pioarduino 55.03.37 doesn't support `custom_sdkconfig` correctly (the IDF 5.5.2 WiFi/WPA supplicant doesn't compile from source). Options:
1. Wait for an updated pioarduino version with a fixed IDF
2. Build the IDF libs separately with `idf.py` and swap them in
3. Try another pioarduino version (51.x / 53.x)

### 35. Bug: ACK doesn't arrive when sending from MeshTRX-6770 — NOT SOLVED

**Date**: 2026-04-08

**Symptom**: when sending a file from 6770→7E88, the file arrives completely (0 losses), but the ACK from the receiver (7E88) isn't received by the sender (6770). 30 s timeout → FAILED. In the opposite direction (7E88→6770) the ACK arrives and the file is marked DELIVERED.

**Confirmed by Serial logs of both devices:**

*On the receiver (7E88) — everything works:*
```
[File] RX start: i.jpeg (18275 bytes, 153 chunks)
[LoRa RX] type=0xC1 ... (153 chunks, 0 losses)
[File] RX all chunks: i.jpeg (153/153) — waiting for FILE_END
[File] RX complete via FILE_END: i.jpeg (18275 bytes)
[File] Sending ACK (long preamble)
[File] Sent to phone OK
```

*On the sender (6770) — the ACK doesn't arrive:*
```
[FileSend] Starting: i.jpeg (18275 bytes, 153 chunks)
[LoRa] Power: CONTINUOUS_RX
[FileSend] FILE_END sent, waiting for ACK...
[LoRa] RX restarted by loraTask    ← 15 RX restarts in 30 s
...
[FileSend] ACK timeout
[FileSend] FAILED (61306 ms, 0 NACK rounds)
```

**What was checked (none of it helped):**
1. ~~`loraStartReceive()` from fileSendTask (Core 1)~~ — replaced with the `loraNeedRxRestart` flag, loraTask (Core 0) restarts RX
2. ~~A periodic RX restart every 2 s in the ACK wait loop~~ — 15 restarts, not a single packet received
3. ~~Duty cycle interferes with reception~~ — CONTINUOUS_RX confirmed by the log
4. ~~The radio is not in RX~~ — `[LoRa] RX restarted by loraTask` confirms startReceive()

**Characteristics of the problem:**
- Direction 6770→7E88 (data): works perfectly, 0 losses, RSSI -47...-55
- Direction 7E88→6770 (data): works perfectly, 0 losses
- Direction 7E88→6770 (ACK after a 7E88→6770 file): **works** ✓
- Direction 7E88→6770 (ACK after a 6770→7E88 file): **does NOT work** ✗
- Meanwhile beacons from 7E88 reach 6770 fine (outside the file transfer window)
- Excellent RSSI (-28...-59 dBm), TX power 1 dBm, distance ~1 m

**Hypotheses for the next session:**
1. **The devices are on DIFFERENT firmware** — 7E88 was flashed earlier (before loraNeedRxRestart), 6770 later. Both need to be flashed the same and tested.
2. **Cross-core SPI race**: fileSendTask (Core 1) calls `loraSend()` over SPI, then loraTask (Core 0) calls `loraStartReceive()` over the same SPI. The mutex protects it, but subtle DMA/cache problems are possible.
3. **RadioLib state**: after `loraSend()` from Core 1, RadioLib/the SX1262 may remain in an inconsistent state, and `radio.startReceive()` from Core 0 doesn't work correctly.
4. **The DIO1 ISR doesn't fire**: the ISR is bound to DIO1 through RadioLib. After `loraSend()`, DIO1 switches from onTxDone to onRxDone. There may be an edge case where the interrupt is missed.
5. **A hardware problem with 6770**: a possible difference in the crystal/PA/receiver tuning of 6770 specifically.

**Current state of the code (uncommitted):**
- `loraNeedRxRestart` — a volatile bool flag, fileSendTask sets it, loraTask handles it
- fileSendTask does NOT call `loraStartReceive()` directly (everything through the flag)
- A periodic RX restart every 2 s in the ACK wait loop
- `loraSetPowerMode(CONTINUOUS_RX)` is called at the start of fileSendTask

**Plan for the next session:**
1. Flash BOTH devices with the same firmware
2. Test in both directions: 7E88→6770 and 6770→7E88
3. If 6770→7E88 still fails — add a log to the ACK wait: check `radio.getModemStatus()` or similar to confirm the SX1262 is really in RX
4. Try a variant: fileSendTask puts FILE_END in a queue, loraTask sends it (all SPI access from Core 0)
5. Try a variant: after loraSend() in fileSendTask, call `radio.standby()` + a delay + then the flag for loraTask

---

### 36. NimBLE 2.x migration + power management — DONE ✓

**Date**: 2026-04-14

**What was done:**
- **NimBLE-Arduino 2.5.0** — full API migration in `ble_service.cpp`:
  - `ble_gap_conn_desc*` → `NimBLEConnInfo&`
  - `setPower(ESP_PWR_LVL_P6)` → `setPower(6)`
  - `advertiseOnDisconnect(true)` — automatic advertising restart
  - `enableScanResponse()` / `setPreferredParams()` — the new API
- **pioarduino** (platform-espressif32 stable) — replacing the standard espressif32
- **custom_sdkconfig** for V4/test_embedded:
  - `CONFIG_PM_ENABLE=y` + `CONFIG_FREERTOS_USE_TICKLESS_IDLE=y`
  - `CONFIG_BT_CTRL_MODEM_SLEEP=y` + modem sleep mode 1
  - `CONFIG_BT_CTRL_MAIN_XTAL_PU_DURING_LIGHT_SLEEP=y`
  - `CONFIG_ESP_PHY_MAC_BB_PD=y` — power down MAC/BB during sleep
- **Auto light sleep** in `main.cpp`: `esp_pm_configure()` (240/80 MHz)
- **BT wakeup**: `esp_sleep_enable_bt_wakeup()`
- **Duty cycle RX**: idle 10 s → DUTY_CYCLE_RX, activity → CONTINUOUS_RX
- V3 env: `custom_sdkconfig` commented out (pioarduino doesn't compile IDF from source)

**Test result:**
- Firmware flashed and tested on the devices
- 1200 mAh battery: **10–12 hours** of standalone operation
- BLE, LoRa, OLED — everything works stably

---

### Power consumption analysis — problem status (2026-04-08)

**Problem 1: LoRa duty cycle NOT enabled — SOLVED ✓**
- There was a comment `// Duty cycle disabled`. Now: idle 10 s → DUTY_CYCLE_RX, activity → CONTINUOUS_RX.
- The PTT wake packet with the long preamble wakes receivers before voice.

**Problem 2: loraTask wakes Core 0 every 50 ms — SOLVED ✓**
- Idle timeout: 50 ms → 500 ms. The DIO1 ISR still wakes it instantly on a packet.

**Problem 3: Arduino loop() every 200 ms — SOLVED ✓**
- Increased to 500 ms.

**Problem 4: BLE STATUS_UPDATE every 2 s — SOLVED ✓**
- Increased to 10 s.

**Problem 5: Serial on (debug build) — NOT SOLVED**
- `NDEBUG` isn't defined. UART ~5 mA. Not critical while debugging is ongoing.

**Problem 6: esp_pm_configure() doesn't work — SOLVED ✓ (V4), NOT SOLVED (V3)**
- V4: pioarduino + `custom_sdkconfig` with CONFIG_PM_ENABLE=y — light sleep works.
- V3: `custom_sdkconfig` commented out (pioarduino 55.03.37 doesn't compile IDF from source).

**Problem 7: Serial.print without LOG_D — NOT SOLVED**
- lora_radio.cpp, beacon.cpp use `Serial.print()` directly. Not critical while NDEBUG isn't on.

**Other:**
- Pre-emphasis/de-emphasis filter (an extra improvement to intelligibility)
- AGC (microphone level normalization)
- Automation scripts (install_deps, flash, build)
- A full repeater test (WiFi monitor, channel change through the web)
- AES-128 encryption for voice and messages
- Group calls with audio mixing

---

### 37. Restoring the link + the test bench + closing bug #35 — DONE ✓

**Date**: 2026-08-18

**Original problem**: after commit `52d42e4` the device rebooted in a loop
(`boot → advertising 3 s → deep sleep 10 s → rst:0x5 DSLEEP`, period ~15 s), the phone lost
BLE and couldn't reconnect. Measured live: 2 full reboots in 25 s of log.

**Firmware — link stability:**
- The deep sleep loop removed entirely; restored `esp_pm_configure(240/80)` + BT/GPIO wakeup
  (on the V3 `esp_pm_configure` → 0x106, light sleep is still unavailable — see stage 4 of the plan)
- `EVT BOOT reason=… count=…` — the reset reason and a reboot counter in NVS
- Advertising 100-200 ms + scan response; `setPreferredParams(1600,3200)` asked for a connection interval of
  1000-2000 ms (in the code this was wrongly called the advertising interval) → 30-50 ms;
  `updateConnParams` slave latency 2 → 0
- OLED moved out of the BLE callback (it had `delay(100)` and I2C re-initialization in the NimBLE context)
- `loop()` 500 ms regardless of BLE; `bleTask` doesn't sleep 30 s without a phone

**Firmware — radio thread safety:**
- All access to the SX1262 under `loraRadioMutex`: a locked/unlocked split + RAII `MutexGuard`
- `loraSendWake` is atomic (preamble → TX → back to receive) and returns to receive unconditionally
- `loraAppBusy` — the beacon no longer cuts into an active transfer
- Leak: a file received without a phone stayed in the heap forever — it's freed now

**Bug #35 (ACK didn't arrive) — closed.** The cause wasn't a "difference between devices": the beacon went out
in the middle of receiving a file, after which the radio didn't return to receive (`loraSendWake` did that
only with a connected phone). Of 43 chunks, 26 arrived, `FILE_END` was lost, the receiver
hung in `FILE_STATE_RECEIVING` and answered `busy`. After the fix, 1/5/20 KB files go through
in both directions with symmetric times and 0 NACK rounds.

**Test bench (new):**
- `firmware/src/test_console.*` — a console in the dev build (`-DTEST_CONSOLE`), env `heltec_v3_dev` /
  `heltec_v4_dev`; commands PING/INFO/TESTMODE/CH/PWR/TX TEXT|AUDIO|FILE|BEACON|CALL/RX STATS/LORA/BLE
- Machine-format replies `EVT <NAME> k=v` — parsed by the bench
- `firmware/test/harness/` — `device.py` (UART driver + event parser), `run_tests.py`
  (31 checks), `README.md`; `pyserial` in `vendor/` (the system pip is locked by PEP 668)
- Tests run at the minimum power of −9 dBm: the boards lie side by side, and at 14 dBm the channel
  tests nothing (the `power < 1` clamp removed, `MIN_RADIO_DBM` introduced)

**Result: 31/31 checks in 172 s.** Voice 100/100 packets with no loss; text, ACK, beacon,
ALL/PRIV/SOS calls, channel isolation — work; 0 reboots, memory stable.

**Limitations found:**
- The real file ceiling is ≈65 KB (heap ~97 KB, size+30 KB required), while the README promises 100 KB
- File speed 585 B/s — half the time goes to the 50 ms pauses between chunks
- There's no power saving right now (the link matters more); light sleep on the V3 needs CONFIG_PM_ENABLE
- Not tested: the BLE path with a phone emulator, the Android reconnect (the 10-attempt limit hasn't been removed)

**Work plan**: `docs/TASK_STABILITY_AND_TESTBENCH.md`

---

## Git commits

- `2b16391` v1.0 — firmware + Android app, full working state
- `4131919` v1.1 — PIN auth, auto-connect, spec v2
- `6d4e1bc` v2.0 — Multi-tab UI, Foreground Service, listen modes
- `fca05f9` v2.1 — Call picker, recent calls, peer persistence
- `04b16fa` v2.2 — Dark tactical theme, PttButtonView with waves
- `221d135` v2.3 — Callsign from settings, header layout
- `ae0ab2f` v2.4 — Clean voice layout, remove duplicate row
- `ee0a7f0` v2.4+ — Spec wireframe update
- `4bb7b59` v2.5 — Incoming call system (overlay, ringer, vibration)
- `2cd17e6` v2.6 — Async Roger Beep
- `2f87c6d` v2.7 — Stack overflow fix (static pcmBuf + 16K lora stack)
- `edcb829` v2.7+ — PROJECT_LOG update
- `ad4dd9a` v2.8 — Shared header, disabled controls without BLE
- `ef4acfb` v2.8+ — PROJECT_LOG update
- `0858d65` v2.9 — File transfer: photo/file send, ImageProcessor
- `91e6730` v3.0 — File history, share, retry, delete, persistence
- `851eae9` v3.1 — File transfer fixes, list display, retry/share
- `4ec47c3` v3.2 — File storage on disk, addressed transfers, messenger UI overhaul
- `43c7427` v3.2+ — PROJECT_LOG update
- `c5937fd` v3.3 — Map/Radar, GPS, i18n (ru/en), 5-tab navigation
- `f7c65f7` v3.4 — File transfer fix: CHUNK_SIZE 120, BLE protocol, auto-complete
- `ea7f002` v3.5 — File transfer stability: bleTask, bitmap, filename, 100ms
- `34d08d9` v3.6 — Speaker, local roger beep, RX volume, squelch, no SOS
- `da96e08` v3.8 — UI, repeater, battery, button
- `8fbca94` v4.0 — Public website meshtrx.com + meshtrx.ru, i18n RU/EN
- `e34d2f2` v4.1 — Power optimization, BLE auto-reconnect, GPS beacon fix
- `xxxxxxx` v4.2 — Radar improvements, GPS in calls, splash screen, app icon
- `166b3ef` v4.3 — Voice reliability, addressed PTT, voice messages, UI overhaul
- `bf7538b` v4.3.0 — Version bump, deploy to meshtrx.com
- `b4cb82d` v4.3.1 — Addressed calls fix, callSign sync, UI improvements
- `4745dfd` Docs: power optimization research + Heltec V4 specs
- `faffaea` Firmware: power optimization — event-driven LoRa, BLE tuning, OLED Vext off
- `6542052` Power optimization: LoRa sleep without BLE, PA management V4, preamble 32
- `7597f57` Fix: signed release APK for website download
- `7414a9e` File transfer: FILE_END support, preamble fix, chunk delay tuning
- `7273685` Task: file transfer v2 protocol design
- `3fd25ce` File Transfer v2: ESP32 RAM buffering, autonomous LoRa TX with NACK retry
- `70ee714` File Transfer v2: ACK delivery fixed, radio mutex, full working pipeline
- `10c756a` Docs: PROJECT_LOG and SPEC updated for File Transfer v2, power optimization
- `da04edd` Tests: embedded hardware tests + clean platformio.ini
- `2dcba19` Tests: native unit tests + utils.h refactoring
- `8ff7f18` Docs: Light Sleep implementation plan — Path A (manual) + Path B (pioarduino)
- `bb18e06` Revert pioarduino: CONFIG_PM_ENABLE crashes BLE controller
- `2a1b727` Revert CPU 160MHz: BLE controller crashes on non-240MHz
- `8b4f5f3` Task: NimBLE migration to IDF 5.x — unlock light sleep and CPU scaling
- (uncommitted) NimBLE 2.x API migration, pioarduino + custom_sdkconfig, auto light sleep, duty cycle RX

---

### 38. A device without a phone hears the air again + power figures — DONE ✓

**Date**: 2026-08-19

**The main finding.** In `loraTask`, a device without a connected phone put the radio
into full standby (`LORA_POWER_SLEEP`). Measured on the bench: **0 of 4** addressed messages
and **0 of 5** beacons. So a node whose phone ran out of battery, left the range or simply
closed the app dropped out of the network entirely until the next BLE connection — exactly what
looked like "the link disappears and doesn't recover". Replaced with duty-cycle RX
(listens periodically, wakes up on a long preamble): **4/4** after the fix.
The cost is about 1 mA over standby against the 45 mA the controller draws.

**Related defects found along the way:**
- The radio mode change came *before* `readData()`, and inside it `startReceive()` resets
  the chip's buffer — the packet the device woke up for was erased. Now we read first, then
  switch.
- Text and the first voice frame used the short preamble, so a sleeping receiver didn't hear them
  (beacons and calls woke it correctly). Now text always, and voice after a pause — `loraSendWake`.
- Redrawing the OLED on every received audio packet kept the receive task from returning to the air:
  it was 27/30 at an 80 ms interval, now **30/30**, zero loss on BLE.
- `bleNotifyFail` also counted attempts when there was no phone — 30% "failures" out of nothing.
  Split into `notify_noconn` / `notify_retry` / `notify_fail`, one retry after
  20 ms added. On a BLE run: 195 notifications, 0 failures, 20/20 reconnection cycles.
- `EVT INFO` printed the address byte by byte, while the console takes it as a 16-bit value —
  the bytes got swapped, and a test that substituted its own `id` sent the packet nowhere. The format
  was unified as `%04X`; the tests no longer store addresses as constants.

**Android:** the 10-reconnect-attempt limit removed — the service went silent forever and the radio
stayed dead even when the device was nearby again. Now the attempts are
endless with a growing pause of up to a minute, and they run even if a connection in this session
has never succeeded yet (with a saved authorized device).

**Power — with numbers for the first time.** The firmware counts the time spent in radio modes
(`RADIO TIME`), and `power.py` converts this into average current and battery life:

| Scenario | Radio | Total | Runtime on 2000 mAh |
|----------|-------|-------|--------------------|
| idle, no phone | 0.8 mA | 45.8 mA | 43.7 h |
| continuous receive | 5.3 mA | 50.3 mA | 39.8 h |
| voice transmit 12 pkt/s | 12.4 mA | 74.4 mA | 26.9 h |
| voice receive | 5.3 mA | 67.3 mA | 29.7 h |

Conclusion: the LoRa modes barely affect the battery, the controller decides everything. The observed
10-12 hours on 2000 mAh are about 170 mA, four times the calculated amount: you need to look for
a constantly-on display, the board's power supply and the lack of light sleep, not the radio settings.

**New in the bench:** `RADIO TIME`, `DUTY ON|OFF`, `EVT FILE_RX_START` / `FILE_END_RX` /
`TEXT_ACK_RX`, scripts `power.py` (power) and `soak.py` (multi-hour run with CSV),
an `idle` block in `run_tests.py` — a regression test against the main defect of the day.

**Result: 54/55 checks in 340 s** (the only failure is a collision of two beacons on the air;
when run on its own the block passes), the `idle` block — 3/3 messages after idling.
BLE: 14/14 checks, 20/20 connection cycles, average 2.6 s, 0 lost notifications.
Fuzzing 300 packets — 0 crashes. A 30-minute run of mixed traffic — 0 reboots,
the heap didn't move by a single byte.

**Also on this day:** a single foreign `FILE_START` occupied the receiver for a minute —
an empty session now closes after 15 s; call answers were checked (`accept`/`reject`/
`cancel`); a second place was found in Android where the link didn't recover — an unsuccessful
GATT service discovery ended with a silent `return`, leaving an open connection without
characteristics and without a disconnect event.

**Confirmed about power:** `esp_pm_configure` returns `0x106` — light sleep
isn't available in the current libraries, the controller runs at 240 MHz all the time. This is the main consumer
(45 mA against 2.5 mA), and it's the next task; the project history has two rollbacks in a row
because of BLE crashes, so it can't be enabled blindly. For an honest measurement,
`battery.py` was added — the device runs on the battery without USB, the laptop logs the voltage over BLE.

### 39. A mixed V3 + V4 pair on the bench — DONE ✓

**Date**: 2026-08-19

The bench moved to a pair of different boards: the V3 through its bridge (`ttyUSB`), the V4 over native USB
(`ttyACM`). The ports are detected automatically.

Three defects that are only visible on such a pair:
- The `CH` command changed the radio frequency but not `currentChannel` — the devices heard each
  other and dropped packets as "wrong channel". On two identical boards it never surfaced.
- V4 telemetry got lost in USB CDC: the radio received 20 packets out of 20, but only 13-18
  events reached the bench, and some lines arrived truncated. The event is now written
  in a single operation, CDC buffer 8 KB, write timeout 20 ms — it became 20/20.
- Signal level stopped being a constant: boards lying next to each other overload the V4's input
  stage, placed apart they give −85 dBm. Before a run the bench calibrates the power by measurement.

The V4 amplifier was checked with the new `FEM` command: the 1/1/0 combination gives −58 dBm versus
−68…−69 for the others, i.e. the LNA is enabled correctly, there's no defect in the chain.

**Result: 55/56 checks in 385 s**; the file block on its own — 21/21, including 20 KB
in both directions with symmetric times (35.1 and 35.2 s).

### 40. v4.4.0 — deploy to meshtrx.com for field testing — DONE ✓

**Date**: 2026-08-19

The V3/V4 firmware and the APK were rebuilt and published on the site, the version bumped to 4.4.0
(`versionCode` 45). The release build (without the test console) was checked on hardware before
publishing: a V3 without a connected phone receives addressed messages and answers with an ACK —
3 of 3, BLE connection 3.0 s on average over five cycles. The APK is signed with the same key,
it installs over the installed one.

**Site**: `web/out/` built as static files and uploaded via rsync to the VPS (195.133.1.248,
`/var/www/meshtrx`), an archive of the previous version was taken in `/root/` before uploading. Verified:
both domains respond 200, the download page shows 4.4.0, the hashes of the published firmware
match the locally built ones.

**The changelog** was rewritten in terms of consequences, not internals: what matters to the user is
"a device without a phone hears the air again", not "loraSetPowerMode instead of standby".

**New on the download page** — a block asking to check exactly the three things on which
the link was breaking: does BLE hold and recover on its own, do messages and
calls reach a device without a phone, and how do voice and range behave in real
conditions. Links to Telegram and GitHub Issues.

### 41. Desktop client for Windows / Linux / macOS — DONE ✓

**Date**: 2026-08-19

Python + PySide6 + bleak + sounddevice, Codec2 is hooked up via ctypes to the system
library. The platform was chosen because rewriting the protocol for a pretty
native app makes no sense: it's the same in all three languages, and bleak provides BLE
the same way on all three systems.

Everything the phone has was ported: voice by holding the button or the space bar, broadcast and
addressed messages, files, calls, radar, a beacon-based map, settings and the
repeater. Beyond the phone — a diagnostics log: you can see exactly what comes over BLE.

**Testing on a live pair** (the client on one device, the test one on the other): 28
checks, two defects found and closed. One of them was choppy voice receive: the client
played frames as they arrived, but the air delivers them in bursts; fixed with a buffer.

### 42. v4.4.1–4.4.2 — the radio doesn't vanish from the list and finds neighbors within a second — DONE ✓

**Date**: 2026-08-20 … 2026-08-21

The device stopped advertising itself after a connection drop and disappeared from the
Bluetooth list until a reboot. Added `bleEnsureAdvertising()` — a periodic check
that the device can be heard on the air, and releasing an abandoned connection after 45 seconds
of silence: a phone that went into a pocket with Bluetooth off no longer holds the slot.

Neighboring nodes used to appear in the list after minutes — on the beacon schedule. Introduced
the `BEACON_FLAG_REQUEST` flag (0x10, because 0x08 is taken by the repeater flag):
a newcomer asks its neighbors to respond, and the list is assembled within a second.

### 43. Firmware for the Heltec V4 rev 4.3 — DONE ✓

**Date**: 2026-08-26

Revision 4.3 has a different amplifier: the KCT8103L instead of the GC1109, and it's controlled by a different
pin (CTX = GPIO5, a low level enables the low-noise amplifier, instead of CPS =
GPIO46). The firmware is split into the `heltec_wifi_lora_32_V4` and
`heltec_wifi_lora_32_V43` environments; the board version went into the file name on the site so a person
doesn't have to guess what they downloaded.

At the same time the battery measurement divider for the V4 was recalculated: it showed 4.35 V instead of 4.20 V,
a coefficient of 5.36 versus 5.55 for the V3.

### 44. v4.4.3 — the real cause of "the phone doesn't see the node" found — DONE ✓

**Date**: 2026-08-26

The testers' complaint was "it doesn't see devices", and for several versions in a row
the wrong thing was being fixed. The real cause: the main advertising packet has only 31 bytes, three
go to the flags, eighteen to the 128-bit service UUID, and there's no room left for a
twelve-character name. The device was on the air all along, but
nameless, and the app searched by name.

The name moved into the main packet, the service UUID into the scan response. Plus
the second cause of the same complaint was eliminated: the app from the site was taken from the browser cache,
so the version was added to the file names, and caching was disabled on nginx.

### 45. Speech limited to ten seconds in all modes — DONE ✓

**Date**: 2026-08-28

The channel is half-duplex: while someone is talking, nobody else can be heard at all. The 10-second
limit applies to holding the button, to voice activation, to voice messages and
to addressed voice, and is duplicated in the firmware (`PTT_MAX_SECONDS`) — a hung phone
no longer holds the air, the device itself stops the transmission and shows
`LIMIT 10s` on the screen.

The transmit button shows a countdown; at zero the transmission stops even if the button is
held; to continue you need to release and press again. The same countdown
is shown in voice activation mode. Implemented the same way on the phone and in the
desktop client.

**SOS mode removed** from the app and the firmware: a separate alarm button next to the
transmit button got pressed by accident, and in a network where everyone hears each other, a separate
alarm channel isn't needed. The call type code was kept in the protocol table for devices
with old firmware.

### 46. The repeater tested on the bench — DONE ✓

**Date**: 2026-08-28

Text goes through the repeater 5 of 5, beacons 2 of 2, voice — about half
(around 10 packets of 20): the repeater repeats a packet immediately and lands on the tail of someone else's
transmission. This is a known limitation, fixed by shifting the repeat — recorded in the
[ROADMAP](docs/ROADMAP.md).

The repeater check block was moved to the end of the run: rebooting the board reset
the test mode and broke everything that came after (it was 48 of 62). Now — 62 of 62.

### 47. Telegram bridge and an MCP server — DONE ✓

**Date**: 2026-08-28

Feedback from testers is collected in a Telegram group, and reading it manually is
costly. A bot `@meshtrx_bot` was set up: a daemon pulls the group's messages into SQLite, an MCP server
lets an agent read the conversation and reply in it, `/ask` looks for an answer in the project's
documentation.

**Only the daemon** talks to Telegram: long polling hands an update to exactly one
client, and two processes would start taking messages from each other. Everything else
communicates through the database — a side benefit is that sending survives a restart.

The token is kept outside the repository, in `~/.config/meshtrx/telegram.env` with 600 permissions.
The message tone is moved to `tools/tgbot/persona.md`: we write as a team member, without
signatures or bureaucratese, but to a direct question about who is answering, we answer honestly.

### 48. v4.4.4 — the speech limit and countdown in production — DONE ✓

**Date**: 2026-08-28

Released what had accumulated since 4.4.3: the ten-second speech limit (in the app
and duplicated in the firmware), the countdown on the transmit button and in
voice activation mode, the removed SOS mode, the version on the settings screen taken from the build instead of
the hardcoded string 4.3.1.

**Built**: three firmware images (V3, V4 rev 4.2, V4 rev 4.3) and the APK `versionCode` 49.
The signature was compared with the published 4.4.2 and 4.4.3 — the same fingerprint,
`b7c5983e…`, the update installs over the installed one.

**The bench couldn't be run**: both boards disconnected from USB, no ports were
left in the system. The verification isn't lost though — the firmware code hasn't changed by a single line since
commit `9b79ec7`, on which the bench gave 62 of 62; everything that landed between it and
the release concerns the Telegram bridge and documentation. The binaries were built from
verified code, but there's no live run of this exact build — it's worth repeating
when the boards are back on the desk.

**Site**: `web/out/` uploaded to the VPS, an archive of the previous version was taken before uploading
(`/root/meshtrx-backup-4.4.3-20260828-2046.tar.gz`, 31 MB). Verified: both domains
respond 200, the download page shows 4.4.4, the hashes of the four published files
match the locally built ones. Previous versions were left on the server — links to
them have already spread through conversations.

**The changelog** is described in terms of consequences: "one transmission lasts no longer than ten seconds,
because while one person talks, nobody else can be heard at all". At the same time, the calque
"Bluetooth advertising" was removed from the 4.4.1 entry — in Russian a device announces itself on the air.

### 49. v4.4.5 — audio settings stopped disappearing — DONE ✓

**31.08.2026.** The whole release grew out of a single question in the group: "how do I set up
voice modulation and the end-of-transmission sound?".

**There is no modulation and there won't be**: voice goes through the Codec2 codec at a constant 3200 bit/s,
there's nothing to adjust the timbre with. That's what we answered, adding a paragraph to the guide — the question
will come up again.

**The end-of-transmission sound** was hardcoded (`AudioEngine.playRogerBeep`). Some people
need it to tell "finished talking" from "the link dropped", for others it's a nuisance
indoors — a toggle was added in the "Audio" section.

**Two more things surfaced in the same place.** None of the audio settings
survived a restart: receive volume, PTT RMS, the VOX threshold and delay lived only
in memory, and values tuned to one's own voice silently returned to the defaults —
from the outside this looked like "VOX triggers at the wrong time again". And the VOX sliders
were never filled with the current values at all and always showed 800 from
the layout, so the setting was adjusted blind. And the third: "New device (forget
current)" did `prefs.edit().clear()` — together with the node address, the conversations,
file history, peer list and call sign disappeared, although the person chose in the menu to forget
the radio, not to reset the app.

**The firmware didn't change by a single line** — on the site it kept version 4.4.4 and its own
date (`VERSION.firmwareDate`), so people don't reflash their radios for nothing. The
changelog says this in plain words.

**Built and published**: APK `versionCode` 50, signature `b7c5983e…` — the same as
4.4.2–4.4.4, the update installs over the top. The hash of the published file was compared with the one downloaded from
the site, `meshtrx-latest.apk` points to it as well, both domains respond 200, the old
versions are in place. An archive was taken before uploading
(`/root/meshtrx-backup-4.4.4-20260831-1800.tar.gz`, 42 MB).

**The bench was run the same day, after the release**: 61 checks of 62. The only
failure — "B answers PING" in the very first block: the bench was started right after
flashing, and the PING went out while the board was still booting; a repeated run on warmed-up
boards got a reply. Voice through the repeater again showed exactly half:
10 packets of 20 forwarded — this is a known half-duplex limitation, not a regression.

**Why the run didn't happen on 28.08 — the diagnosis then was wrong.** It wasn't about
USB dropping off (the ports really did disappear, but they came back). The V4 rev 4.3 board
was still in **repeater mode** from earlier experiments: the flag lives in NVS and
survives reboots, and in this mode the firmware doesn't create the application's LoRa
task — `INFO` shows `lora=0`, `RX STATS` is empty, silence on the radio while the console
is alive. From the bench's side this looks like "the board is there, there's no link". It's fixed
with the `REPEATER OFF` command (reboots into normal mode). In all its time in this role
the board forwarded zero packets — nobody nearby was transmitting.

### 50. v4.4.6 — the device turns off with the button — DONE ✓

**31.08.2026.** A question from the group: "how do I turn off the node? it's on all the time".
The answer was discouraging — there's no power switch on the board, there was no shutdown in the firmware,
the only option was to disconnect USB or the battery.

**How it's done.** Three seconds of holding the button in normal mode (eight in
repeater mode — there holds of up to three seconds are taken by resetting statistics and leaving
the mode), a large `SLEEP` label on the screen, then deep sleep: BLE
stopped, the radio put into a real `radio.sleep()`, the amplifier unpowered, the screen
turned off together with Vext. While the button is held, a countdown runs — without it a person
holds blind and releases too early. Wake-up with the same button; waking from deep sleep
on the ESP32 is a full boot, which is exactly what you expect from "turn on".

**The wake-up mechanism was chosen based on facts.** `esp_deep_sleep_enable_gpio_wakeup` for
the ESP32-S3 isn't available (`SOC_GPIO_SUPPORT_DEEPSLEEP_WAKEUP` isn't declared) — the compiler
said exactly that. What works is `ext0`, which is supported on the S3 and accepts any
RTC pin, which GPIO0 is. The return code is checked: going to sleep without an alarm clock
means a brick until the power is disconnected, so on an error the device doesn't sleep but
shows the error on the screen and restarts.

**Diagnostics.** The wake-up reason was added to the `EVT BOOT` line. The reason was
personal: after putting the board to sleep, I reopened the port, saw a boot and took it for
a wake-up — but it was a reset over the DTR/RTS lines, `reason=POWERON`. You can't tell one
from the other without this line. The correct check is done in one continuous
session and gives `reason=DEEPSLEEP wake=BUTTON`.

**Verified.** Entering sleep and waking up — on a live V3 board. Bench: **62 of 62**
in 405 s, fully green for the first time since 28.08. Voice through the repeater is still
10 packets of 20 — a half-duplex limitation, not a regression.

**Published.** Three firmware images, sha256 compared with the ones downloaded from the site. The app
stayed at 4.4.5 and is shown on the site as a separate version with its own date:
there's no need to reinstall it, and the changelog says this in plain words.

### 51. The V4 rev 4.3 board transmitted bypassing the amplifier — FIXED ✓

**02.09.2026.** A complaint came from the group: two Heltec V4 rev 4.3 boards "don't see each
other, there's no link at ten meters". The analysis found the cause in our firmware.

**What it was.** On the KCT8103L (revision 4.3), the CTX control line on GPIO5 is the
receive/transmit switch, `HIGH` = transmit. In the code it was called
`PA_FEM_RX_MODE`, the comment described it as "receive mode", and it was
never raised: the block that switches it for the duration of a transmission was under `#ifdef PA_FEM_TX_MODE`,
which is defined only for revision 4.2 with its GPIO46. So on 4.3 the transmission
went to the antenna through the receive path, bypassing the amplifier. On top of that, the firmware
lowered the chip's own power, counting on the gain: `TX power → 14 dBm
effective (radio 8, PA +6)`.

**Measurement.** A pair of boards, the same distance, the same power, the boards weren't
touched between firmware versions: it was **−78 dBm**, it became **−20 dBm**. Fifty-eight decibels — that is,
practically nothing was going out on the air. A repeat measurement gave the same −20.

**Why it wasn't caught earlier.** On the bench the V3 ↔ V4.3 pair lies half a meter apart, and
there's a link at any power. The asymmetry in the logs (the V3 arrived at −56, the V4.3 at
−72) was seen and taken as normal. Meanwhile the specification `docs/HELTEC_V4_SPECS.md`
described everything correctly: `LORA_PA_CTX`, `HIGH = TX`. The error was born when the
specification was carried over into code — and lived in a comment that looked like an explanation.

**What was done.** There's one control line for both revisions (`PA_FEM_CTX`, GPIO46 on 4.2
and GPIO5 on 4.3): `HIGH` for the duration of a transmission, `LOW` the rest of the time — which matches
both receiving through the low-noise amplifier and the safe state of the
GPIO46 strapping pin.

**A side effect for the bench.** The signal became so strong that the calibration doesn't
land in the working window even at the minimum −9 dBm (−23 dBm at half a meter).
The bench was taught to distinguish this from a link failure: a signal that's too strong counts with
a note "the boards are close".

**Verified.** Full run 61 of 62; the only failed check is the
repeater's beacon counter, which passes when the block is run on its own (2 of 2).

### 52. v4.4.7 — the V4 rev 4.3 transmit fix in production — DONE ✓

**02.09.2026.** A release for the single fix from entry 51: on revision 4.3
transmission bypassed the amplifier, measured before and after — −78 dBm versus −20 dBm.

Firmware 4.4.7, the app stays at 4.4.5. Everyone with a V4 rev 4.3 must update:
before this version the radio put out a fraction of a percent of its power, and any
of their range observations before updating are meaningless. The fix doesn't
concern the V3 and V4 rev 4.2 — the amplifier control worked correctly on them.

Three images built and published, sha256 compared with the ones downloaded from the site.

### 53. App 4.4.6 — the delivery check mark and the phone in the bench — DONE ✓

**06.09.2026.** A complaint from the group after street tests: "It doesn't show delivery in the private chat.
Or rather, it doesn't detect it".

**Cause.** The confirmation comes with the number under which the message went
on air; the message itself didn't store that number. The lookup worked like this: the remainder of the send
time modulo 256 was compared with the number — the values aren't related at all, and
a match occurred roughly once in 256. The second consequence turned out worse than
the first: not getting "its" confirmation, the app repeated the message
three times, occupying the shared half-duplex channel four times longer than needed. That bothered
everyone on the network, not just the sender.

**The bench learned to see the phone screen.** The radio worked flawlessly, and that's what the bench
checked — but everything broke in the app, in the blind spot. Block `[14]`:
the phone connects to board B over adb, sends an addressed message to board A and
checks the check mark, the arrival of the confirmation and the absence of retries. Three pitfalls
found live: look up elements by IDs, not coordinates (the PIN dialog
moves up with the keyboard); there are 45 seconds to connect, after which the radio drops
the link with a silent client; ask the board for the PIN with a new `PIN` command and
match by the second-to-last octet of the MAC — the last one in the BLE address is one
greater than in the name.

**Measurements before and after:** it was `00:15 → BSV ✗`, three retries in the log, the recipient received
three packets; it became `00:20 → BSV ✓`, no retries, one packet received.

**Run:** 67 of 68 (there are now 68 checks). The failed one is a timeout of the file
completion event with an intact pattern; when the block is run on its own, 21 of 21.

App 4.4.6, firmware stays at 4.4.7. The same signature, `b7c5983e…`.

### 54. App 4.4.7 — tails in the text and the check mark on voice messages — DONE ✓

**06.09.2026.** Both defects were found by users, and both are in the app, not in the
radio.

**Extra characters at the end of received messages.** Screenshots from the group: on one
radio the tail was `mt`, on another `с` and garbage; in the same messages the sender was
`TX-??` and the signal level `0dBm`. Three symptoms, one cause. The firmware sends the
phone `[command, RSSI, text, 0, two bytes of the sender address]`, but the app
looked for the end of the text as the first zero byte — **from the start of the packet**. With a zero
RSSI, the zero found was the RSSI itself: the boundary moved to the end, the address got glued
to the text, and the address itself was read beyond the end of the packet. The tails are literally
addresses: `mt` = `6D 74` from MeshTRX-6D74, `с`+garbage = `63 D0` from MeshTRX-63D0.
Now we look for the end starting from the third byte.

**The check mark on voice messages.** Text waits for a confirmation from the radio and gets a mark, but
a voice message goes as a file — and the outcome of that transfer never reached the chat: the message
stayed "sending" forever. Now the result of the transfer is carried over to the
message. Confirmed on the bench: `11:45 → TX-C4C8 ✓`.

**Along the way, a false alarm was cleared.** Sending files from the phone seemed broken —
the receiver pulled in one chunk at a time through NACK rounds. After rebooting
the sending board, 13 transfers in a row went through in 2.66 s each, there's no memory leak
(−100 bytes over eight transfers). The culprit was the state of a board that had lived for a day under
the bench, not the code: the hypotheses about Bluetooth, power and overload were refuted by
measurements.

App 4.4.7, `versionCode` 52, the same signature. The firmware stays at 4.4.7.

### 55. Firmware 4.4.8 — the repeater no longer returns a message to its author — DONE ✓

**06.09.2026.** From the group, right after a third node appeared in the role of
a repeater: "a message to the common chat is duplicated, apparently by the repeater". Voice
wasn't doubled, though.

**Cause.** The repeater re-emits the packet as is, changing only the TTL, and the sender's own
message comes back to it — the app shows it as
incoming next to the outgoing one. Dedup by `(sender, seq)` is powerless: what gets into its cache
is what was received, and our own message we sent rather than received.

**Fix.** On receive we drop a packet with our own sender address — for both
text and voice. Voice wasn't doubled only because during its own transmission
the radio doesn't listen to the air, but an echo through the repeater was possible.

**Verified** on the bench: broadcast 20/20, voice 100/100, the repeater forwards
text 5 of 5, "the packet doesn't multiply — one repeat each", beacons 2 of 2.

Firmware 4.4.8, the app stays at 4.4.7.

### 56. Firmware 4.4.9 — the repeater shows whom it hears — DONE ✓

**06.09.2026.** A suggestion from the group: the nodes already send coordinates, so the
repeater could show a map. It already parsed beacons before — it took the address for
repeat protection and threw the coordinates away.

**What was added.** A station table of 32 entries (call sign, coordinates, RSSI,
charge, time of the last beacon), a `/api/nodes` endpoint, a `/map` page with a radar and
a map to choose from. The radar is drawn in the browser and always works; the map pulls tiles
from the internet, so it loads on a button press and explains if there's no network.

**Connecting to a home network from the page**: network scan, password check without
saving, and only then "Connect". The repeater now works
as an access point and a client at the same time (`WIFI_AP_STA`) — previously, with a saved
network, it switched to pure client mode, and if the network didn't come up, there was no way to reach the page.

**Three findings that the live device gave.** The page hung white for half a minute:
the map library was loaded from the internet, which isn't there in access point mode.
Scanning for networks blocked the web server entirely. And the script didn't run at all —
in two places there were quotes inside quotes, and one error killed all of the page's code.
The latter is now caught by `firmware/test/check_web_page.py`: it assembles the page from the
firmware's literals and checks it with `node --check` in a second, instead of an hour with
a phone and reflashing.

Firmware 4.4.9, the app stays at 4.4.7.

### 57. Firmware 4.4.10 — the map doesn't reset its zoom — DONE ✓

**06.09.2026.** Twenty minutes after the 4.4.9 release, from the group: "the map
works! just one thing, the map automatically re-centers and re-zooms after
some timeout — I move it, zoom in, and it resets".

The cause is direct: the page refreshes data every five seconds, and `drawMap()` on
every refresh called `fitBounds()` over all stations. Now the fit happens once,
on the first display; after that only the markers update. The overall view is restored by
the "Show all" button.

Firmware 4.4.10, the app stays at 4.4.7.

### 58. Firmware 4.4.11 — partially received voice isn't played out with noise — DONE ✓

**07.09.2026.** From the group: "through the repeater the voice message goes through in full, but the phrase
doesn't all get through, after a few words — it's just noise until the end of the recording. Without
the repeater this doesn't happen".

**Cause.** A lost piece is zeros in the receive buffer, and Codec2 decodes them
not into silence but into hiss. The firmware handed the whole buffer to the phone: the code literally
said "play it in any case (even if corrupted)". Through the repeater the losses are
higher — it repeats packets in the same half-duplex channel.

**Fix.** A voice message received incompletely is handed over up to the first gap: the boundary
is taken from the bitmap of pieces that was already kept for re-requests. If nothing
arrived — it isn't handed over at all.

**What didn't work.** Reproducing the truncation on the bench: re-requests complete the file
even with 55% loss of all packets, and at 85% the transfer doesn't finalize. The case
"arrived, but with gaps" doesn't happen with boards half a meter apart — it lives specifically on
the repeater. No regressions: files, voice, recovery — 26 checks of 26.

Firmware 4.4.11, the app stays at 4.4.7.

### 59. App 4.4.8 — the cross stopped lying about delivery — DONE ✓

**07.09.2026.** From the group, while measuring range alone: "delivery isn't always
detected correctly. It says it didn't arrive, but it did. That's why I didn't go
far today".

**Cause.** The app waited two seconds per attempt for a confirmation, made three
attempts and drew the "not delivered" cross. But it only knows that it didn't get
a reply: the message could have arrived, and the confirmation could have been lost — it
comes back through the same half-duplex channel, and through a repeater the round trip is twice
as long. Meanwhile the retries went out on top of the reply that hadn't arrived yet, occupying that
very channel.

**Fix.** The pauses grow: 3, 5, 8 seconds. When they're exhausted — a separate
state "sent, no reply" (↑); the cross is kept for a real send failure.
A late confirmation sets the check mark retroactively — previously it was ignored,
because it looked for messages only in the "waiting" state.

**Verified on the bench with a phone:** the recipient moved to another channel — "↑" after
15 s instead of a cross; the recipient on its own channel — a check mark after 4 s.

App 4.4.8, `versionCode` 53, the same signature. The firmware stays at 4.4.11.

### 60. Finding a free channel — firmware 4.4.12, app 4.4.9 — DONE ✓

**09.09.2026.** Range measurements showed that voice gives up before text, and
one of the likely causes was a busy channel: 868 MHz in a city is shared by intercoms,
weather stations, meters, alarms. There was no way to check this — the channel was chosen
at random.

**What was done.** `loraScanChannels()` goes through all 23 channels and measures the
air level (`getRSSI(false)` — noise, not a packet). The level is taken as the
loudest sample of a series, not the average: interference rarely holds steady, and by the average
a channel that looks quiet may turn out unusable. A `SCAN` command in the bench console,
command `0x34` over Bluetooth with a `0x35` reply, a "Find a free channel" button in
the app settings — the three quietest channels with levels, the noisiest for
comparison and a reminder to change the channel on all devices, including the repeater.

**Measured on the desk:** the quietest were CH 20 and CH 22 (−108 dBm), the noisiest CH 3
(−93). A fifteen decibel difference — interference is visible and measurable.

Receive is interrupted during the scan (there's one radio), so it's an action on
a person's command, not a background task. No regressions: text, voice, channel
changes — 17 checks of 17.

Firmware 4.4.12 and app 4.4.9 work only as a pair: the radio does the scanning.

### 61. Changing the channel over the air — the whole group at once — DONE ✓

**10.09.2026.** Finding a free channel shows where to move, but
everyone has to move at once: a radio left on the old channel
disappears for the group. Going around every device by hand isn't always possible — some radios are
in other people's pockets at that moment, and the repeater may be on a roof.

**What was done.** A `PKT_TYPE_CHANNEL_SET` (0xE7) packet: the new channel and the switch
delay. The command goes as three copies in a row — a single packet in half-duplex
is easily lost, and the cost of losing it here is high. Everyone who heard it, including
the repeater, switches simultaneously after 10 seconds; the sender leaves
last, while the command can still be repeated.

**Return for stragglers.** A node that moved to the new channel and heard
no one there for two minutes returns to the old one on its own. So that "no one can be heard" doesn't
mean "everyone is just silent", after the switch each radio checks in three times
with a beacon, spread out in time. Its own transmission doesn't count as a sign of life —
for that, reception is separated from the radio's overall activity.

**Control.** A "Change channel for all" button in the app settings (command
`0x36` over Bluetooth) and a `Set all` button on the repeater page. The command
`CHALL <channel> [delay]` in the bench console.

**Verified on the bench:** two boards move from 10 to 12 and stay together after
2.5 minutes; the link on the new channel works; a board that left alone came back
on its own. The repeater moves with the group and stays on the new channel.

**Two bugs along the way.** Changing the frequency doesn't resume receive — after
`setFrequency` an explicit `startReceive()` is needed, otherwise the radio goes to the new channel
deaf. And the channel number in `main.cpp` lives separately from the radio module: the repeater
switched, but INFO and the phone showed the old channel until this variable started
being updated.

**The bench was fixed too.** The phone check block assumed that the phone would
connect to the second board, but the phone chooses the radio itself. When it picked the first one,
the message went to itself, nothing appeared on the air, and the check
declared the link broken. Now the recipient is the board the phone
isn't connected to.

### 62. Channel change: the repeater and the radios stopped drifting apart — 4.4.14 ✓

**10.09.2026, evening of the same day.** From the group after the 4.4.13 release: "the channel changed on the
nodes, but not on the repeater itself", followed by "changing channels for everyone works
unreliably".

**One cause for both cases — the return for stragglers.** It's meant for a radio
that moved to the new channel alone, and measures silence over two minutes. But the group
may simply be silent: the regular beacon goes out every five minutes. The repeater is silent
always — it only forwards others' traffic — so it followed the group and two
minutes later came back, leaving the nodes on the new channel. Reproduced on the bench:
a command from the repeater, a node moved aside — rollback after 2.3 minutes.

**Fix.** A repeater that broadcast the command from its own page doesn't
return at all: the person pressed the button deliberately. One that moved on a command from the
air waits ten minutes. The radio now waits the same. After the switch
the repeater also checks in with a beacon — without that, a radio that moved to the same place
thought it was left alone.

**A rejected hypothesis.** I thought radios without a phone were sleeping through the command: intermittent
receive is designed for a long preamble, and the command went with the normal one. A series of
six changes on a sleeping radio went through on the old build too — that's not it.
I kept the long preamble as insurance at range, but no gain was
measured on the desk.

**Also.** The repeater page shows the planned switch and the
seconds until it: previously it silently showed the old channel for another ten seconds,
and that looked like a button that didn't work.

**Verified:** a radio left alone holds for 2.5 minutes (the old
build left); a "node + repeater" pair together after 2.7 minutes; three
changes in a row from both sides; main blocks 38/38.

### 63. The repeater's access point turns off when connected to a network — 4.4.15 ✓

**10.09.2026, evening.** From the group: "the repeater doesn't need to be an access
point, a regular WiFi client is enough, and this way it's broadcasting extra. And WiFi
does make noise for the node after all. Even at the level of the board's isolation".

Keeping the access point together with the client was decided in entry 57 — for access to the page
if the network didn't come up. A useful safeguard, but a constantly running transmitter
next to a receiver is a price that there's no reason to pay.

**What was done.** Connected to a network — the access point turns off, a pure client remains.
The network has been gone for more than half a minute — the access point comes back: the half-minute delay
is needed so that a router reboot doesn't bring it up every time. For three minutes after
saving a new network the access point stays up regardless: the person sets up the network while
connected to the access point itself and would be kicked off exactly when the page shows
the new address.

**A small thing noticeable in the log.** Whether a network is saved is now remembered in memory:
the watchdog asked NVS every five seconds and got "no key".

**Verified:** without a saved network the access point comes up, the page responds,
the bench's on-air blocks 25 of 25. The "connected to a network — the access point turned off" scenario
wasn't reproduced on the bench: it needs a real network with a password.

**A run mistake that cost ten minutes:** the first bench run after the changes
showed no link at all. The cause wasn't the code — the board was left in
repeater mode from the previous manual check and, naturally, didn't respond
like a normal radio.

### 64. The WiFi client without a network jammed the repeater's receive — 4.4.16 ✓

**11.09.2026.** The mode split (entry 63) brought a regression: the repeater
without a saved network started coming up as `WIFI_AP_STA` — an access point plus a client
that had nowhere to connect. Previously in this case it was a pure access point.

**Measured on the bench.** With the client: voice through the repeater — 0 forwarded
packets of 20, one lost broadcast out of twenty, 20 checks of 22. Without
the client: 10 of 20, 20 of 20, 22 of 22. So the idle client
part was jamming reception — exactly what was written in the group: "WiFi makes noise for the node,
even at the level of the board's isolation".

**Also.** In the channel list on the page the current channel is marked with the word
"now": the list shows the person's choice, not the radio's state, and from the
screenshot that was sent it read as "the repeater is confused about its channel"
(CH 16 in the list, CH 19 in the table). I checked in a browser: the selection isn't
overwritten by anything — neither on reload nor on the page's auto-refresh; there was no bug in the
firmware.

**Lesson.** The regression shipped to production because after the WiFi mode change
I ran the on-air blocks on a build where the repeater had no saved network,
and saw 25 of 25 — while the difference shows up specifically in the repeater block with
voice, which wasn't part of that run.

### 65. The second phrase in a row was lost through the repeater — 4.4.17 ✓

**14.09.2026.** A conversation in the group about a chain of three repeaters on high-rises
started with a suggestion to "store the IDs of packets already transmitted and not
repeat them". The repeater has had such a mechanism from the very start — a ring
cache of 64 entries, key "sender + number + type", a 30-second window. Checking
showed that the key is unreliable.

**Defect.** The voice packet number reset to zero on every PTT press.
The second phrase within the repeater's memory window matched the first on all
key fields and was dropped entirely. Reproduced on the bench with sparse
packets to exclude half-duplex losses: the first phrase 10 of 10, the second
five seconds later 0 of 10, all 10 dropped.

**Fix.** The number is continuous, the start of a phrase is determined by the
PTT_START flag. The voice memory is three seconds instead of thirty: an eight-bit number
at twelve packets per second wraps around in twenty seconds, and in a long
conversation a fresh packet would match an old entry. The cache is 128 entries instead of 64.

**Why this doesn't solve the three-repeater problem.** Airtime was calculated
for SF7 / 250 kHz / 4-7: a 39-byte voice packet takes 53 ms at an 80 ms
interval. One talking station is 67% of the channel, with one repeater 133%, with
three 267%. Dedup removes duplicates but doesn't create capacity: three
repeaters that hear each other won't carry voice on one channel. What's needed is
zones and a backbone outside the shared channel — over IP between repeaters or with a second
radio module. This is in the plans.

### 66. Main screen: button down, summary up — 4.4.18 / app 4.4.11 ✓

**15.09.2026.** From the group, with a screenshot of the main screen: "mostly, radios
are made for the left hand, and the button is on the side, a phone doesn't have that. The call button
is too high, it's awkward to press, it could be moved lower, and the top could hold the node's
name, the current channel, whether it's in a group, and whether there's a repeater in the group. The time of
the last activity with RSSI and dB to the last recipient, or, in
the case of a repeater — the repeater's level".

**What was done.** The "Talk" button moved down, under the thumb. Screen
order: summary, receive modes, recent list, who we're talking to, status, button.
The summary has the number of stations heard, the repeater with its level, and the last activity
on air with RSSI and SNR. The "a minute ago" line ages on its own, so it's
recalculated on a timer, which is removed together with the screen.

**What the firmware was missing.** The repeater was no different from a regular
radio: the BEACON_FLAG_REPEATER flag existed in the protocol, the flags even reached the
phone in byte 27 of the neighbor message, but the firmware didn't set them, and the
app didn't read them. Now it sets and reads them.

**A bug that only the screenshot caught.** The first version of the summary duplicated the
call sign and channel — they're already in the app header one line above. While you look at
the code, you don't see it: the fragment's layout knows nothing about the activity header.
I installed the build on the phone, took a screenshot — and the duplicate became obvious.

**Verified:** on the bench a regular station sends flags=00, a repeater flags=08,
on-air blocks 23 of 23; on the phone — "no repeater heard" changed to
"repeater TX-C4C8 (-23 dBm)" when it was enabled on the second board.

**Not done from the request:** "whether it's in a group". The app doesn't have groups yet,
there's a stub with an empty list in the code. The number of stations heard is shown
instead.

### 67. Air encryption — 4.4.19 / app 4.4.12 ✓

**16.09.2026.** From the group: "a pity there's still no privacy in conversations
in the form of encryption". The first stage of the plan from the article "Encryption in 39 bytes".

**What was done.** The payload is encrypted, the header stays open: the repeater and the
"mine or not mine" filtering work from it, and the repeater doesn't need the key — it
forwards packets without looking inside. The cipher is a stream cipher (AES-256 CTR), the payload length
doesn't change; two bytes of epoch and six bytes of signature are appended.
A voice packet goes 39 → 47 bytes, 53.4 → 60.5 ms on air: given how LoRa rounds symbols,
six bytes of signature cost as much as four.

**Epoch.** The packet counter is eight-bit and wraps around in twenty seconds
of speech. Without an epoch the stream would be encrypted with the same keystream over and over — that reveals
the content without any key at all. The epoch is advanced on every wrap of the counter, and in
NVS it's written with a margin of 64 wraps: the flash memory wouldn't survive a write every twenty seconds.

**A key from a passphrase.** The owner asked whether a simpler cipher with a short key
would do. The answer: the key length affects neither the packet size nor
the airtime — the key isn't transmitted, the signature and the epoch go on air. What was inconvenient
was entering 64 hexadecimal characters, so that was replaced with a passphrase: the radio
derives the key itself, the phrase isn't stored in the phone. A four-character fingerprint
lets you compare the key out loud.

**Two measurements along the way.** 120,000 key derivation rounds take 7.4 seconds —
longer than a person will wait; we took 50,000 (3.4 s) and honestly wrote in the interface
that it's the phrase length that protects against brute force, not these seconds. And the phrase length is counted in
characters: five Russian letters looked like eight in bytes.

**What isn't there yet.** Files aren't encrypted: a file chunk packet has no
sender address, and the cipher counter of two speakers could coincide — fixing that changes
the packet format. Beacons are also open, so the call sign and coordinates are visible. The
documentation says this plainly.

**Verified:** text and voice under a shared key (20 of 20), without a key and with a different
key the receiver doesn't parse foreign traffic, a repeater without a key forwards as
usual, the key from the phone and the phrase in the console give the same fingerprint. Without a key — 36
checks of 36.

### 68. The flag on the repeater's map — 4.4.20 ✓

**17.09.2026.** From the group, for the second time: "please remove the flag — walking around the city
with an antenna linked to such a map, I'll get tired of explaining". The person
wrote again because the first fix didn't work.

**Why it didn't work.** Leaflet has `display:inline !important` on the flag with
the same selector we added, and its styles are loaded dynamically — later than
ours. With equal weight and equal specificity, the later one wins.

**Fixed in two ways.** A longer selector — higher specificity, and the
load order no longer matters. And the attribution prefix is disabled altogether: our own block
instead of the stock one, containing only the map source.

**Verified in a browser**, not "because the line was added": it was
"Leaflet | OpenStreetMap" with the flag, it became "OpenStreetMap".

**About Yandex Maps.** The owner asked whether we could switch to them. We can't, for
three reasons: taking tiles outside their API is prohibited, the JS API key is bound to a
domain, and the repeater page has no domain — only an address on the local network,
and finally the map is needed where there's no internet at all. We decided not to add a
choice of map source.

**Lesson.** A fix that overrides someone else's style must be checked in a browser.

### 69. A zero signal level turned out to be the top of the scale — 4.4.21 / 4.4.13 ✓

**17.09.2026.** "Why RSSI sometimes comes in as zero" had been hanging among the open
questions since the start of the month. A screenshot from the group gave the reason to look into it: a station
next to the repeater showed "0 dBm".

**Measurement.** Transmitter power versus the level on a neighboring board: −9 → −17,
−3 → −10, +3 → −4, while +8, +14, +20 and +22 give exactly zero. In the radio library
the packet level is computed as minus half of an unsigned number, so zero is
the upper limit of what can be measured. SNR meanwhile comes in normally, hence the
impression that it's specifically RSSI that's lost.

**So there was no bug.** What needed fixing was the display: a person sees zero and
reads "no signal", although the station is right next to them. Everywhere the level is shown
to a person, it's now "≥0 dBm" — on the repeater page, in the summary, in the peer
list, on the radar, in the chat, in the recipient picker and on the map. In the app it's
one function instead of six places with copied formatting.

**A practical consequence for measurements.** Levels above −10 dBm are indistinguishable: when
measuring in the field, stations must not be placed right next to each other, otherwise the power difference on
air isn't visible at all.

### 70. The app learns about releases, the radio reports its version — 4.4.22 / 4.4.14 ✓

**18.09.2026.** From the group: "please add an update function to the
app so I don't have to go to the site every time". Releases come out several
times a week, and a person learned about them only if they visited the site themselves.

**On the site** there's now a latest.json: current versions and links, generated at the
build stage from the same constants as the download page, the build number is taken directly
from build.gradle.

**In the app** — a line about versions and a check button; once a day the check
runs on its own. Without a network it stays silent: the radio is needed where there's no network, and complaining about it on
every launch is pointless. Android asks the person to confirm an APK install, that can't
be bypassed, so the button simply opens the file.

**In the firmware** there's now a version. There wasn't one at all: to understand what was on the radio,
you had to remember what it was flashed with. Now it's in version.h, the radio reports
it over Bluetooth on connection and on request, and the app shows it in the
"Device" line and compares it with the site.

**Protection against divergence.** The version is written in two places — in the firmware and in the
site constants. The site build compares them and fails on a mismatch: verified
right away, bumping the version only in the firmware stopped the build, showing which
number was where.

**Version comparison** goes by the build number, not the string: "4.4.9" as a string
is greater than "4.4.13". For the firmware, where the number is only a string, the comparison is by the numbers
between the dots; eight cases checked, including an empty string and garbage.

**Verified on the phone in both directions:** on the current version "The latest version
is installed", on a deliberately outdated build — "App 4.4.13 is out, you
have 4.4.12" and a button that opens the browser on the file. Along the way the case
without the site got checked: the file didn't exist yet, and the app honestly said the site was unavailable.

### 71. A radio with a key listened to unencrypted traffic — 4.4.23 ✓

**18.09.2026.** From the group: "Heltec v3 when changing the encryption keys (different keys
on different nodes) the devices keep talking as if nothing changed".

**The cause was mine.** Different keys were rejected correctly, but unencrypted packets were
accepted by a radio with a key — I had allowed that myself for compatibility with old firmware.
The result was worse than no encryption: a single radio without a key is enough, and the
conversation bypasses the cipher while people believe it's protected. Exactly the case
described in our own article: protection that works only sometimes is more dangerous than
none at all, because people rely on it.

**Fix.** With a key set, unencrypted voice and text are dropped.
Beacons and calls remain open and are accepted: otherwise the peer list
disappears, and the coordinates and call sign aren't encrypted anyway.

**A side effect, mentioned in the changelog:** after the update
a radio will stop hearing those of its group whose key isn't set or whose firmware is older than
4.4.19. This is the correct behavior, but a person needs to know why the link
"disappeared".

**Seven key combinations checked**, including a beacon under a key and working with no
keys at all; a full run without encryption 36 of 36.

### 72. The encryption key wasn't loaded at startup — 4.4.24 ✓

**18.09.2026, evening.** From the group: "I enter the keys, the fingerprints are the same,
I save the settings, the radios can't send each other messages" and "after
closing the app the keys aren't saved".

**Cause.** The cryptoInit() call ended up, when encryption was added, inside the
repeater mode branch. The key was written properly, but it was loaded at startup only
by the repeater — in normal mode the radio, after being turned on, believed
there was no encryption.

Both complaints are explained by one thing: while the radio didn't reboot, everything worked and the
fingerprints matched; after being turned off, one ended up without a key, and the link
disappeared — the second one, with a key, no longer listens to unencrypted traffic (entry 71).

**Fixed:** the call was moved before the mode selection; on connection the radio itself
reports the key state to the phone; the key write is checked by the number of bytes.

**Lesson.** I did the "does encryption work" check in a single session, without
rebooting the boards. Everything that's stored between power-ons must be checked with a
reboot — otherwise only the RAM is being checked.

**Bench:** link under a key, reboot both, the key is in place, text and voice
go through (20 of 20), removing the key on one breaks the link. Full run 25 of 25.

### 73. The firmware version on the device itself — 4.4.25 ✓

**19.09.2026.** From the group: "where can I see the node's current firmware
version number?". The answer was awkward: nowhere except the app, and only since 4.4.22.

Now the version is shown on the radio's screen at power-on, as a line in the table on
the repeater page and in the INFO reply for the bench. The question "what do I have installed"
is answered without opening the phone.

**Bench:** INFO reports the version, 21 checks of 21.

### 74. App and firmware versions — on two lines — app 4.4.15 ✓

**19.09.2026.** From the group: "the node's current firmware version should be shown on a separate
line, not the app version, so you know whether its firmware is up to date".

A fair point: the firmware version was appended to the app line and read
as one whole. Now there are two lines, each with its own state — "latest
version" or "such-and-such is out". The "Download" button is shown only for the
app: firmware can't be updated with a button, it's flashed with a cable, and offering
otherwise would be dishonest.

Separately, honest answers are provided instead of an empty space: "radio not
connected" and "doesn't report its version (older than 4.4.22)".

**Not checked by eye.** Installing on the bench phone requires confirmation
on the device itself, and the owner wasn't around; verified that the build passes and the
layout IDs match. Look at the screen at the first opportunity.

### 75. You can see when the keys diverge — 4.4.26 / 4.4.16 ✓

**19.09.2026.** From the group: "when keys are applied, the nodes stop receiving
each other's messages, without keys everything works". The person has two different phones,
Android 15 and LineageOS, and two radios.

The most common cause of this is diverging phrases: the keyboard adds a space
at the end or substitutes a letter, the key comes out different, and the radios honestly stop
hearing each other. From the outside this is indistinguishable from silence.

**What was done.** The radio tells the phone that it hears packets but can't decrypt them
with its key; the app shows this as a line under the fingerprint. The same
message is sent when someone nearby is talking without encryption while we have a key set.
The notification is sent no more than once every three seconds, so as not to flood the channel during a voice
stream.

**A takeaway for the interface.** Where protection discards something, the person must
see the reason. Silence after enabling encryption looks like a breakdown, and
the first thing a person does is turn encryption off.

**Bench:** with different keys "packet not decrypted: foreign key", with
the same keys the link works; run 17 of 17.

### 76. Text from the phone bypassed encryption — 4.4.27 / 4.4.17 ✓

**19.09.2026.** From the group: "the fingerprints match, radios with a key don't receive
messages". The fingerprints really did match — the cause wasn't the keys.

**Text has two send paths.** Through the shared queue (that's how the bench sends) and the direct one
(that's how messages from the app go out). I only encrypted the first. A radio with a
key legitimately dropped unencrypted packets, and it looked like "encryption
breaks the link". The voice wake packet — the first frame of a
phrase — also went out through the same direct path.

**Why I didn't catch it myself.** All my checks went through the bench console, i.e. along
the encrypted path. The "text under a key arrives" check was green, while the
person with a phone saw the opposite. Lesson: you need to test along the same path that
the person uses, not the one convenient for the bench. The bench now has a
check of sending from the phone under a key.

**Also:** the app didn't see the key after a restart — the radio reported the
state before the phone subscribed to notifications. Now it's after
a second and a half, plus the app asks on its own.

**And one more:** every other time the bench thought repeater mode hadn't turned on.
The command printed its reply and immediately rebooted the board, cutting off the transmission. Now the
reply waits until it's sent — a race that had been spoiling runs for weeks.

**Bench:** 25 of 25, sending from the phone under a key arrives.

### 77. Hearing unencrypted traffic — the person's choice — 4.4.28 / 4.4.18 ✓

**19.09.2026.** From the group: "the link with keys works. There's one unpleasant thing:
if encryption is on on one node, it stops seeing the shared
unencrypted chat".

The behavior was intended deliberately (entry 71): a radio with a key doesn't listen to
unencrypted traffic, otherwise one radio without a key nullifies the encryption. But the choice should
belong to the person: some need both the shared chat and their own group under a key.

**Done:** a toggle in settings, off by default. When it's on,
unencrypted messages are visible and marked with a lock — protected and unprotected shouldn't
look the same. The radio tells the phone in a separate byte whether the
message was encrypted; old firmware doesn't send it, and then there's no mark.

The setting is stored in the radio, not the phone: it's about what the radio accepts from
the air.

**Bench:** by default unencrypted is dropped, after enabling it's accepted,
encrypted is always accepted; run 17 of 17.

### 78. Clearing the chat history — app 4.4.19 ✓

**20.09.2026.** From the group: "a button to clear the chat history is missing".

The button is placed in the chat itself, in the filter line, not in settings: people look for it
where they read the conversation. Confirmation is mandatory and states the number of
messages — what's deleted can't be restored.

The confirmation text says plainly that the conversation is stored only on this
phone and the other parties keep their copies: the person has to understand that they're
clearing their own copy, not everyone's.

**Not checked by eye.** The bench phone has a system install warning hanging
that a person needs to tap; the version there remained 4.4.13. The build
passes, the layout and the handler are in place.

### 79. The firmware version didn't reach the phone — 4.4.29 / 4.4.20 ✓

**21.09.2026.** The bench phone's screen became available again, and the very first
power-on showed what you can't see in the code: the app said "the firmware doesn't
report its version (older than 4.4.22)", although the radio had 4.4.28.

**Cause.** The radio sent the version and the key state as two notifications
in a row. The BLE stack accepted the second, the first was lost — only the key state
reached the phone. I spread the sending out in time: the version a second and a half
after connecting, the key a little over two seconds. The app log
showed "Radio firmware: 4.4.28".

**Also** a duplicate was removed: the "Device" line repeated the app and
firmware versions, which had been moved to separate lines the day before.

**Checked by eye** — which was worth waiting for the phone for: the chat
clear button is in place, the confirmation states the exact number ("125 will be
deleted"), after clearing the history is empty and stays empty after a restart.
The encryption section and the "hear unencrypted traffic" toggle are in place.

**A separate finding.** APK installs failed not because of the person: the phone
had a debug build, and a signed one was being installed — Android refuses with
different signatures. It looked like "the confirmation wasn't tapped".

### 80. "Change channel for all" and the "unencrypted" mark — 4.4.30 / 4.4.21 ✓

**21.09.2026.** Two complaints from the group, both about a button that "pretends".

**The "change channel for all" button did nothing.** In the app, choosing a channel immediately
moves your own radio, and the person presses "change for all" while already on the desired
channel. Meanwhile the firmware exited `broadcastChannelSet` on the condition
`newChannel == currentChannel` — the command never went out on air at all. Now a matching
channel doesn't cancel the broadcast: the command goes out, only the radio's own
switch isn't scheduled (`alreadyHere`). The same was fixed in the repeater. In the app the button
opens a separate channel list with a "(now)" mark instead of reusing the
current selection.

**The lock on unencrypted messages was read the other way round.** Half the people understood 🔓 next to a message
as "protected". It was replaced with words: "unencrypted". Verified on a live
phone — an unencrypted message arrives with the line "11:16 −29dBm unencrypted",
an encrypted one with the same pair of radios — simply "11:18 −29dBm".

**A false alarm.** Before this, it seemed that the radio received an unencrypted message,
but the app didn't show it. It turned out the test text was sent to the address
`FFFF`, while the broadcast address in the protocol is `0000`: the packet was honestly
dropped as not ours. The mistake was in the check, not in the firmware.

**Bench:** 17/17 (ping, text, voice 100/100, channels, stability).

### 81. The bot removed: we read the group under our own name — 22.09.2026 ✓

**How it was.** Since 15.09.2026 the group's conversation was read by our own bot: on the website
server `meshtrx-tgbot` ran around the clock — Telegram long polling, SQLite with
the conversation, and an MCP server that Claude Code brought up over ssh. Everything rested on
one Bot API limitation: `getUpdates` keeps unread updates for about a day,
so the daemon had to run all the time, and therefore live on the server.

**Why we moved away.** In a neighboring project the same task is solved without a server:
a user MTProto client (Telethon) from a personal account. The group history is
available for any period, so a continuously running process isn't needed at all —
the feed is brought up for the duration of a session and goes away with it. Three
things that each already took up time go away too: the bot token on someone else's machine,
finding a working `api.telegram.org` address from Russia, and silent loss of
messages when two processes share one long poll.

**What it became.** The tool `~/.meshtrx-tg/tg-watch.py` — outside the repository:
the session file is full access to the account, and the repository is public. Reading —
`pull`, the feed during a session — `watch-feed.sh` every 90 seconds, sending — `send`
with text from a file, every sent message is written to `sent.jsonl`.

**What we lost deliberately.** The `/ask` command and the bot's documentation search. People
ask questions in an ordinary message, the documentation is read directly from the repository —
and the one answering `/ask` was an agent anyway, not the bot.

**Messages now go out under the owner's name,** not the bot's. That was the goal:
in a small group, talking with a live person is more honest than with a bot that has
the same person behind it. The cost — a mistake in the text looks like the owner's mistake, so
the text is taken from a file, not from a shell string, and everything sent is logged.

**The server was cleaned out entirely:** the service, the unit, `/opt/meshtrx` (717 MB), the
`meshtrx` user and the route entry in `/etc/hosts`. The website on the same machine wasn't affected.

### 82. Message notifications — 4.4.31 / 4.4.22 ✓

**22.09.2026.** A request from the group: "what about system notifications about new
messages from private chats or even all of them". The case is obvious — the radio catches a
message while the phone is in a pocket, and there was no way to find out about it.

**What the firmware was missing.** The phone couldn't tell a private message from a
common one: the BLE `RECV_MESSAGE` packet never carried the recipient address —
only the text, the sender and the RSSI. The radio checked the address itself and silently decided
whether to show the packet, but didn't tell the phone the result of the check. Added an
"addressed to us" flag as the last byte; at the same time fixed a buffer that was
one byte short for an 85-character text.

**How it's done in the app.** Two notification channels: private — with high
importance and sound, the common chat — normal and silent. The split is done precisely with channels, not
with notification fields: in Android the importance is set per channel, and a person can
later configure each one their own way using the system's tools.

A notification isn't shown while the app is open: reporting what's already
on the screen is noise. For this a visibility flag was added to the state, which
the main screen sets.

The notification ID is distinct for each sender and separate for private and common:
otherwise a silent message to the common chat overwrote a private one from the same person, which
turned up on the first check — the second notification simply replaced the first.

**Setting** — "about all" (default), "private only", "don't notify".
It's a phone setting, it doesn't go to the radio, so it's saved immediately, without "Apply".

**Verified on a live phone,** all three modes: with the app open
there are no notifications; minimized, two different ones arrive — "TX-C4C8 — to you personally" with
sound and "TX-C4C8 — to the common chat" silently; in "private only" mode the common one
stays silent; in "don't notify" both stay silent. Bench 17/17.

### 83. Messages without a phone and an honest check mark; Bluetooth in the shade — 4.4.32 / 4.4.23 ✓

**13.10.2026.** Two complaints from the group (zloynub, 10.10).

**"The check mark is there, but the message isn't".** The recipient's radio confirmed over the air any
addressed message it received, regardless of whether a phone was connected to it. Without a phone
the text went to `bleSendNotify`, which returned false, and the message was lost, while
the sender saw "delivered". There was no inbox buffer at all.

Done:
- `inbox.cpp` — a ring buffer of variable-length entries (a short message
  takes as much space as its text). On the V3 8 KB in the shared heap (~200
  messages), on the V4 128 KB in PSRAM. When space runs out — the oldest are evicted.
- While there's no phone, or it hasn't said anything yet in this connection, incoming messages go
  to the buffer; while the buffer isn't empty — new ones also go there, so as not to mix up the order.
  They're delivered 3 s after connecting, after the version and key, one at a time with a
  150 ms pause. The age in seconds (4 bytes) is appended to the `RECV_MESSAGE` packet — the chat
  shows the time of receipt, not the time of connection. The old app doesn't read the tail.
- **Phone readiness — not by PIN.** The app doesn't ask for the PIN of a familiar radio when
  reconnecting, and `bleLinkAuthorized` stays false
  forever. The indicator is `blePhoneSpoke`: the phone sent at least one command.
- The LoRa `TEXT_ACK` got an eighth `status` byte: 0 — handed to the phone, 1 —
  accepted by the node, waiting in the buffer. The old firmware's 7-byte ACK is read as
  "delivered". BLE `MESSAGE_ACK` — a third byte with the same meaning.
- Removed an extra `MESSAGE_ACK` that the receiving radio sent to its own phone with
  the number of the *received* message: the phone found *its own* outgoing message with the same
  number by it and gave that a check mark.

The app has a new `ACCEPTED` status — "✓ accepted by node" in amber: in words, not a
second check mark, which would promise more than what happened. Retries stop
on it — the recipient's radio already holds the message.

**Bluetooth in the notification shade.** The app didn't watch the adapter and learned about a disconnect
only from GATT, and when it's turned off from the shade Android often doesn't send that callback.
Plus several places where the status got stuck on "connecting": the timeout required
a live `bluetoothGatt` (with the adapter off, `connectGatt` returns null),
`autoConnect` exited via `return` after CONNECTING, with a wrong PIN
`disconnect()` didn't report the disconnect. Now: an `ACTION_STATE_CHANGED` receiver
(turned off — `dropLink`, turned on — reconnect after 1.5 s), a single
`dropLink()` with one `onDisconnected` per connection, callbacks from the previous GATT
are ignored, sending text checks the write result.

**Also — a long-standing save bug.** `saveMessages()` was called right after
`postValue` and saved the old list: after a restart the check marks
rolled back to ⏳, and a message that had just arrived might not be saved. The list is now
passed explicitly.

**The changes from the Mac on 24.09** (red "unencrypted", time, AGC) went out in an APK under the old
number 4.4.22 — the file on the site was simply replaced, and for those who already had 4.4.22,
the app didn't report an update. They were included in the 4.4.23 release notes.

**Verified.** A new `test_inbox.py` (a BLE phone emulator): without a phone —
"accepted by node" and 3 entries in the buffer; after connecting all three arrived in
order with an age of 21–23 s, buffer empty; with a phone — "delivered" without
an age. 10/10. A live phone: `phone` block 16/16, "✓ accepted by node" in the chat,
the mark persisted after restarting the app. Bluetooth via the tile in the shade:
turned off — "Disconnected" immediately, the input field inactive; turned on — reconnect
after 2 s without any taps. Full bench 66/68: "channel in the working window" (the boards are close)
and "84 characters" — the board received all 84, the report line was truncated in the V4's USB CDC.

**Bench:** `ttyUSB0` — V3 (`heltec_v3_dev`), `ttyACM0` — V4.3 (`heltec_v43_dev`).
The V3 build flashes onto the V4.3 without errors, but the board is then silent in the console.

**iOS** doesn't read the third byte of the confirmation and the age yet: it shows
"delivered", as before, and the connection time.

### 84. iOS: messages from the iPhone didn't arrive; "accepted by node" — iOS 1.0.1 ✓

**13.10.2026.** We took on supporting "accepted by node" on the iPhone — and it turned out
that addressed messages from the iPhone didn't work at all. The packet went out without an address
(the radio took the first two bytes of the text as the address), there was no recipient picker,
delivery confirmations weren't handled, the encryption and "to us personally" flags
were read from the wrong bytes, the keepalive didn't reach the firmware — a connection without a PIN
dropped after a minute. Everything was fixed, details in `ios/DEV_LOG.md`.

For the first time iOS is built remotely: from Linux over SSH to the Mac
(`~/bin/meshtrx-ios.sh`), with installing to the iPhone and building the IPA there too. Verified
on a live iPhone 11 and the bench radios.

### 85. Voice on the iPhone and the end-of-transmission signal — 4.4.33 / 4.4.24 / iOS 1.0.2 ✓

**13.10.2026.** A comparison of the iOS and Android screens (see `ios/DEV_LOG.md`) and then
a live check of iPhone ↔ Android voice on the bench; the iPhone is built over SSH on the Mac.

**Why there was no voice at all on the iPhone** — found layer by layer, each one hiding
the next:
1. A packet of 8 frames / 64 bytes instead of 4 / 32, receive expected 68 bytes instead of 36.
2. Playback lived in the microphone engine — without PTT there was nowhere for it to play.
3. A `Data` slice in the decoder crashed the app when receiving a recording.
4. `codec2_create(3200)` — the bitrate was passed instead of the mode number (0).
5. **The main one:** `project.pbxproj` had `CODEC2_MODE_EN_DEFAULT=0` without
   enabling 3200 — `codec2_create` returned NULL for any mode. It was found
   like this: the same library on Linux/macOS created the codec, but on the iPhone it didn't;
   the only difference was the build flags. The iPhone log via
   `devicectl … --console` + `print` (NSLog doesn't go there).

**The end of a phrase from the iPhone was cut off** — iOS audio input lags by 100–200 ms, and
the microphone was turned off immediately; plus encoded frames were discarded by a
"button still pressed" check. The microphone now records 0.25 s more after release.

**The end-of-transmission tone didn't arrive** — a firmware bug, not the iPhone: `pttStop` sent
PTT_END directly and **unencrypted**, and a radio with a key and without "hear unencrypted traffic"
threw it away. It also affected Android ↔ Android with a key. Now it goes through the speech queue:
encrypted and after the last frames (4.4.33).

**Volume and wheezing** (both platforms): receive volume — soft saturation
(tanh) instead of multiplication with clipping; microphone AGC 4000 instead of 8000 (speech
peaks were clipped before the codec); Android's private PTT recording is level-matched by
volume (it was 5–7 times quieter) and got a tone at the end; iOS — the `.default` audio
mode and the loudspeaker explicitly.

Verified by ear by the owner: the common channel and private recordings in both directions,
the whole phrase, the tone at the end.

### 86. Russian text was cut off silently; a crash on reopening — Android 4.4.25 ✓

**13.10.2026.** The message field limited input to 84 **characters**, while the firmware takes
84 **bytes** of UTF-8: a Russian letter is two bytes, and everything after ~the 42nd letter the radio
silently dropped. Now the input filter counts bytes (a paste is trimmed at
whole characters), with a remaining counter next to it, like on the iPhone.

Along the way: the app crashed when reopened over an already open one —
`lastRxDeviceId.observe(viewLifecycleOwner) { _ -> }`: an empty lambda is one
shared object, and with two voice screens LiveData threw "Cannot add the same
observer with different lifecycles". The subscriber did nothing — removed.

Verified on the phone: 90 Latin letters → 84 in the field, counter 0; double
launch — the app survives.

### 87. A crash on first launch on Android 14+ — Android 4.4.26 ✓

**19.10.2026.** RuStore rejected 4.4.25: "doesn't launch" (Samsung A15 on
Android 16, Vivo V27e on Android 15). Cause: MainActivity immediately called
`startForegroundService`, and the service — `startForeground(CONNECTED_DEVICE)`, while
the permissions dialog was still open. With targetSdk 34, Android 14+ requires an already
granted BLUETOOTH_CONNECT/SCAN for this service type and throws a SecurityException.
It didn't show up for us: on the bench phones the permissions were granted long ago.

Now the service only binds to the screen at first, and goes into the foreground
once Bluetooth is allowed (`goForeground()` in onCreate/onStartCommand, called from
onRequestPermissionsResult). Without permission, scanning for the radio doesn't crash but says
"allow Bluetooth in settings".

Verified on a clean Android 15 emulator: the 4.4.25 crash reproduced; 4.4.26 —
denying all permissions and 1500 random taps without crashes; "Allow" in
the dialog → the service in the foreground (connectedDevice).

### 88. V3 boards at 433 MHz — firmware 4.4.34 / Android 4.4.27

**24.10.2026.** Someone in the group wants to test MeshTRX on four Heltec V3s
in the 433 MHz variant. A separate build `heltec_wifi_lora_32_V3_433`
(`-DBAND_433`): the LPD band 433.075–434.79 MHz, 5 channels 433.225 + n×0.300
MHz at 250 kHz, power no higher than 10 dBm. The grid is set in `lora_radio.h`
(`BAND_BASE_KHZ`, `BAND_STEP_KHZ`, `NUM_CHANNELS`, `MAX_TX_POWER_DBM`); the hardcoded
23 channels and 863.15 were also removed from the repeater web page.

The radio reports the grid with a new command `0x3E BAND_INFO` (base kHz, step, number of
channels, power) right after the reply to the version request. Android, the iPhone and the
desktop program build the channel list and power limit from it;
without a reply (firmware before 4.4.34) they assume 868. Along the way: Android sent the version
request right after the settings request, and the write was lost (writes without response
go one at a time) — now with a 700 ms pause and a re-request on keepalive.

Verified on the bench: both boards (868 ones, on the desk) flashed with the 433 build — start
at 433.225 MHz, 10 dBm; bench run 65/68, three failures analyzed: the
isolation check used channels 5 and 6, which don't exist in the 433 grid (moved to 1 and 2),
the other two passed on a repeat (19/19). The phone shows CH 0 · 433.225 MHz and
a list of five channels. A group member is testing on real 433 boards.
The iPhone couldn't be built — the Mac was unavailable; the app code was updated.

### 89. Voice messages in the common channel — firmware 4.4.35 / Android 4.4.28

**25.10.2026.** Alexey from the group asked for voice messages in the chat that
can be replayed. They existed, but only in the private chat: the 🎤 button was shown
only with a recipient selected, because the firmware accepted a file only to its own
address. In the common channel (where people write most often) a voice message couldn't be sent.

Firmware: a file with address 0000 — broadcast to all. There are no confirmations (everyone would
answer at once), so a file of up to 40 chunks (a 10 s voice message is 34) goes out in two
passes, FILE_END twice; the result for the phone is a new status 6 "sent to all". The receiver
hands over what it received on FILE_END or on a timeout (voice — up to the first gap).

Along the way an old bug was found: handing a received file to the phone goes in 100-byte pieces
with a pause (20 KB — ~20 s), and a new reception starting during that time freed
the buffer that was still being read from, and at the end the new one was freed — the file was lost,
and a crash was possible. Now the hand-over takes ownership of the buffer.

Android/iPhone: the 🎤 button also with "To: All" (if the firmware is ≥ 4.4.35), status
6 → ↑. The firmware wizard on the site: "Erase the board completely" — for Rustam (a V4.3
after Meshtastic) the phone connected and immediately disconnected; the group confirmed
that a full erase helps.

Bench: a new check "voice message to all" in both directions 34/34, full run 68/70
(two call failures, 17/17 on a repeat). From the phone: a voice message to the common channel
received by the second board 13/13, an incoming voice message to all is visible in the chat with ▶.
Noticed: a radio without a phone in power-saving mode receives file parts with errors
(in test mode — without) — in practice it doesn't matter, such a radio doesn't store files.

### 90. A crash on Xiaomi a minute after minimizing — Android 4.4.29

**26.10.2026.** Rustam (Redmi Note 12 Pro, Android 13): the app closes
about a minute after being minimized. From the error text in Xiaomi's crash dialog —
`IllegalStateException: Fragment VoiceFragment not attached` in the summary timer
("N stations heard", every 15 s). Reproduced on the emulator by changing the theme: when
the window was recreated, MainActivity added all tabs again on top of the
restored ones, the old "Voice" screen's timer stayed in the queue
(`view.postDelayed` from a detached view isn't removed) and fired on
a destroyed fragment. HyperOS recreates the window of a minimized app by itself.

Fixed: on recreation the restored tabs are used (by tag), the timer
is on its own Handler with an `isAdded` check. Along the way: crash recording (CrashLog) with
an offer to send a report on the next launch; the osmdroid map doesn't
repeat vertically and doesn't zoom out beyond the whole world.

Verified on an API 35 emulator: the old 4.4.28 crashes with the same text ~15 s
after a theme change; 4.4.29 — three window recreations and 800 random taps without
crashes, the tab after recreation is the same.

### 91. Power "resets to 14" — Android 4.4.30

**26.10.2026.** Rustam: power above 14 dBm doesn't stick. The settings screen didn't
read the values from the radio: the power slider opened at 14 from the layout, Duty
Cycle — off, beacon — "5 min", and "Apply and save" sent all
of that to the radio. Now the reply to the settings request is parsed into ServiceState
(deviceTxPower, deviceDutyCycle, deviceBeaconSec), the screen sets them only
when a value changes (the poll every 15 s doesn't override the slider under a finger), after
the grid arrives the power is set again. The default limit before BAND_INFO is
28 dBm, otherwise V4s with old firmware lost power above 22. The same in iOS
(not built: the Mac is unavailable).

Verified on the bench phone: a power of 20 dBm, set in the radio from the console,
is visible in the app after reconnecting.

### 92. A new look — Android 4.4.31

**27.10.2026.** A new mark (a phone, an "RX" board, a "T" antenna) and colors: the main
theme is blue-yellow, the additional one is "Khaki" (Settings → "Appearance"). Colors are
defined by `?attr/mtx_*` roles in two themes, `Colors` switches them when the
window starts. 14dp corner radii, the "Talk" button is yellow (ochre in "Khaki") as a
glass button: a rim, a light disc with a border, a highlight. A new icon
(adaptive, `mipmap-anydpi-v26`) and splash screen: the mark, "MeshTRX", a caption, no
camouflage.

Verified on the bench phone and the emulator in both themes.

### 93. Unread counters — Android 4.4.32

**27.10.2026.** A request from the group: to see how many messages and calls were
missed. On the "Chat" tab — the number of incoming messages (text and voice) that arrived
while the chat wasn't on screen; on "PTT" — missed calls: the call ended
(the radio sent TIMEOUT/CANCELLED or the call screen counted down 30 s), and it was
neither accepted nor declined. One call isn't counted twice (key: sender +
number + time). The counter is reset when the tab is opened, recreating the window
doesn't touch it.

Verified on the bench: two messages from C4C8 → "2" on "Chat", opened the chat — 0;
an all-call with no answer → "1" on "PTT", opened — 0.

### 94. Addressed PTT: "not delivered" although it arrived, and an old message instead of the new one — Android 4.4.33, firmware 4.4.36

**28.10.2026.** Artyom: an addressed transmission with the "Talk" button sometimes shows "not
delivered", although the other person heard it; sometimes it doesn't arrive; once the other person
received the previous message instead of the new one. Two causes.

The app waited for the result for exactly 15 s (VoiceFragment), while the service and the radio wait until the
file timeout; with re-requests delivery takes longer, and the screen showed a red
status. Now we wait for DONE/FAILED for up to 2 min, the button is returned after 15 s.

Firmware: in FILE_START the session number, size, name and sender were overwritten
before the "busy" check. If the receiver was still waiting for the tail of the previous transfer, while
the sender had already given up and started a new one, the new chunks landed in the old buffer with the
old bitmap — the phone got a mix, mostly the previous recording.
Now on "busy" nothing is touched; a new session from the same sender
closes the hung previous one; receiving doesn't overwrite a file not yet handed to the phone.

Bench (both on 4.4.36): files of all types and sizes in both directions, broadcast
to all, resends at 10/25/40% loss — 24/24 and 27/27, four runs.

### 95. The encryption key is applied, but the app says "unencrypted" — firmware 4.4.37, Android 4.4.34, iOS 1.0.5

**01.11.2026.** A group member set the same passphrase on two radios,
pressed "Apply key" — the phrase left the field, but the line stayed orange
"Unencrypted", there was no fingerprint. He decided the key didn't work.

It reproduced on the bench: the radio derived the key (E500 in 2.9 s) and immediately stopped
passing unencrypted traffic — a radio without a key reported "packet not decrypted" — but
the KEY_STATE reply, sent directly from the BLE write handler after three seconds of
key derivation, didn't reach the phone. The fingerprint appeared only after
reconnecting. It isn't lost every time: a repeat attempt on 4.4.36 went through.

Firmware: the write handler only remembers the phrase, key derivation and the reply happen
in `loop()`. Android and iOS: 5 s after "Apply key" they ask again for
the key state (GET_KEY_STATE) — this also helps with old firmware. The desktop
already asked again before.

Bench: 4.4.37 + the old app — fingerprint right away; 4.4.36 + the new
app — fingerprint right away and again after 5 s; the iOS build passes.

### 96. The radio by cable: USB on a computer and OTG on Android — firmware 4.4.38, Android 4.4.36, desktop 1.2.0

**03–05.11.2026.** Requested in the group: Bluetooth holds up poorly on some
phones, and with a cable the phone can be kept in airplane mode. The protocol is the same
as over BLE, but in `0xC1 SLIP(data+CRC16) 0xC0` frames over the USB port alongside the
firmware log; an empty frame every 5 s, the link lives for 15 s. No PIN is needed over the cable.
While the cable link is alive, the board doesn't advertise itself over Bluetooth.

Android — our own CP2102 (V3) and CDC-ACM (V4) drivers without third-party libraries.
Found on the bench: the service looked at the cable only at startup — now also on
every opening of the window; turning Bluetooth off killed the status while the cable was alive.

Desktop: opening the port doesn't touch DTR/RTS — otherwise the board reboots.
When the V4 was yanked out during a write, the bench laptop's USB controller (AMD xHCI
0000:03:00.3) died entirely together with the hub and Bluetooth; it's brought back with an
unbind/bind of the xhci_hcd driver.

Bench: V3 and V4 over OTG on a Huawei — text in both directions, voice from the phone;
the 4.4.38 working builds over USB reply with the version and settings.

### 97. A PTT button on the node and launching the desktop program on old macOS — firmware 4.4.39, Android 4.4.37, desktop 1.2.1

**06–07.11.2026.** People in the group (Bely Makhaon, Twentin Quarantino, Eli
Nomad) asked for a "Talk" button on the node itself, so that the phone on a cable could stay in
a pocket. The button shorts GPIO47 to GND: the pin is on the V3 and V4 headers and isn't used
on the board (the V4's GNSS is on 38/39). The node sends the phone 0x3F [1/0], the phone records
the voice — to the common channel, like the on-screen "Talk" without a recipient. The built-in PRG
won't do: holding it for 3 s turns the node off. Android: the "microphone" type was added to the
service (since Android 11 recording with the screen off is forbidden without it) —
only once the microphone is already allowed, otherwise Android 14 closes the app.
Bench: the PTTBTN command on the V3 → the phone records over Bluetooth for 4 s → the V4 received 47
packets, with the screen off (Android 10) — 49.

Issue #134 (Architeg): the desktop program 1.2.0 didn't launch on
Monterey and Ventura — QtGui from PySide6 6.10+ requires macOS 14.4, and Codec2 from
Homebrew and numpy 2 on Apple M require the build machine's version. For macOS: PySide6
<6.8, numpy <2, Codec2 from source with MACOSX_DEPLOYMENT_TARGET=11.0, a build
step checks every library (189 Mach-O files in the build, all ≤ 11.0).
GitHub no longer provides macos-14 — the Apple M build is on macos-15.

### 98. Settings were reset on connection — firmware 4.4.40, Android 4.4.38

**08–09.11.2026.** A complaint from the group (ash.FPV): "Beacon", "Station list" and
"File history" revert to 5 min / 60 min / 30
days on every connection. Three causes: the firmware didn't parse beacon_interval in SET_SETTINGS
(the app had been sending it from the very start, the node silently skipped it — the
beaconSetInterval function existed, but nobody called it); the station list
period and the file history period weren't stored anywhere, and the screen on opening wrote the
values from the layout itself — and even after saving to prefs the screen managed
to be created before the service loaded them, and overwrote them; the beacon was sent to the
node only on "Apply and save". Now the beacon is sent immediately on selection,
the screen reads the saved values directly from prefs.

Bench: 2 h and 90 days survive a restart; "15 min" → the node replies
beacon_interval 900; the working 4.4.40 on the V4.3 over the cable — 900 and back to 300.
The bench laptop's USB controller hung a second time (08.11, during adb install
over the cable) — brought back with unbind/bind.

### 99. A Bluetooth headset button as PTT — Android 4.4.39

**10–11.11.2026.** Requested by Vyacheslav Fedorov (a headset button, a selfie button,
the Q2L speaker-mic). The headset button was done: MediaSession catches HEADSETHOOK and
PLAY_PAUSE; a headset sends a short press, so it's a toggle (press —
transmit, press again — end), the 10 s limit as before, a tone at the start. During
transmission — the headset's voice channel (SCO; Android 12+ setCommunicationDevice,
earlier startBluetoothSco), AudioEngine records with preferredInput. The setting is
off by default: while it's on, pausing music from the headset doesn't work.
Bench (Android 10, no headset, press via `media dispatch play-pause`):
the V4 received 68 packets, with the screen off — 74. The headset microphone wasn't tested.
Speaker-mics like the Q2L have their own protocol for each model, not done.

### 100. The headset button didn't stop the transmission — Android 4.4.40

**11.11.2026.** Vyacheslav Fedorov, Redmi AirDots 2: with "Phone audio
device" enabled on the headset, transmission starts on the button, but the second press
doesn't end it — Gemini pops up, only the 10 s limit stops it. Without
that option and with a speaker that has buttons — everything works. Cause: for the headset
microphone we enable SCO, the headset goes into call mode, and the button goes to the
phone as a voice assistant call (BVRA), not AVRCP play/pause. Now by
default it's the phone's microphone; "Talk into the headset microphone" is a separate
setting, off.

### 101. V3 memory: the lora and usb task stacks — firmware 4.4.41

**18.11.2026.** The bench started failing the "A: memory didn't leak" check: V3 min_heap
46,936 bytes with a 50,000 threshold. There's no leak — the minimum is the same from run to
run and falls on a 20 KB file transfer with the phone connected.
Comparison on the V3 with a phone (the same bench): 4.4.37 — 84,132 after boot,
minimum 56,816; 4.4.39 and 4.4.40 — 74,252 and 46,936. The difference of 9,880 bytes comes exactly
from the `usb` task (4.4.38, the cable link): its 8 KB stack always exists, even
without a cable. Hence the file ceiling on the V3: the firmware accepts a file only if
30 KB will remain after the buffer — it was ~54 KB, it became ~44 KB (the documentation says 100 KB).

The `lora` stack 16 → 8 KB (per the bench ~3 KB is used, codec2 isn't called on the node),
`usb` 8 → 6 KB (the cable runs the same command handler as Bluetooth, where
5 KB of NimBLE stack is enough for it). A `usb=` field was added to `INFO_TASKS` — the headroom.

**Bench** (V3 + V4.3, phone on the V3): V3 85,260 after boot, minimum during the
run 57,944 — the memory check passes; V4.3 116,092. Stack headroom: lora
5,208 of 8,192, usb 5,244 of 6,144 (the bench doesn't exercise the cable link), no panics or
reboots. 68/71: "voice message B→all", "no duplicates" and "file under opposing
traffic" fail in the first run right after flashing B and pass on a repeat
(28/28) — the same on the unchanged 4.4.40, unrelated to the stacks, not analyzed.

**Release 4.4.41.** The app stays at 4.4.40. The firmware was built on the bench
laptop (pioarduino 55.03.311, Arduino 3.3.7 / IDF 5.5.0 — the same platform as
the previous releases; the file sizes match 4.4.40 to within hundreds of bytes). On the
dev VPS `platform = …/stable` resolved to 55.03.312 (Arduino 3.3.12 / IDF
5.5.5), and the firmware there comes out 37 KB smaller — it wasn't used for the release,
the platform in platformio.ini should be pinned separately. The release V3 and V4.3 on
the bench: the V3 booted, the phone connected and sees "Radio firmware: 4.4.41".
In the guide and README the file ceiling is now per board: V3 ~55 KB, V4 ~85 KB.

### 102. Development from a VPS: the bench over the network, a pinned platform

**18.11.2026.** The project is run from a dev VPS, the laptop only holds the hardware: two
boards and a phone. The board ports reach the VPS through an ssh tunnel over RFC2217
(`esp_rfc2217_server` on the laptop, 127.0.0.1 only), the phone's adb server —
through the same tunnel. The bench accepts `rfc2217://` addresses (`MESHTRX_BENCH_PORTS`,
`serial_for_url`); for a network port DTR/RTS are lowered before opening — with
RTS raised the V3 hangs in reset. Flashing over RFC2217 with ~100 ms to the laptop
didn't work out: esptool doesn't change the speed, the V4.3 without VID/PID doesn't enter the bootloader —
the finished .bin is flashed with esptool on the laptop itself. The APK is built on the VPS
(SDK, NDK 26.1, JDK 21) and installed on the bench phone.

The platform is pinned: `stable` on the VPS resolved to 55.03.312 (Arduino 3.3.12 /
IDF 5.5.5), the firmware came out 37 KB smaller than the releases. The releases were built on
55.03.37 with Arduino 3.3.7 / IDF 5.5.0; PlatformIO doesn't change an already downloaded
framework when the platform changes, so it's specified explicitly in `platform_packages`. The build
on the VPS is now the same size as 4.4.41, to the byte (a 70-byte difference — the build
time and the ELF hash).

**Bench from the VPS:** 69/71, V3 memory 57,944, no reboots. "File under opposing
traffic" — the same first-run failure after flashing. "Broadcast delivered"
19/20 twice in a row — and when reading both boards directly on the laptop, also 19/20:
the V4.3 loses lines in its USB output (whole lines disappear, sometimes they're glued together
`len=7EVT TEXT_STORED`) when there are many events in a row. The packets were received —
it's the output, not the air. Not analyzed; worth checking whether it affects the cable
link with the phone on the V4.3 — it goes through the same USB.

### 103. V4: losses in USB — the Arduino 3.3.7 HWCDC driver, the V4s moved to 3.3.12

**18.11.2026.** The V4.3 line losses from entry 102 were analyzed. The culprit isn't the bench or
the air, but the ESP32-S3 built-in USB driver (HWCDC) in Arduino 3.3.7: when
the port is written to from core 0 while the USB interrupt is serviced on core 1, some bytes
are lost in the middle of a line. `Serial.write` returns the full size anyway —
the error isn't visible from the outside. Core 0 is the radio task, it both prints received
packets and hands frames to the cable link (`usbLinkSend`).

Checked with a temporary console command (a batch of 200 lines, read directly on the
laptop, 3.3.7): from core 1 — 200/200, two tasks on core 1 — 200/200, from core 0 —
134–145, core 0 + core 1 — 158–178; pauses of 2–10 ms between lines almost eliminate
the losses. On 3.3.12 all variants — 200/200. The cable link (A sends `TX AUDIO 100
80`, B's frames are parsed on the host): on 3.3.7 — 96, 99 and 100 voice frames of
100, on 3.3.12 — 300/300. No bad CRCs: frames disappear entirely, i.e. a
phone or computer on a cable with a V4 silently lost part of the voice and messages.

Fixed upstream in 3.3.9 — arduino-esp32 #12606 "fix(hwcdc): fix glitches
in writing"; according to the description, an eternal hang of USB transmission was also fixed there.

This concerns only boards with `ARDUINO_USB_CDC_ON_BOOT=1` — the V4 (4.2 and 4.3). The V3 talks
through the CP2102, it has a regular UART. Moving everyone to 3.3.12 is costly: the framework
takes ~7.4 KB of RAM, the V3's free memory became 77,832 instead of 85,260, the minimum 50,540
instead of 57,944 (the bench threshold is 50,000) — the file limit would go back to ~48 KB, while
4.4.41 had only just raised it to ~55 KB. So in `platformio.ini` the V4 has its own
platform: `platform_v4` = 55.03.312 + Arduino 3.3.12 / IDF 5.5.5, all V3s are still
on 55.03.37 + 3.3.7. The V4 has PSRAM, the heap minimum is 108,616 — plenty of headroom.

**Check after the switch** (V3 — dev on 3.3.7, V4.3 — dev on 3.3.12, bench from
the VPS): 71/71, "broadcast delivered" passed; V3 heap 85,616, min_heap 57,944 — the same as
4.4.41; V4.3 min_heap 108,632. Cable link — 100/100 voice frames in
every run, no bad CRCs. The V3 release build matches 4.4.41 in size
(1,400,384). PlatformIO keeps a single copy of the framework, so when alternating
V3 and V4 builds it gets reinstalled each time — slow, but correct.

### 104. The SX1262 amplifier current limit: 60 → 140 mA — firmware 4.4.42

**19.11.2026.** A V3 user (suso) wrote in the group: with the same 20 dBm,
frequency, BW 250, SF7, CR 4/5, Meshtastic is "more than 5 times" more powerful. The cause was on
our side: RadioLib 6.6 sets the amplifier current limit (OCP) to 60 mA in `begin()`, and we
never changed it. At 20–22 dBm the SX1262 draws more than 100 mA, at 60 mA the
protection kicks in, and the power comes out about 7 dB below the set value — that's the "5 times".
Meshtastic sets 140 mA. Now so do we: `setCurrentLimit(LORA_CURRENT_LIMIT_MA)`
right after `begin()`; `setOutputPower()` preserves the value (it reads the OCP register
and writes it back). This concerns all boards; on the V4 the SX1262 drives an external amplifier,
so the loss there is probably smaller.

Bench: `RADIO` now reports `ocp=`, a check "amplifier current limit
140 mA" was added for both boards — 140/140. Run 72/73: "broadcast delivered" 19/20, but
that's the air, not USB: MSG-002 went out from A exactly when B was transmitting its beacon (half-duplex).
The power can't be measured on the bench — the boards are next to each other and run at −9 dBm, where the current limit
has no effect; confirmation is up to the user with an instrument.

**Release 4.4.42** (19.11.2026, the app stays at 4.4.40): entries 103 and 104.
V3 and V3 433 built on 3.3.7 (1,400,480 / 1,400,496), V4 and V4.3 on 3.3.12
(both 1,360,000 — an alignment coincidence, the images differ). Both release
firmware images were put on the bench and booted. Only the application at
0x10000 is flashed: the bootloader from IDF 5.5.0 stays in place, and board B works on the new application
— it was the same on the bench. The file ceiling on the V4 is now ~78 KB instead of ~85 (108,936
free after boot versus ~116,000): the guide was corrected, the V3 stays at ~55 KB.

## Specification

- `MESHTRX_SPEC.md` v2.0 — the full technical specification
- `MESHTRX_DESIGN_SPEC.md` — UI/UX design (dark tactical theme)
- `MESHTRX_DESIGN_SPEC.md` — UI/UX design (dark tactical theme)
