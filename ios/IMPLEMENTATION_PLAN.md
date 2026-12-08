# MeshTRX iOS — Implementation Plan

> Port of the MeshTRX Android app to iOS (Swift/SwiftUI).
> Full feature parity with Android version 4.2.0.
> Bundle ID: `com.meshtrx.app`

---

## Technology stack

| Component | Technology |
|-----------|------------|
| UI | SwiftUI (iOS 16+) |
| BLE | CoreBluetooth |
| Audio | AVFoundation + AudioToolbox (Audio Unit) |
| Codec2 | C library via a Swift bridging header |
| Map | MapKit |
| Geolocation | CoreLocation |
| Compass | CoreMotion / CoreLocation heading |
| Storage | SwiftData / UserDefaults |
| Architecture | MVVM + Combine / async-await |
| Minimum iOS | 16.0 |
| Language | Swift 5.9+ |

---

## Stage 0 — Project setup (1-2 days)

- [x] Create the Xcode project (SwiftUI App)
- [x] Set up the folder structure:
  ```
  ios/MeshTRX/
  ├── MeshTRX.xcodeproj
  ├── MeshTRX/
  │   ├── App/
  │   │   └── MeshTRXApp.swift
  │   ├── Views/
  │   │   ├── SplashView.swift
  │   │   ├── MainTabView.swift
  │   │   ├── Voice/
  │   │   ├── Messages/
  │   │   ├── Files/
  │   │   ├── Map/
  │   │   └── Settings/
  │   ├── ViewModels/
  │   ├── Models/
  │   ├── Services/
  │   │   ├── BLEManager.swift
  │   │   ├── AudioEngine.swift
  │   │   ├── VoxEngine.swift
  │   │   └── LocationManager.swift
  │   ├── Codec2/
  │   │   ├── codec2/ (C sources)
  │   │   ├── Codec2Wrapper.swift
  │   │   └── MeshTRX-Bridging-Header.h
  │   ├── Utils/
  │   └── Resources/
  │       ├── Assets.xcassets
  │       └── Localizable.xcstrings
  ├── Info.plist
  └── MeshTRX.entitlements
  ```
- [x] Add Capabilities: Background Modes (BLE, Audio), localization (ru, en)
- [x] Configure Info.plist: NSBluetoothAlwaysUsageDescription, NSMicrophoneUsageDescription, NSLocationWhenInUseUsageDescription

---

## Stage 1 — Data models and state (1-2 days)

A direct port of the Android models to Swift.

- [x] **Models.swift** — enums and structs:
  ```swift
  enum BleState: String { case disconnected, scanning, connecting, connected }
  enum TxMode { case ptt, vox }
  enum ListenMode { case all, privateOnly }
  enum CallType { case all, private_, group, emergency }
  enum MessageStatus { case sending, sent, delivered, failed }
  enum FileStatus { case pending, transferring, done, failed }

  struct ChatMessage: Identifiable { ... }
  struct Peer: Identifiable { ... }
  struct FileTransfer: Identifiable { ... }
  struct IncomingCall { ... }
  struct RecentCall: Identifiable { ... }
  ```

- [x] **AppState.swift** — ObservableObject (the counterpart of ServiceState):
  ```swift
  @MainActor
  class AppState: ObservableObject {
      @Published var bleState: BleState = .disconnected
      @Published var rssi: Int = 0
      @Published var snr: Int = 0
      @Published var channel: Int = 0
      @Published var isPttActive: Bool = false
      @Published var txMode: TxMode = .ptt
      @Published var messages: [ChatMessage] = []
      @Published var peers: [Peer] = []
      @Published var fileTransfers: [FileTransfer] = []
      @Published var myLat: Double? = nil
      @Published var myLon: Double? = nil
      // ...
  }
  ```

---

## Stage 2 — BLE manager (3-4 days)

The key component — a full port of the BLE protocol.

- [x] **BLEManager.swift** — CoreBluetooth implementation:
  - CBCentralManager delegate (scan, connect, disconnect)
  - Filter by the name `MeshTRX-`
  - Nordic UART Service UUID: `6E400001-B5A3-F393-E0A9-E50E24DCCA9E`
  - RX characteristic: `6E400002-...` (write)
  - TX characteristic: `6E400003-...` (notify)
  - Subscribe to notifications
  - MTU negotiation

- [x] **Command protocol** — parsing and building packets:
  | Cmd | Constant | Description |
  |-----|-----------|----------|
  | 0x01 | AUDIO_TX | Send audio (64 bytes of Codec2) |
  | 0x02 | AUDIO_RX | Receive audio |
  | 0x03 | PTT_START | Transmission start |
  | 0x04 | PTT_END | Transmission end |
  | 0x05 | SET_CHANNEL | Set channel |
  | 0x06 | STATUS_UPDATE | Status (channel, RSSI, SNR) |
  | 0x07 | SEND_MESSAGE | Send text |
  | 0x08 | RECV_MESSAGE | Receive text |
  | 0x09 | MESSAGE_ACK | Acknowledgement |
  | 0x0A-0x0C | SETTINGS | Get/Set/Response JSON |
  | 0x0D | FILE_START | File start |
  | 0x0E | FILE_CHUNK | File chunk (120 bytes) |
  | 0x0F | FILE_RECV | Receive file |
  | 0x10 | FILE_PROGRESS | Transfer progress |
  | 0x11 | SET_TX_MODE | PTT/VOX |
  | 0x14-0x16 | LOCATION | GPS data, beacon |
  | 0x17 | PEER_SEEN | Peer discovery (28 bytes) |
  | 0x18-0x20 | CALL_* | Calls and statuses |
  | 0x25-0x26 | PIN_* | PIN check |
  | 0x27 | FILE_DATA | File data |
  | 0x28 | SET_REPEATER | Repeater config |

- [x] Auto-reconnect with backoff (3 s, 5 s, 7 s, 10 s)
- [x] Remember the last device (UserDefaults)
- [x] Background BLE (state restoration, CBCentralManagerOptionRestoreIdentifierKey)

---

## Stage 3 — Codec2 integration (2-3 days)

- [x] Copy the Codec2 C sources from `android/MeshTRX/app/src/main/jni/codec2/`
- [x] Create the bridging header:
  ```c
  // MeshTRX-Bridging-Header.h
  #include "codec2.h"
  ```
- [x] **Codec2Wrapper.swift** — Swift wrapper:
  ```swift
  class Codec2Wrapper {
      private var codec: OpaquePointer?

      init(mode: Int32 = CODEC2_MODE_3200) {
          codec = codec2_create(mode)
      }

      func encode(pcm: [Int16]) -> Data          // 160 samples → 8 bytes
      func decode(encoded: Data) -> [Int16]       // 8 bytes → 160 samples
      func encodePacket(pcm: [Int16]) -> Data     // 1280 samples → 64 bytes
      func decodePacket(encoded: Data) -> [Int16]  // 64 bytes → 1280 samples

      deinit { codec2_destroy(codec) }
  }
  ```
- [x] Add the .c files to the Xcode target, set compile flags (`-DCODEC2_MODE_EN_DEFAULT=0`)

---

## Stage 4 — Audio engine (3-4 days)

- [x] **AudioEngine.swift** — AVAudioEngine-based:
  - Recording: 8 kHz, mono, Int16
  - Playback: 8 kHz, mono
  - Audio Session category: `.playAndRecord`, mode: `.voiceChat`
  - Routing: speaker / earpiece
  - Interruptions (phone calls, other apps)

- [x] **Recording (TX):**
  - Install tap on the input node
  - Convert sampleRate → 8 kHz (AVAudioConverter)
  - Buffer 1280 samples (8 frames × 160)
  - Codec2 encode → 64 bytes → BLE send
  - RMS monitoring for the VU meter and VOX

- [x] **Playback (RX):**
  - Codec2 decode → PCM
  - Volume boost (0.5x – 3.0x)
  - Roger beep (1200 + 1600 Hz, 80 ms)
  - Packet queue for smooth playback

- [x] **VoxEngine.swift** — state machine:
  ```
  IDLE → ATTACK → ACTIVE → HANGTIME → IDLE
  ```
  - RMS threshold (configurable)
  - Attack time: 50 ms
  - Hangtime: 800 ms (configurable)

- [x] Background audio (UIBackgroundModes: audio)

---

## Stage 5 — UI: Splash + Tab navigation (1 day)

- [x] **SplashView.swift:**
  - Logo with a fade-in animation
  - 2 seconds → go to MainTabView

- [x] **MainTabView.swift:**
  - TabView with 5 tabs: Voice, Messages, Files, Map, Settings
  - Icons: mic.fill, message.fill, doc.fill, map.fill, gear
  - Badge on Messages (unread)
  - Request permissions on first launch

---

## Stage 6 — Voice screen (3-4 days)

- [x] **VoiceView.swift:**
  - PTT button (large, central)
  - States: IDLE (gray), TX (red), RX (green), VOX_IDLE (blue), VOX_TX (red)
  - Ring animation during TX (based on the RMS level)
  - PTT / VOX toggle
  - Listen Mode: ALL / PRIVATE ONLY
  - Call buttons: all, private (choose a peer), emergency
  - List of recent calls

- [x] **PttButtonView.swift** — Canvas (SwiftUI Shape/Canvas):
  - Animated expanding rings
  - Pulsing center
  - Long press gesture for PTT
  - Haptic feedback (UIImpactFeedbackGenerator)

- [x] **IncomingCallView.swift:**
  - Full-screen overlay (.fullScreenCover)
  - Colors by type: ALL=blue, PRIVATE=green, GROUP=amber, EMERGENCY=red
  - Accept / Reject buttons
  - 30 s auto-reject
  - Vibration (AudioServicesPlaySystemSound, pattern by call type)
  - Pulsing circle with an icon

---

## Stage 7 — Messages screen (2-3 days)

- [x] **MessagesView.swift:**
  - Input field limited to 84 bytes of UTF-8
  - Remaining-bytes counter
  - Recipient picker: All / a specific peer
  - Filter by sender/recipient

- [x] **MessageBubbleView.swift:**
  - Outgoing: right, blue
  - Incoming: left, gray
  - Metadata: time, RSSI, sender name
  - Status: sending → sent → delivered / error

- [x] Auto-scroll to the latest message
- [ ] Persistence: SwiftData or JSON in Documents/

---

## Stage 8 — Files screen (3-4 days)

- [x] **FilesView.swift:**
  - PhotosPicker for choosing images
  - DocumentPicker (fileImporter) for files
  - Preview before sending
  - Recipient picker

- [x] **ImageProcessor.swift:**
  - Resize to 320×426 (aspect fit)
  - JPEG compression 70%
  - EXIF orientation correction (UIGraphicsContext)
  - 100 KB limit

- [x] **Transfer list (FileTransferRow):**
  - ProgressView for active ones
  - Statuses: pending, transferring, done, error

- [ ] 120-byte chunks with a 100 ms delay
- [ ] Storage in Documents/transfers/

---

## Stage 9 — Map screen (3-4 days)

- [x] **MapContentView** — MKMapView via UIViewRepresentable:
  - Peer markers with callsign, distance, RSSI
  - Lines from me to the peers (MKPolyline)
  - showsUserLocation for my own position

- [x] **RadarView.swift** — Canvas (SwiftUI):
  - Concentric distance rings (4 rings)
  - Rotation by compass (heading)
  - Peer dots colored by age (<5 min green, <10 yellow, >10 red)
  - 10 zoom levels (0.1 – 100 km)
  - Cardinal points (N/E/S/W)
  - +/− buttons for zoom
  - Pulsing center (own position)

- [x] **Tabs:** Map / Radar (custom buttons)

- [x] **LocationManager.swift:**
  - CLLocationManager delegate
  - requestWhenInUseAuthorization
  - desiredAccuracy: kCLLocationAccuracyBest
  - distanceFilter: 5 m
  - Heading updates for the radar

---

## Stage 10 — Settings screen (2 days)

- [x] **SettingsView.swift** — Form/List:
  - Connection: Connect / Disconnect / Forget Device
  - Callsign: TextField, sent to the device
  - Channel: Picker 0-22 (863.15 – 869.75 MHz, 300 kHz step)
  - TX Power: Slider (depends on the device)
  - Duty Cycle: Toggle (EU868)
  - Beacon interval: Picker
  - Peer timeout: Picker (15 min – 24 h)
  - RX Volume: Slider (50% – 300%)
  - PTT RMS threshold: Slider (0 = off)
  - VOX: Threshold + Hangtime sliders
  - Repeater: SSID, password, IP, on/off
  - About: version, build

- [ ] Save to UserDefaults
- [ ] Sync settings with the device over BLE (CMD 0x0A-0x0C)

---

## Stage 11 — Peer discovery and management (2 days)

- [x] Parse PEER_SEEN packets (28 bytes):
  - Device ID (4 bytes)
  - Callsign (9 bytes)
  - RSSI, SNR, TX Power
  - Battery %
  - GPS coordinates (lat_e7, lon_e7)

- [x] Timer for cleaning up stale peers (every 60 s)
- [x] Configurable timeout (15 min – 24 h)
- [ ] Peer list persistence

---

## Stage 12 — Calls (2-3 days)

- [x] Call types: ALL, PRIVATE, GROUP, EMERGENCY
- [x] Outgoing call → CMD 0x18-0x1B
- [x] Incoming call → CMD 0x1F → IncomingCallView
- [x] Accept / Reject / Cancel → CMD 0x1C-0x1E
- [ ] CallKit integration (optional, for the native call UI)
- [x] Call history (max 20)
- [x] Vibration by call type:
  - EMERGENCY: 7 pulses
  - PRIVATE: 3 pulses
  - GROUP: 2 pulses
  - ALL: 1 short

---

## Stage 13 — Background operation (2-3 days)

iOS has strict limits on background work. Critical points:

- [ ] **BLE Background Mode:**
  - `UIBackgroundModes: bluetooth-central`
  - State preservation/restoration (CBCentralManagerOptionRestoreIdentifierKey)
  - Scan by UUID in the background (not by name!)
  - Limited MTU in the background

- [ ] **Audio Background Mode:**
  - `UIBackgroundModes: audio`
  - AVAudioSession active in the background
  - Handling interruptions (phone calls, Siri)

- [ ] **Local Notifications:**
  - Incoming messages in the background → UNUserNotificationCenter
  - Incoming calls → Critical alert or VoIP push (if a server exists)
  - Incoming files → notification with progress

- [ ] **Bluetooth background receive:**
  - All BLE callbacks arrive in the background
  - Buffer data while in the suspended state

---

## Stage 14 — Localization (1 day)

- [ ] Localizable.xcstrings (Xcode 15 String Catalogs):
  - Russian (primary)
  - English
- [ ] All strings via `String(localized:)`
- [ ] Locale-aware date/number formats

---

## Stage 15 — Testing and debugging (3-5 days)

- [ ] Unit tests: Codec2Wrapper, BLE packet parsing, models
- [ ] UI tests: navigation, main flows
- [ ] Testing with a real Heltec V3:
  - Connect / reconnect
  - PTT voice (quality, latency)
  - VOX (trigger, release)
  - Messages (send/receive, Cyrillic)
  - Files (photo, text)
  - Map and radar (GPS, compass)
  - Calls of all types
  - Background operation (BLE + audio)
  - Multiple peers
- [ ] Edge case testing:
  - Losing the BLE link during a transfer
  - Large files (100 KB)
  - Rapid PTT toggling
  - Simultaneous reception from several peers

---

## Stage 16 — Polish and release (2-3 days)

- [ ] App icon (Assets.xcassets)
- [ ] Launch Screen
- [ ] Dark/Light theme (automatic)
- [ ] Haptic feedback on key actions
- [ ] Power optimization
- [ ] TestFlight → beta testing
- [ ] App Store Review Guidelines — check:
  - Bluetooth usage description
  - Microphone usage description
  - Location usage description
  - Background modes justification

---

## Differences from the Android implementation

| Aspect | Android | iOS |
|--------|---------|-----|
| BLE API | BluetoothGatt | CoreBluetooth |
| Codec2 | JNI (C → Java) | Bridging Header (C → Swift) |
| Audio | AudioRecord/AudioTrack | AVAudioEngine |
| Map | OSMDroid | MapKit |
| Background | Foreground Service | Background Modes (limited) |
| Call notifications | Fullscreen Activity | Local Notification + fullScreenCover |
| Storage | SharedPreferences | UserDefaults + SwiftData |
| Localization | strings.xml | Localizable.xcstrings |
| Navigation | Fragments + BottomNav | TabView (SwiftUI) |
| Custom Canvas | Android Canvas | SwiftUI Canvas / Shape |

---

## Effort estimate

| Stage | Days |
|------|------|
| 0 — Setup | 1-2 |
| 1 — Models | 1-2 |
| 2 — BLE | 3-4 |
| 3 — Codec2 | 2-3 |
| 4 — Audio | 3-4 |
| 5 — Splash + Tab | 1 |
| 6 — Voice | 3-4 |
| 7 — Messages | 2-3 |
| 8 — Files | 3-4 |
| 9 — Map | 3-4 |
| 10 — Settings | 2 |
| 11 — Peers | 2 |
| 12 — Calls | 2-3 |
| 13 — Background operation | 2-3 |
| 14 — Localization | 1 |
| 15 — Testing | 3-5 |
| 16 — Release | 2-3 |
| **Total** | **~35-50 days** |

---

## Implementation order (recommended)

```
Stage 0 → 1 → 2 → 3 → 4 → 5 → 6 → 10 → 7 → 8 → 9 → 11 → 12 → 13 → 14 → 15 → 16
          │       │       │
          └───────┴───────┘
          Can be done in parallel:
          BLE + Codec2 + Audio
```

Critical path: **BLE → Codec2 → Audio → Voice UI** — this is the core of the app, without which nothing else can be tested on a real device.
