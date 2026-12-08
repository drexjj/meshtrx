# MeshTRX iOS — Development Log

---

## 2026-03-24 — Project start

### Decisions
- The iOS app will be a port of Android version 4.2.0 (full feature parity)
- Stack: Swift/SwiftUI, CoreBluetooth, AVAudioEngine, MapKit
- **Development environment: Mac Mini 2012 (16 GB RAM, SSD)** — a native Mac
- macOS: **Monterey 12** via OpenCore Legacy Patcher
- Xcode: **14.2** (Swift 5.7, iOS 16 SDK, SwiftUI 4.0)
- Test device: iPhone (have one) + Heltec V3 (have one)
- Budget: $0

### Created
- `ios/IMPLEMENTATION_PLAN.md` — a 17-stage implementation plan (~35-50 days)
- `ios/DEV_LOG.md` — this log

---

## 2026-03-26 — Stage 0: Project setup

### Xcode
- Xcode 14.2 installed, Swift 5.7.2, xcode-select configured
- Additional Tools for Xcode 14.2 installed in /Applications/Utilities/

### Created
- Xcode project: `ios/MeshTRX/MeshTRX.xcodeproj`
- Bundle ID: `com.meshtrx.app`, iOS 16.0+, Swift 5.7
- Folder structure: App, Views (Voice/Messages/Files/Map/Settings), Models, ViewModels, Services, Codec2, Utils, Resources

### Files
- `MeshTRXApp.swift` — entry point, SwiftUI App
- `SplashView.swift` — splash screen with a fade-in animation, 2 s
- `MainTabView.swift` — 5 tabs (Voice, Messages, Files, Map, Settings)
- `VoiceView.swift`, `MessagesView.swift`, `FilesView.swift`, `MapTabView.swift`, `SettingsView.swift` — stubs
- `Models.swift` — port of the Android models (BleState, TxMode, ChatMessage, Peer, FileTransfer, etc.)
- `AppState.swift` — ObservableObject, the counterpart of ServiceState in Android
- `Codec2Wrapper.swift` — Swift wrapper for the Codec2 C library
- `MeshTRX-Bridging-Header.h` — bridging header for C→Swift
- `Info.plist` — Background Modes (BLE, Audio), usage descriptions (Bluetooth, Microphone, Location)
- `MeshTRX.entitlements` — entitlements
- Codec2 C sources copied from Android (51 files)

### Build
- `xcodebuild build` — **SUCCESS** (4 warnings in the Codec2 C code — long→int, not critical)
- Fixed `#include <codec2/version.h>` → `"codec2/version.h"` in codec2.h

### Next step
- ~~Stage 1: Data models~~ — done as part of Stage 0
- Stage 2: BLE manager

---

## 2026-03-26 — Stages 1-3: Models, BLE, Codec2

### Stage 1 — Data models
- Already implemented as part of Stage 0 (Models.swift + AppState.swift fully ported from Android)

### Stage 2 — BLE manager
- `BLEProtocol.swift` — command constants (BLECmd), packet builders (BLEPacket), Nordic UART Service UUIDs, Data parsing helpers
- `BLEManager.swift` — full CoreBluetooth port:
  - CBCentralManager + CBPeripheral delegate
  - Scan by service UUID, MeshTRX- filter
  - Connection, MTU negotiation, service/characteristics discovery
  - Subscription to the TX characteristic (notify)
  - Sending through the RX characteristic (write without response)
  - Auto-reconnect with backoff (3 s, 5 s, 7 s, 10 s), up to 10 attempts
  - Remembers the last device (UserDefaults)
  - Background BLE: CBCentralManagerOptionRestoreIdentifierKey + willRestoreState
  - Connect timeout (10 s), scan timeout (10 s)
  - All convenience methods: sendAudioData, sendPttStart/End, setChannel, sendMessage, sendSettings, sendPinCheck, sendLocationUpdate, sendRepeaterConfig, setTxMode

### Stage 3 — Codec2
- Already implemented as part of Stage 0 (C sources + Codec2Wrapper.swift + bridging header)

### Build
- `xcodebuild build` — **SUCCESS**
- pbxproj generated automatically by a Python script (auto-discovery of Swift/C/H files)

---

## 2026-03-26 — Stage 4: Audio engine

### AudioEngine.swift
- AVAudioEngine-based recording and playback
- Audio Session: `.playAndRecord`, mode `.voiceChat`, defaultToSpeaker
- Recording: tap on inputNode → AVAudioConverter (device rate → 8 kHz mono Int16) → buffer 1280 samples → Codec2 encode → callback
- RMS monitoring: computed on every buffer (for VOX and the VU meter)
- Squelch: an RMS threshold below which audio is not encoded
- Playback: AVAudioPlayerNode, Codec2 decode → volume boost → Float32 buffer → scheduleBuffer
- Volume boost: 0.5x – 3.0x (receive gain)
- Roger beep: 1200 + 1600 Hz, 80 ms, fade in/out
- Routing: speaker / earpiece
- Handles interruptions (phone calls) and route changes
- PTT mode: startRecording/stopRecording (encodes right away)
- VOX mode: startVoxMonitoring (listens to RMS, encodes when sendAudio=true)
- @Volatile property wrapper for a thread-safe sendAudio flag

### VoxEngine.swift
- State machine: IDLE → ATTACK → ACTIVE → HANGTIME → IDLE
- RMS threshold (configurable, default 800)
- Attack time: 50 ms (filters clicks/noise)
- Hangtime: 800 ms (configurable)
- Callbacks: onTxActivated, onTxDeactivated, onStateChanged

### Build
- `xcodebuild build` — **SUCCESS** (15 Swift + 24 C files)

---

## 2026-03-26 — Stages 5-6: Splash/Tab UI + Voice screen

### Stage 5 — Splash + Tab
- Already implemented as part of Stage 0 (SplashView + MainTabView)

### Stage 6 — Voice screen

**Colors.swift** — full port of the color palette from Android (green, blue, red, amber, text, bg, nav)

**PttButtonView.swift** — custom PTT button on a SwiftUI Canvas:
- 5 states: IDLE (green), TX (red + waves), RX (blue), VOX_IDLE (green "VOX"), VOX_TX (red "VOX TX")
- Animated expanding waves during TX (intensity depends on RMS)
- TimelineView for 60 fps animation
- DragGesture for PTT (onChanged=down, onEnded=up)
- Text labels via GraphicsContext.resolve + draw

**VoiceView.swift** — full Voice screen:
- Status bar: connection dot, status, channel, RSSI
- PTT button (central, 180×180)
- VOX state label (auto-hidden in PTT mode)
- Control panel: speaker toggle, PTT/VOX switch, TX/RX indicator
- Listen mode: ALL / PRIVATE ONLY (two segment buttons)
- Call buttons: All, Private, SOS
- List of recent calls (up to 5)
- Dark theme (AppColors.bgPrimary background)

### Build
- `xcodebuild build` — **SUCCESS** (17 Swift + 24 C files)
- Fixed: switch with negative ranges (Swift 5.7), onChange syntax

---

## 2026-03-26 — Stages 7 and 10: Messages + Settings

### Stage 7 — Messages
- **MessagesView.swift** — full chat screen:
  - Filter bar: recipient choice (All / a specific peer), contact filter (Menu)
  - ScrollView + LazyVStack with auto-scroll to the latest message
  - Input bar: TextField, remaining-bytes counter (84 UTF-8), send button
  - Validation: disabled when disconnected or when over the limit
- **MessageBubbleView** (embedded in MessagesView):
  - Outgoing: right, blue background (AppColors.blueBg)
  - Incoming: left, dark background (AppColors.bgElevated), sender name in green
  - Metadata: time, recipient, RSSI
  - Status icons: clock (sending), checkmark (sent), checkmark.circle.fill (delivered), exclamationmark.circle (failed)

### Stage 10 — Settings
- **SettingsView.swift** — Form-based settings:
  - Connection: status with a colored dot, Connect/Disconnect/Forget buttons
  - Radio: call sign, channel (0-22, frequencies), TX power slider (2-30 dBm, EU warning >14), duty cycle, beacon interval, peer timeout
  - Audio: receive volume (50-300%), PTT noise suppression
  - VOX: threshold (100-5000), hangtime (200-3000 ms)
  - Storage: file history
  - Repeater: SSID/password/IP, enable/disable with a confirmation alert
  - About: version, platform
  - "Apply" button — builds the JSON and sends it to the device

### Build
- `xcodebuild build` — **SUCCESS** (17 Swift + 24 C files)

---

## 2026-03-26 — Stages 8-9: Files + Map/Radar

### Stage 8 — Files
- **ImageProcessor.swift** — resize 320×426, JPEG 70%, EXIF fix, 100 KB limit
- **FilesView.swift** — full Files screen:
  - PhotosPicker (SwiftUI) for photos, fileImporter for arbitrary files
  - Preview before sending (image + size + resolution)
  - Size validation (>100 KB — warning)
  - Send / Cancel buttons
  - FileTransferRow: direction, name, size, type, time, ProgressView / status icon

### Stage 9 — Map + Radar
- **LocationManager.swift** — CLLocationManager: GPS + heading, requestWhenInUseAuthorization
- **MapTabView.swift** — Map / Radar tabs:
  - MapContentView (UIViewRepresentable → MKMapView): peer markers, polylines to peers, showsUserLocation
  - GPS status overlay (coordinates or "waiting")
  - GPS sync → appState.myLat/myLon
- **RadarView.swift** — Canvas (SwiftUI):
  - 4 distance rings with labels
  - Rotation by compass (heading)
  - Peers: dots colored by age, callsign + distance + RSSI
  - 10 zoom levels, +/− buttons
  - Cardinal points N/S/E/W
  - Pulsing center (own position)

### Build
- `xcodebuild build` — **SUCCESS** (20 Swift + 24 C files)

---

## 2026-03-26 — Stages 11-12 + Integration

### MeshTRXController.swift — the central controller (the counterpart of Android's MeshTRXService)
- Ties together BLEManager ↔ AudioEngine ↔ VoxEngine ↔ AppState
- **handleBleData** — dispatcher for all incoming BLE commands:
  - AUDIO_RX: decode + play (supports old firmware without senderId)
  - STATUS_UPDATE: channel, RSSI, SNR
  - RECV_MESSAGE: parses text + senderId, adds to messages, badge
  - PEER_SEEN: parses 28 bytes (ID, callsign, coords, RSSI, SNR, TX, battery)
  - GET_LOCATION: replies with GPS coordinates
  - SETTINGS_RESP: logs the JSON
  - PIN_RESULT: authorization or disconnect
  - FILE_PROGRESS/FILE_RECV/FILE_DATA: receiving files chunk by chunk
  - INCOMING_CALL: creates an IncomingCall → fullScreenCover
  - CALL_STATUS: ends the call
- **PTT**: pttDown/pttUp — BLE + AudioEngine
- **VOX**: setTxMode — switch PTT↔VOX, start/stop monitoring
- **Calls**: callAll, callPrivate, callEmergency, acceptCall, rejectCall + history (max 20)
- **Messages**: sendTextMessage — BLE + add to AppState
- **Peers**: PEER_SEEN parsing + cleanup timer every 60 s
- **Files**: handleFileRecv + handleFileData — buffering incoming files
- **Settings**: setCallSign, applySettings

### Stage 12 — IncomingCallView.swift
- Full-screen overlay (fullScreenCover)
- Colors by type: ALL=blue, PRIVATE=green, GROUP=amber, EMERGENCY=red
- Pulsing circle with an icon by type
- RSSI, 30 s countdown, auto-reject
- Vibration: pattern by type (SOS=7, PRIVATE=3, GROUP=2, ALL=1)
- Accept / Reject buttons

### MeshTRXApp.swift — updated
- MeshTRXController initialized as a @StateObject
- environmentObject for the controller
- fullScreenCover for IncomingCallView bound to appState.incomingCall

### Build
- `xcodebuild build` — **SUCCESS** (22 Swift + 24 C files)

---

## 2026-03-26 — Wiring the UI to the controller

All screens are connected to MeshTRXController via `@EnvironmentObject`:

- **VoiceView**: PTT gesture → pttDown/pttUp, VOX toggle → setTxMode, speaker → routeToSpeaker/Earpiece, call buttons → callAll/callEmergency, redial → callPrivate/callAll
- **MessagesView**: send → sendTextMessage, unread badge reset on open
- **SettingsView**: connect/disconnect/forget, apply settings → JSON → BLE, channel change, callsign, audio/VOX settings → engine/voxEngine
- **FilesView**: send photo → sendFile(photo), send file → sendFile(binary), all through the controller
- **MeshTRXController.sendFile**: FILE_START header + Timer-based chunk sending (100 ms between chunks), real-time progress

### Build
- `xcodebuild build` — **SUCCESS** (22 Swift + 24 C files)
- Fixed Swift 5.7 concurrency errors: Timer instead of DispatchQueue.global for file transfer

### Status so far
The app is functionally complete — all screens are implemented and connected to BLE/Audio/State.

### Next step
- Testing on a real iPhone + Heltec V3
- Stage 13: background operation (BLE/Audio background are already in Info.plist, state restoration in BLEManager)
- Stage 14: localization (ru/en)
- Stages 15-16: testing, polish, release

---

## 2026-10-13 — "Accepted by node" and two message protocol bugs

Written on Linux: there is no Xcode here, so the changed files were only checked
for syntax (`swiftc -parse` in Docker), and packet building and reply parsing
with a separate Swift program. Later built and tested on the Mac over SSH — see below.

- **The recipient address was not sent.** `BLEPacket.sendMessage` sent
  `[0x07, seq, text]`, but the firmware expects `[0x07, seq, dest0, dest1, text]`.
  The first two bytes of the text became the address: the message went to a random
  address and without its beginning. Now the address is sent, `0000` — to all.
- **The tail of an incoming message was read wrong.** After the sender come the
  encryption flag, the "addressed to us" flag and (4.4.32) the age in seconds. Previously these
  bytes were taken for the channel and address — the "unencrypted" mark and the notification
  sound came out at random.
- **Delivery confirmations were not handled at all** — they were only written to
  the log, and the status stayed ⏳. Now the message stores its `seq`, and the confirmation
  sets ✓ or "✓ accepted by node" (third byte of the ACK, firmware 4.4.32). Addressed messages
  are retried after 3, 5 and 8 s, as in Android; with no reply — "sent".
- Messages that sat on the radio without a phone get their receive time.

### Testing on the iPhone and three more findings — release 1.0.1

The build now runs remotely: Linux machine → SSH to the Mac → `~/bin/meshtrx-ios.sh
<directory> build|install|ipa`. The signing key is locked over SSH, so the script
unlocks the keychain in the same session (the password comes via stdin); for
`codesign` without a confirmation window, `set-key-partition-list` is set.

On a live iPhone 11 with the radio, three more bugs were found:
- **There was no recipient picker.** The "@" button set `showDestPicker`,
  which opened nothing — a private message could not be sent at all.
  Added a `confirmationDialog`: "All", the radios that can be heard and those who have written.
- **The peer list was empty.** The radio asks its neighbors to respond at the moment
  of connection, but the replies arrive before the iPhone is ready to receive them. Now
  the app asks again after connecting (`SCAN_PEERS`), like Android.
- **The connection dropped after 45–60 s.** The keepalive used `readRSSI()` — that's an exchange
  at the radio level, it never reaches the firmware, and the radio closed the connection without a
  PIN as abandoned. Now it requests settings every 15 s.

Verified in the radio log: "Hello" from the iPhone arrived at 7E88 with address 887E and
in full, the radio put it in the buffer and replied "accepted by node"; the iPhone screen
showed the yellow "✓ accepted by node" mark.

---

## 2026-10-13 — Aligning with Android by comparing screens

A comparison of the iOS and Android screens by code (by an agent, then selectively by hand) found
that the iOS version barely worked as a radio. Fixed in order:

**Broken**
1. Voice: packet of 4 frames = 32 bytes, as in the firmware (was 8 and 64 — the radio took
   half); receiving 36 bytes (68 were expected — all received voice was thrown away);
   playback — a separate engine (it lived in the microphone engine and didn't
   play without PTT). 10 s limit with a countdown, "receiving: call sign", end-of-transmission sound.
2. Incoming call: parsing of 24 bytes per `call_manager.cpp`, "mine only" filter,
   OK and 10 s as in Android (was an auto-reject after 30 s), closing on CALL_STATUS ≥3.
3. Files v2 (0x30/0x31/0x32), result from the radio, addressed only, voice messages 0x04 —
   to the chat, addressed PTT 0x05 — straight to the speaker.
4. KEY_STATE and SCAN_RESULT in the firmware format; key and version requests.
5. The repeater can be turned on/off; language hidden until translated.
6–7. Storage: settings in UserDefaults, data as JSON in Application Support;
   audio and VOX apply immediately; the call sign is checked against SETTINGS_RESP.
8. Connection: endless attempts, Bluetooth off, name on auto-connect,
   "New device" resets the PIN and scans, the PIN dialog can't be swiped away.
9–13. SOS removed, private call redial with the full id, updates via latest.json
   (it now has `ios`), unread counter, map (delegate for lines,
   center once, "Me"/"All"), GPS from launch.

**Missing**: "@" and addressed voice transmission, network summary from the beacon flag,
recent calls up to 20 with ✗, voice messages in the chat play back, delivery marks as
in Android, retry on ✗, clear dialog, file details (Retry/Share/
Delete), battery in the header, notifications "— to you personally / to the common chat" and jumping to
the chat, confirmations in settings, encryption line, radar (auto-zoom, ☾/☀).

Builds on the Mac over SSH; tested in the simulator. Voice and calls on a live iPhone
have not been tested yet — the phone was locked.
