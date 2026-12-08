# MeshTRX — Full Project Specification
> Goal: implement the whole project from scratch using this document.
> Project: **MeshTRX** — a decentralized voice mesh network over LoRa + BLE.
> Domain: **meshtrx.com** (registered)
> Android package: **com.meshtrx.app**
> BLE device name: **MeshTRX-XXXX**
> GitHub: **github.com/StanislavButkovsky/meshtrx**

---

## 1. Project overview

A two-way voice and data communication system based on LoRa radio.  
Two Heltec WiFi LoRa 32 V3 devices (ESP32-S3 + SX1262) communicate over LoRa at distances of 5+ km.  
Each device connects to an Android smartphone over Bluetooth BLE.  

Features: PTT voice (Codec2 3200 bps) · text messages · file and photo thumbnail transfer · 23 channels · power control 1–22 dBm · duty cycle settings via the app · repeater mode with WiFi monitoring.

### System diagram

```
[Phone A] <--BLE--> [Heltec V3 A] <--LoRa 868MHz--> [Heltec V3 B] <--BLE--> [Phone B]
```

---

## 2. Hardware

### Device: Heltec WiFi LoRa 32 V3
- MCU: ESP32-S3FN8 (WiFi + Bluetooth 5.0 BLE)
- LoRa: Semtech SX1262
- Display: OLED 0.96" (128×64, I2C)
- USB: CP2102 USB-UART (for flashing and debugging)
- LoRa frequencies: 863–870 MHz (EU band)
- Power: USB-C or a LiPo battery

### Pins (from the official HTIT-WB32LA(F)_V3 schematic)
```
LoRa SX1262:
  SCK   = GPIO9
  MISO  = GPIO11
  MOSI  = GPIO10
  NSS   = GPIO8   (CS)
  RST   = GPIO12
  DIO1  = GPIO14
  BUSY  = GPIO13

OLED (I2C):
  SDA   = GPIO17
  SCL   = GPIO18
  RST   = GPIO21

Other:
  LED   = GPIO35
  USER BUTTON = GPIO0
  VBAT ADC    = GPIO1 (through a divider)
```

---

## 3. Project structure

```
meshtrx/
├── MESHTRX_SPEC.md      # this file
├── firmware/                       # ESP32 firmware
│   ├── platformio.ini
│   └── src/
│       ├── main.cpp
│       ├── ble_service.h / .cpp
│       ├── lora_radio.h / .cpp
│       ├── audio_codec.h / .cpp    # Codec2 wrapper
│       ├── oled_display.h / .cpp
│       └── packet.h                # packet format
├── android/                        # Android app
│   └── MeshTRX/
│       ├── build.gradle (project)
│       ├── app/
│       │   ├── build.gradle
│       │   └── src/main/
│       │       ├── AndroidManifest.xml
│       │       ├── java/com/meshtrx/app/
│       │       │   ├── SplashActivity.kt
│       │       │   ├── MainActivity.kt
│       │       │   ├── BleManager.kt
│       │       │   ├── AudioEngine.kt
│       │       │   ├── Codec2Wrapper.kt
│       │       │   ├── LocationHelper.kt
│       │       │   ├── model/
│       │       │   │   └── Models.kt
│       │       │   └── ui/
│       │       │       ├── VoiceFragment.kt
│       │       │       ├── MessagesFragment.kt
│       │       │       ├── FilesFragment.kt
│       │       │       ├── MapFragment.kt
│       │       │       ├── SettingsFragment.kt
│       │       │       ├── RadarView.kt
│       │       │       ├── PttButtonView.kt
│       │       │       └── CallPickerSheet.kt
│       │       ├── res/layout/
│       │       │   └── activity_main.xml
│       │       └── jni/             # Codec2 native library
│       │           ├── CMakeLists.txt
│       │           └── codec2_jni.cpp
├── web/                           # public website (Next.js)
│   └── src/
│       ├── app/                   # pages: /, /download, /flash, /docs, /about
│       ├── components/            # React components
│       └── lib/                   # constants, i18n, flash utilities
└── scripts/
    ├── install_deps.sh              # installs all dependencies
    ├── flash_firmware.sh            # flashes the firmware to the ESP32
    └── build_android.sh             # builds the APK
```

---

## 4. ESP32 firmware (PlatformIO + Arduino framework)

### 4.1 platformio.ini
```ini
[env:heltec_wifi_lora_32_V3]
platform = espressif32
board = heltec_wifi_lora_32_V3
framework = arduino
monitor_speed = 115200
upload_speed = 921600

lib_deps =
  jgromes/RadioLib @ ^6.4.0
  h2zero/NimBLE-Arduino @ ^1.4.0
  olikraus/U8g2 @ ^2.35.0

build_flags =
  -DARDUINO_USB_MODE=1
  -DARDUINO_USB_CDC_ON_BOOT=1
```

### 4.2 LoRa packet format (packet.h)
```cpp
// Maximum LoRa packet size at SF7 BW250: 222 bytes (same as BW500)
// Two packet types:

// --- Audio packet (39 bytes) ---
#pragma pack(push, 1)
struct LoRaAudioPacket {
  uint8_t  type;        // byte 0: 0xA0 = audio
  uint8_t  channel;     // byte 1: channel number (0–22)
  uint8_t  seq;         // byte 2: sequence number
  uint8_t  flags;       // byte 3: bit0=PTT_START, bit1=PTT_END, bit2=ROGER_BEEP, bit3=VOX
  uint8_t  ttl;         // byte 4: Time-To-Live (default 2; repeater -1; at 0 — do not relay)
  uint8_t  sender[2];   // bytes 5-6: last 2 bytes of the MAC (identifier)
  uint8_t  payload[32]; // bytes 7–38: Codec2 3200 bps (4 frames × 8 bytes)
};
#pragma pack(pop)
// Total LoRaAudioPacket: 7 (header) + 32 (payload) = 39 bytes
// Four frames, not eight: a smaller packet makes a loss less audible. Eighty
// milliseconds of speech instead of a hundred and sixty, and the gap on loss is half as long.

// --- Text packet (max 91 bytes) ---
#pragma pack(push, 1)
struct LoRaTextPacket {
  uint8_t  type;        // byte 0: 0xB0 = text
  uint8_t  channel;     // byte 1: channel number (0–22)
  uint8_t  seq;         // byte 2: sequence number (for ACK)
  uint8_t  ttl;         // byte 3: Time-To-Live
  uint8_t  sender[2];   // bytes 4-5: last 2 bytes of the MAC
  uint8_t  text[85];    // bytes 6–90: UTF-8 text, null-terminated
};
#pragma pack(pop)

// --- File packet — transfer header (session start) ---
#pragma pack(push, 1)
struct LoRaFileHeader {
  uint8_t  type;         // byte 0: 0xC0 = FILE_START
  uint8_t  channel;      // byte 1: channel
  uint8_t  session_id;   // byte 2: session ID
  uint8_t  ttl;          // byte 3: Time-To-Live
  uint8_t  sender[2];    // bytes 4-5: MAC
  uint8_t  file_type;    // byte 6: 0x01=photo, 0x02=text, 0x03=binary
  uint16_t total_chunks; // bytes 7-8: total number of chunks
  uint32_t total_size;   // bytes 9-12: full size in bytes
  uint8_t  name[20];     // bytes 13-32: file name, null-terminated
};
#pragma pack(pop)

// --- File packet — data chunk ---
#pragma pack(push, 1)
struct LoRaFileChunk {
  uint8_t  type;         // byte 0: 0xC1 = FILE_CHUNK
  uint8_t  channel;      // byte 1: channel
  uint8_t  session_id;   // byte 2: session ID
  uint8_t  ttl;          // byte 3: Time-To-Live
  uint16_t chunk_index;  // bytes 4-5: chunk number (0-based)
  uint8_t  data[200];    // bytes 6-205: chunk data
};
#pragma pack(pop)

// --- File packet — ACK / NACK (not relayed, TTL=0 always) ---
#pragma pack(push, 1)
struct LoRaFileAck {
  uint8_t  type;         // byte 0: 0xC2 = FILE_ACK
  uint8_t  session_id;   // byte 1: session ID
  uint8_t  status;       // byte 2: 0x00=OK, 0x01=NACK
  uint16_t chunk_index;  // bytes 3-4: chunk number
};
#pragma pack(pop)

// --- File packet — end of transfer ---
#pragma pack(push, 1)
struct LoRaFileEnd {
  uint8_t  type;         // byte 0: 0xC3 = FILE_END
  uint8_t  session_id;   // byte 1: session ID
  uint8_t  ttl;          // byte 2: Time-To-Live
  uint16_t crc16;        // bytes 3-4: CRC16 of the whole file
};
#pragma pack(pop)

#define PKT_TYPE_AUDIO      0xA0
#define PKT_TYPE_TEXT       0xB0
#define PKT_TYPE_FILE_START 0xC0
#define PKT_TYPE_FILE_CHUNK 0xC1
#define PKT_TYPE_FILE_ACK   0xC2
#define PKT_TYPE_FILE_END   0xC3
#define PKT_TYPE_BEACON     0xD0
#define PKT_FLAG_PTT_START  0x01
#define PKT_FLAG_PTT_END    0x02
#define PKT_FLAG_ROGER_BEEP 0x04
#define PKT_FLAG_VOX        0x08

#define FILE_TYPE_PHOTO     0x01
#define FILE_TYPE_TEXT      0x02
#define FILE_TYPE_BINARY    0x03
#define CHUNK_SIZE          120

// TTL values:
#define TTL_DEFAULT         2    // a normal packet — passes through 2 repeaters
#define TTL_MAX             4    // maximum (a chain of 4 repeaters)
#define TTL_NO_RELAY        0    // do not relay (ACK, local commands)

// Repeater mode (stored in NVS):
// #define REPEATER_MODE  — if true, the device works as a Store&Forward repeater

// --- Beacon / presence ping (38 bytes) ---
// Sent periodically by all devices on the air
#pragma pack(push, 1)
struct LoRaBeaconPacket {
  uint8_t  type;          // byte 0:    0xD0 = BEACON
  uint8_t  channel;       // byte 1:    current channel (0–22)
  uint8_t  device_id[4];  // bytes 2-5: unique ID (last 4 bytes of the MAC)
  uint8_t  call_sign[9];  // bytes 6-14: call sign/name, null-terminated, max 8 characters
  int32_t  lat_e7;        // bytes 15-18: latitude × 1e7 (e.g. 59.4370000 → 594370000)
  int32_t  lon_e7;        // bytes 19-22: longitude × 1e7 (e.g. 24.7453600 → 247453600)
  int16_t  altitude_m;    // bytes 23-24: altitude in meters (or 0x7FFF if no GPS)
  uint8_t  tx_power;      // byte 25:   current TX power in dBm
  uint8_t  battery;       // byte 26:   battery level 0–100% (or 0xFF if USB)
  uint8_t  flags;         // byte 27:   bit0=GPS_VALID, bit1=VOX_ON, bit2=BUSY(transmitting)
  uint32_t uptime_sec;    // bytes 28-31: device uptime in seconds
  uint16_t beacon_seq;    // bytes 32-33: ping sequence number (for dedup)
  uint16_t crc16;         // bytes 34-35: packet CRC16
};
#pragma pack(pop)
// Total: 36 bytes — compact, transmitted in ~5 ms at SF7 BW250

#define BEACON_FLAG_GPS_VALID  0x01  // coordinates are current
#define BEACON_FLAG_VOX_ON     0x02  // VOX mode is active
#define BEACON_FLAG_BUSY       0x04  // the device is currently transmitting voice/a file
#define BEACON_FLAG_REPEATER   0x08  // the device works as a repeater

// Ping intervals (seconds):
#define BEACON_INTERVAL_1MIN   60
#define BEACON_INTERVAL_3MIN   180
#define BEACON_INTERVAL_5MIN   300   // default
#define BEACON_INTERVAL_15MIN  900
#define BEACON_INTERVAL_30MIN  1800
#define BEACON_INTERVAL_1HOUR  3600
#define BEACON_INTERVAL_NEVER  0     // disabled

// ═══════════════════════════════════════════════════════════
// --- Call System ---
// ═══════════════════════════════════════════════════════════

// --- ALL CALL — a call to everyone on the channel (32 bytes) ---
#pragma pack(push, 1)
struct LoRaCallAll {
  uint8_t  type;          // byte 0: 0xE0 = CALL_ALL
  uint8_t  channel;       // byte 1: channel
  uint8_t  ttl;           // byte 2: TTL (default 2)
  uint8_t  sender[4];     // bytes 3-6: sender device_id
  uint8_t  call_sign[9];  // bytes 7-15: call sign, null-terminated
  int32_t  lat_e7;        // bytes 16-19: latitude × 1e7 (0 if no GPS)
  int32_t  lon_e7;        // bytes 20-23: longitude × 1e7 (0 if no GPS)
  uint8_t  message[8];    // bytes 24-31: short call message, null-terminated
};                        // Example message: "Respond!" or empty
#pragma pack(pop)

// --- PRIVATE CALL — a private call to a specific device (36 bytes) ---
#pragma pack(push, 1)
struct LoRaCallPrivate {
  uint8_t  type;          // byte 0: 0xE1 = CALL_PRIVATE
  uint8_t  channel;       // byte 1: channel
  uint8_t  ttl;           // byte 2: TTL
  uint8_t  sender[4];     // bytes 3-6: caller device_id
  uint8_t  target[4];     // bytes 7-10: recipient device_id
  uint8_t  call_sign[9];  // bytes 11-19: caller call sign
  uint8_t  call_seq;      // byte 20: call number (for ACCEPT/REJECT)
  int32_t  lat_e7;        // bytes 21-24: latitude × 1e7 (0 if no GPS)
  int32_t  lon_e7;        // bytes 25-28: longitude × 1e7 (0 if no GPS)
  uint8_t  message[7];    // bytes 29-35: short message, null-terminated
};
#pragma pack(pop)

// --- GROUP CALL — a call to a group (20 bytes + mask) ---
#pragma pack(push, 1)
struct LoRaCallGroup {
  uint8_t  type;          // byte 0: 0xE2 = CALL_GROUP
  uint8_t  channel;       // byte 1: channel
  uint8_t  ttl;           // byte 2: TTL
  uint8_t  sender[4];     // bytes 3-6: device_id
  uint16_t group_id;      // bytes 7-8: group ID (0xFFFF = ad-hoc)
  uint8_t  member_count;  // byte 9: number of members (1–8)
  uint8_t  members[4][4]; // bytes 10-41: device_id of each member (max 8 × 4 bytes)
  uint8_t  call_sign[9];  // bytes 42-50: caller call sign
  uint8_t  group_name[9]; // bytes 51-59: group name, null-terminated
};
#pragma pack(pop)

// --- EMERGENCY / SOS — an alarm call (30 bytes) ---
#pragma pack(push, 1)
struct LoRaCallEmergency {
  uint8_t  type;          // byte 0: 0xE3 = CALL_EMERGENCY
  uint8_t  channel;       // byte 1: channel (relayed to all channels!)
  uint8_t  ttl;           // byte 2: always TTL_MAX=4
  uint8_t  sender[4];     // bytes 3-6: device_id
  uint8_t  call_sign[9];  // bytes 7-15: call sign
  int32_t  lat_e7;        // bytes 16-19: coordinates (0 if no GPS)
  int32_t  lon_e7;        // bytes 20-23: coordinates
  uint8_t  sos_seq;       // byte 24: SOS number (for deduplicating repeats)
  uint8_t  flags;         // byte 25: bit0=GPS_VALID, bit1=REPEAT(auto-repeat)
  uint8_t  message[4];    // bytes 26-29: "SOS!" or a short text
};
#pragma pack(pop)

// --- Call responses (8 bytes) ---
#pragma pack(push, 1)
struct LoRaCallResponse {
  uint8_t  type;          // byte 0: 0xE4=ACCEPT, 0xE5=REJECT, 0xE6=CANCEL
  uint8_t  channel;       // byte 1: channel
  uint8_t  ttl;           // byte 2: TTL
  uint8_t  sender[4];     // bytes 3-6: responder device_id
  uint8_t  call_seq;      // byte 7: call number (matches call_seq from CALL_PRIVATE)
};
#pragma pack(pop)

#define PKT_TYPE_CALL_ALL       0xE0
#define PKT_TYPE_CALL_PRIVATE   0xE1
#define PKT_TYPE_CALL_GROUP     0xE2
#define PKT_TYPE_CALL_EMERGENCY 0xE3
#define PKT_TYPE_CALL_ACCEPT    0xE4
#define PKT_TYPE_CALL_REJECT    0xE5
#define PKT_TYPE_CALL_CANCEL    0xE6

#define CALL_TIMEOUT_SEC        30   // answer wait timeout
#define EMERGENCY_REPEAT_SEC    30   // SOS auto-repeat interval
#define MAX_GROUP_MEMBERS       8    // max group members
#define MAX_SAVED_GROUPS        8    // max saved groups in NVS

### 4.3 LoRa parameters (lora_radio.cpp)
```
Frequency:     863.150 MHz (channel 0)
Bandwidth:     250 kHz     (the best balance: 23 channels + 10.9 kbit/s speed)
SpreadFactor:  7            (SF7; Codec2 needs 1.2 kbit/s — a ×9 margin)
CodingRate:    7            (CR 4/7 — more redundancy for reliability)
SyncWord:      0x34         (private network, doesn't conflict with LoRaWAN 0x34/0x12)
Power:         14 dBm       (EU868 limit 25 mW; outside the EU up to 22 dBm is possible)
Preamble:      8 symbols
CRC:           on
Grid step:     300 kHz      (BW250 occupies ~300 kHz; channels don't overlap)

Configuration flags (lora_radio.h):
  #define ENFORCE_DUTY_CYCLE  false   // true = observe the EU868 1%; false = no limits
  #define TX_POWER_DBM        14      // dBm: 1–22 (SX1262 hardware range)
  #define DUTY_CYCLE_PERCENT  1       // applies only if ENFORCE_DUTY_CYCLE is true

  ENFORCE_DUTY_CYCLE explained:
    true  → RadioLib automatically pauses between TX (compliance with ETSI EN 300 220)
    false → transmission without time limits (for a private network / testing)
    The value is changed by BLE command 0x0A SET_SETTINGS from the phone (stored in NVS)

  TX_POWER_DBM explained:
    The SX1262 physically supports 1–22 dBm
    EU868 regulatory limit: 14 dBm (25 mW)
    For maximum range outside the EU: 22 dBm
    The value is changed by BLE command 0x0A SET_SETTINGS from the phone (stored in NVS)

Why BW=250 kHz:
  - BW500 → 11 channels, packet latency ~15 ms
  - BW250 → 23 channels, packet latency ~37 ms  ← chosen
  - A 22 ms difference is not noticeable by ear in PTT mode
  - Codec2 3200 bps fits with room to spare at BW250+SF7

CHANNELS — 23 channels, 300 kHz grid, range 863.15–869.85 MHz:

  Group A — main (863–866 MHz):
    CH  0:  863.150 MHz  ← default channel
    CH  1:  863.450 MHz
    CH  2:  863.750 MHz
    CH  3:  864.050 MHz
    CH  4:  864.350 MHz
    CH  5:  864.650 MHz
    CH  6:  864.950 MHz
    CH  7:  865.250 MHz
    CH  8:  865.550 MHz
    CH  9:  865.850 MHz

  Group B — extended (866–869 MHz):
    CH 10:  866.150 MHz
    CH 11:  866.450 MHz
    CH 12:  866.750 MHz
    CH 13:  867.050 MHz
    CH 14:  867.350 MHz
    CH 15:  867.650 MHz
    CH 16:  867.950 MHz
    CH 17:  868.250 MHz
    CH 18:  868.550 MHz
    CH 19:  868.850 MHz

  Group C — special (869 MHz, higher duty cycle):
    CH 20:  869.150 MHz
    CH 21:  869.450 MHz
    CH 22:  869.750 MHz

  Total: 23 channels × 300 kHz = 6.9 MHz (fits within 863–870 MHz)
  Duty cycle: 1% for all channels (EU868 ISM)

  Implementation in code:
    const float CHANNELS[23];
    // Formula: CHANNELS[i] = 863.150 + i * 0.300  (MHz)
    // Generate in a loop, don't hardcode each one

  REGION_FLAG in the firmware: #define REGION_EU868 (default)
  To change the region: change the CHANNELS[] array and NUM_CHANNELS in lora_radio.cpp
  US915 channels (903.9–905.3 MHz) — uncomment the US block in lora_radio.cpp
```

### 4.4 BLE service (ble_service.cpp)
```
Device name:    "MeshTRX-XXXX" (last 4 characters of the MAC)
Service UUID:   6E400001-B5A3-F393-E0A9-E50E24DCCA9E  (Nordic UART Service)
RX Char UUID:   6E400002-B5A3-F393-E0A9-E50E24DCCA9E  (Write, phone→ESP32)
TX Char UUID:   6E400003-B5A3-F393-E0A9-E50E24DCCA9E  (Notify, ESP32→phone)

MTU: request 128 bytes on connection

BLE packet protocol (on top of NUS):
  Byte 0: message type
    0x01 = AUDIO_DATA     (phone→ESP: send to LoRa)
    0x02 = AUDIO_DATA     (ESP→phone: received from LoRa)
           BLE audio packet: 36 bytes (cmd[1] + flags[1] + sender[2] + payload[32])
    0x03 = PTT_START      (phone→ESP: start transmitting)
    0x04 = PTT_END        (phone→ESP: stop transmitting)
    0x05 = SET_CHANNEL    (phone→ESP: byte 1 = channel number 0–22)
    0x06 = STATUS_UPDATE  (ESP→phone: byte 1=channel, bytes 2-3=RSSI int16, byte 4=SNR int8)
    0x07 = SEND_MESSAGE   (phone→ESP: byte 1=seq, bytes 2-N = UTF-8 text, max 80 bytes)
    0x08 = RECV_MESSAGE   (ESP→phone: byte 1=RSSI, bytes 2-N = UTF-8 text + "\x00" + sender_id[2]
                           + encrypted[1] + addressed to us[1] (4.4.31)
                           + age in seconds uint32 LE — only for messages that sat in the buffer (4.4.32))
    0x09 = MESSAGE_ACK    (ESP→phone: byte 1=seq of the acknowledged message,
                           byte 2 (4.4.32) = 0 delivered to the phone / 1 accepted by the node, waiting in the buffer)
    0x0A = SET_SETTINGS   (phone→ESP: JSON string with settings, see below)
    0x0B = GET_SETTINGS   (phone→ESP: request the current settings)
    0x0C = SETTINGS_RESP  (ESP→phone: JSON string with the current settings)
    0x0D = FILE_START     (phone→ESP: start of a file transfer, bytes = LoRaFileHeader)
    0x0E = FILE_CHUNK     (phone→ESP: file chunk, bytes = LoRaFileChunk.data + chunk_index)
    0x0F = FILE_RECV      (ESP→phone: file received from LoRa, byte 1=file_type, bytes 2-N=data or path)
    0x10 = FILE_PROGRESS  (ESP→phone: transfer progress, byte 1=session_id, bytes 2-3=chunks_done, bytes 4-5=chunks_total)
    0x11 = SET_TX_MODE    (phone→ESP: byte 1: 0x00=PTT, 0x01=VOX)
    0x12 = VOX_STATUS     (ESP→phone: byte 1: 0=idle, 1=attack, 2=active, 3=hangtime)
    0x13 = VOX_LEVEL      (phone→ESP: bytes 1-2: RMS uint16, every 40 ms in VOX mode)
    0x14 = GET_LOCATION   (ESP→phone: request the phone's current coordinates)
    0x15 = LOCATION_UPDATE(phone→ESP: bytes 1-4=lat_e7 int32, bytes 5-8=lon_e7 int32,
                           bytes 9-10=alt_m int16, byte 11=accuracy_m uint8)
    0x16 = BEACON_SENT    (ESP→phone: notification that our ping was sent, bytes 1-2=seq)
    0x17 = PEER_SEEN      (ESP→phone: a ping from another device was received)
           Format: bytes 1-4=device_id, bytes 5-13=call_sign[9],
                   bytes 14-17=lat_e7, bytes 18-21=lon_e7,
                   bytes 22-23=rssi int16, byte 24=snr int8,
                   byte 25=tx_power, byte 26=battery, byte 27=flags,
                   bytes 28-31=uptime_sec
    0x18 = CALL_ALL       (phone→ESP: send an all-call; bytes 1-8=message)
    0x19 = CALL_PRIVATE   (phone→ESP: bytes 1-4=target_id (full 4-byte deviceId), bytes 5-12=message)
    0x1A = CALL_GROUP     (phone→ESP: byte 1=group_index or 0xFF=ad-hoc,
                           if ad-hoc: byte 2=count, bytes 3..=device_ids)
    0x1B = CALL_EMERGENCY (phone→ESP: activate SOS; bytes 1-4=lat_e7, 5-8=lon_e7)
    0x1C = CALL_ACCEPT    (phone→ESP: accept an incoming call; byte 1=call_seq)
    0x1D = CALL_REJECT    (phone→ESP: reject a call; byte 1=call_seq)
    0x1E = CALL_CANCEL    (phone→ESP: cancel an outgoing call/SOS)
    0x1F = INCOMING_CALL  (ESP→phone: incoming call)
           Format: byte 1=call_type(0=ALL,1=PRIVATE,2=GROUP,3=EMERGENCY),
                   bytes 2-5=sender_id, bytes 6-14=call_sign,
                   bytes 15-22=coordinates (for SOS), byte 23=call_seq
    0x20 = CALL_STATUS    (ESP→phone: call status)
           Format: byte 1=status(0=CALLING,1=ACCEPTED,2=REJECTED,3=TIMEOUT,4=CANCELLED)
                   bytes 2-5=responder_id
    0x21 = GROUP_LIST     (phone→ESP: request the group list)
    0x22 = GROUP_LIST_RESP(ESP→phone: JSON with the list of saved groups)
    0x23 = GROUP_SAVE     (phone→ESP: save a group to NVS; JSON)
    0x24 = GROUP_DELETE   (phone→ESP: delete a group; byte 1=group_index)
    0x25 = PIN_CHECK      (phone→ESP: 4-byte PIN uint32 LE)
    0x26 = PIN_RESULT     (ESP→phone: byte 1: 0=FAIL, 1=OK)
    0x27 = FILE_DATA      (ESP→phone: data chunk of a received file)
    0x28 = SET_REPEATER   (phone→ESP: byte 1=enable, then ssid\0, pass\0, ip\0)
           The device saves the WiFi config to NVS and reboots
           In repeater mode: LoRa+BLE+WiFi, web monitor at http://IP
    0x29 = FILE_END       (phone→ESP: [session_id, ttl] → send LoRa FILE_END)
    // === File Transfer v2 — buffering on the ESP32 ===
    0x30 = FILE_UPLOAD_START  (phone→ESP: upload a file to RAM)
           Format: cmd(1) + file_type(1) + dest(2) + size(4) + name(20) = 28 bytes
    0x31 = FILE_UPLOAD_DATA   (phone→ESP: data chunk, cmd(1) + data(up to 120 bytes))
    0x32 = FILE_UPLOAD_STATUS (ESP→phone: status)
           Format: cmd(1) + status(1) + session_id(1) + reserved(1)
           status: 0=ACCEPTED, 1=BUSY, 2=SENDING, 3=DELIVERED, 4=FAILED, 5=NO_MEMORY
  Bytes 1–N: data

SET_SETTINGS JSON format:
  {
    "duty_cycle": false,       // ENFORCE_DUTY_CYCLE
    "tx_power": 14,            // dBm, 1–22
    "beacon_interval": 300,    // beacon interval in seconds (0=off)
    "callsign": "ALPHA"        // call sign (up to 8 ASCII characters)
  }
  The ESP32 saves it to NVS (Non-Volatile Storage) and applies it immediately

SETTINGS_RESP JSON format:
  {
    "duty_cycle": false,
    "tx_power": 14,
    "beacon_interval": 300,
    "callsign": "ALPHA"        // current call sign on the device
  }
  On connection, Android compares the phone's callsign with the device's.
  If they differ, it syncs it to the ESP32.

**IMPORTANT**: When formatting a deviceId from bytes into a hex string (Kotlin/Java),
  always use `data[N].toInt() and 0xFF` to avoid sign extension.
  Without it, bytes >= 0x80 produce "FFFFFFXX" instead of "XX"
```

### 4.5 main.cpp logic
```
Initialization:
  1. Serial (115200)
  2. OLED (U8g2, I2C on SDA=17, SCL=18, RST=21)
  3. SPI for LoRa (SCK=9, MISO=11, MOSI=10)
  4. RadioLib SX1262
  5. NimBLE server
  6. Show on the OLED: BLE name, channel, status

Main loop (two FreeRTOS tasks):

  Task 1 — loraTask (Core 0, priority 5):
    - RX mode by default (interrupt on DIO1)
    - On receiving a packet with type=0xA0 (audio):
        * Check channel == current channel
        * Extract the payload (48 bytes of Codec2)
        * Send it via BLE Notify to the phone (type 0x02)
        * Update RSSI/SNR
        * Update the OLED
    - On receiving a packet with type=0xB0 (text):
        * Check channel == current channel
        * Extract the text and sender_id
        * Send it via BLE Notify to the phone (type 0x08)
        * Show on the OLED: "MSG: [first 16 characters]" for 3 seconds
        * Send an ACK back over LoRa (a small 0xB0 packet with the ACK flag)
    - In TX mode (pttActive flag):
        * Take audio packets from txAudioQueue
        * Send them over LoRa
        * Return to RX
    - When there is text in txTextQueue:
        * Wait for TX to end (if audio is in progress)
        * Send the text packet
        * Return to RX

  Task 2 — bleTask (Core 1, priority 5):
    - Handle incoming BLE writes:
        0x01 AUDIO_DATA   → put into txAudioQueue
        0x03 PTT_START    → set pttActive=true, switch LoRa to TX
        0x04 PTT_END      → set pttActive=false, switch LoRa to RX
        0x05 SET_CHANNEL  → change the LoRa channel (0–22)
        0x07 SEND_MESSAGE → put the text into txTextQueue
        0x0A SET_SETTINGS → parse the JSON, apply duty_cycle/tx_power/region,
                            save to NVS via the Preferences library
        0x0B GET_SETTINGS → send 0x0C SETTINGS_RESP with the current JSON
                            (includes duty_cycle, tx_power, beacon_interval, callsign)
        0x0D FILE_START   → initialize a file receive session, store the metadata
        0x0E FILE_CHUNK   → add the chunk to txFileBuffer; once one LoRa packet's worth is collected → TX
    - Send STATUS_UPDATE (0x06) every 500 ms if the phone is connected

  Task 3 — fileTask (Core 0, priority 3, only during an active file transfer):
    - Take chunks from txFileBuffer
    - Send LoRaFileChunk over LoRa with a pause between packets
    - Wait for FILE_ACK (2 s timeout) — on NACK repeat the chunk (max 3 attempts)
    - On completion send LoRaFileEnd with CRC16
    - Send FILE_PROGRESS (0x10) to the phone every 5 chunks

  Task 4 — beaconTask (Core 1, priority 2):
    - Read BEACON_INTERVAL from NVS (default 300 s)
    - If BEACON_INTERVAL == 0 → the task sleeps, no pings are sent
    - On the timer:
        1. Request current coordinates from the phone (BLE command 0x14 GET_LOCATION)
        2. Wait for the 0x15 LOCATION_UPDATE reply for up to 2 s
        3. Build a LoRaBeaconPacket:
             device_id  ← last 4 bytes of the WiFi MAC
             call_sign  ← from NVS (settings)
             lat_e7, lon_e7 ← from the phone (or 0 if no reply)
             tx_power   ← current value
             battery    ← ADC GPIO1 / voltage divider (schematic: R13/R14)
             flags      ← GPS_VALID if coordinates were received, BUSY if TX is active
             uptime_sec ← esp_timer_get_time() / 1e6
             beacon_seq ← increment
             crc16      ← CRC16-CCITT of bytes 0..33
        4. Wait for TX to end (if audio/a file is in progress) — don't interrupt
        5. Send the LoRaBeaconPacket over LoRa
        6. Notify the phone: 0x16 BEACON_SENT
    - On receiving someone else's LoRaBeaconPacket (in loraTask):
        1. Extract device_id, call_sign, coordinates, RSSI, SNR
        2. Send command 0x17 PEER_SEEN to the phone (see the BLE protocol)
        3. On the OLED: "SEEN: [callsign] -85dBm" for 2 seconds

  On receiving file packets from LoRa (in loraTask):
    - 0xC0 FILE_START: create a session, allocate a buffer in PSRAM (if present) or heap
    - 0xC1 FILE_CHUNK: write the chunk into the buffer at chunk_index, send ACK
    - 0xC3 FILE_END:   check CRC16, if OK → send via BLE 0x0F FILE_RECV
                        on the OLED: "FILE: [name] [size]KB"

OLED screen — NORMAL MODE (update on every event):
  Line 1: "MeshTRX"
  Line 2: "CH:00 863.15MHz"
  Line 3: "RSSI:-85 PWR:14"
  Line 4: "BLE: connected"
  Line 5: ■■■□□  DC:OFF (level + duty cycle status)

OLED screen — REPEATER MODE (a completely different layout):
  Line 1: "** REPEATER **"       ← bold header, blinks on TX
  Line 2: "CH:00 863.15MHz"
  Line 3: "PWR:14  DC:OFF"
  Line 4: "RX:■■■□□ -85dBm"     ← RSSI of the last received packet
  Line 5: "FWD:1234 DROP:5"      ← counters: relayed / dropped (TTL=0 or duplicate)
```

### 4.10 Store & Forward repeater mode (repeater.h / repeater.cpp)
```
Activated by the REPEATER_MODE=true flag in NVS.
Toggled through the menu on the USER button (GPIO0) without a phone.
Works completely standalone — no BLE needed, no phone needed.
Power: USB 5V, consumption ~80 mA in standby.

─── Switching the mode with the USER button (GPIO0) ───────

  Holding the USER button > 3 seconds:
    → toggle REPEATER_MODE (false → true or true → false)
    → save to NVS
    → reboot the device (esp_restart())

  OLED when switching (1 s before the reboot):
    Normal → Repeater:  "REPEATER MODE ON"  "Restarting..."
    Repeater → Normal:  "NORMAL MODE"        "Restarting..."

─── Initialization in repeater mode ───────────

  1. Serial (115200) — for debugging
  2. OLED: show "** REPEATER **" + channel
  3. SPI + RadioLib SX1262 — set up RX
  4. Do NOT start NimBLE (BLE off to save power)
  5. Initialize the dedup cache (a ring buffer of 64 entries)
  6. Start repeaterTask

─── repeaterTask (Core 0, priority 5) ─────────────

  Main loop:
    1. Wait for a packet from LoRa RX (DIO1 interrupt)
    2. Check the CRC — on error → DROP, increment drop_count, continue
    3. Extract: type, channel, sender[2], seq, ttl
    4. Check channel == current channel → if not → DROP
    5. Check dedup:
         key = sender[0..1] + seq + type (4 bytes)
         look it up in the ring buffer dedupCache[64]
         if found → DROP (duplicate, already relayed)
         if not found → add to the cache (evicting the oldest)
    6. Check TTL:
         if ttl == 0 → DROP (hop limit reached)
         decrement ttl by 1
    7. Delay before TX: random 10–50 ms (uniform distribution)
       → protection against collisions if several repeaters are nearby
    8. Switch the SX1262 to TX
    9. Send the packet with the decremented TTL (overwrite the TTL byte)
    10. Switch the SX1262 back to RX
    11. Increment fwd_count
    12. Update OLED lines 4–5

  Handling beacon packets (0xD0):
    → relay like a normal packet (with TTL decrement)
    → additionally: update the repeater's internal peer list
       (for display on the OLED)
    → On OLED line 4: "SEEN:[callsign]" for 2 s

  What NOT to relay (DROP without counting):
    → 0xC2 FILE_ACK (TTL=0 by definition, local receipts)
    → packets with an unknown type

─── Dedup cache ───────────────────────────

  Structure:
    struct DedupEntry {
      uint8_t  sender[2];   // sender MAC
      uint8_t  seq;         // sequence number
      uint8_t  type;        // packet type
      uint32_t timestamp;   // millis() when added
    };
    DedupEntry dedupCache[64];  // ring buffer
    uint8_t dedupHead = 0;      // index of the next entry

  Entry lifetime: 30 seconds
    → ignore entries older than 30 s when searching
    → allows correctly relaying repeated sends after a pause

─── Repeater OLED — detailed layout ──────────

  128×64 display, 6×8 font, 8 lines × 21 characters

  Line 0 (y=0):  "** REPEATER **"       centered, inverted background
  Line 1 (y=8):  "CH:00  863.15MHz"
  Line 2 (y=16): "PWR:14dBm  DC:OFF"
  Line 3 (y=24): "────────────────────" horizontal divider
  Line 4 (y=32): "RX: -085dBm  SNR:+8"  ← last received packet
  Line 5 (y=40): "TTL:2→1  [packet type]" ← type: AUD/TXT/FIL/BCN
  Line 6 (y=48): "FWD:001234  DRP:005"   ← counters (reset on restart)
  Line 7 (y=56): "UP: 02d 14h 23m 05s"   ← uptime

  Animation on TX (line 0 blinks): alternate normal/inverted background
    every 200 ms while a packet is being transmitted (~37 ms) → visually blinks once

─── Repeater settings in NVS ──────────────────

  "repeater_mode"    : bool  (false by default)
  "repeater_channel" : int   (0–22, channel to relay on)
  "repeater_power"   : int   (1–22 dBm)
  "repeater_dc"      : bool  (duty cycle)
  "repeater_name"    : char[9] (repeater call sign for the beacon)

  Beacon in repeater mode:
    → the repeater ALSO sends its own ping (if beacon_interval > 0)
    → in the call_sign field: "RPT-XXXX" where XXXX is the last 4 characters of the MAC
    → coordinates: 0 (no phone), GPS_VALID=false
    → battery: read from the ADC (if there's a LiPo) or 0xFF (USB)
    → in the ping, flag bit 3 = REPEATER (add to BEACON_FLAG_*)

─── Statistics (reset with a 1 s button press) ────────

  uint32_t fwd_count    — packets relayed
  uint32_t drop_count   — dropped (CRC/TTL/duplicate/wrong channel)
  uint32_t audio_fwd    — of them audio packets
  uint32_t text_fwd     — text
  uint32_t file_fwd     — file chunks
  uint32_t beacon_fwd   — beacon packets
  int16_t  min_rssi     — minimum RSSI during the session
  int16_t  max_rssi     — maximum RSSI during the session

  USER button 1 s (in repeater mode):
    → reset the counters
    → OLED: "STATS CLEARED" for 1 s
```
```
VOX (Voice Operated eXchange) — automatically starts TX when the microphone
picks up a voice, and ends TX after a pause of silence.

Algorithm:
  1. Analyze the level of the incoming audio (RMS from AudioEngine)
  2. If RMS > VOX_THRESHOLD → activate TX (like PTT_START)
  3. If RMS < VOX_THRESHOLD continuously for VOX_HANGTIME ms → deactivate TX (PTT_END)
  4. After TX is deactivated — play the end-of-transmission tone (Roger Beep)

Parameters:
  VOX_THRESHOLD  : uint16_t, 0–32767, default 800  (adjustable in settings)
  VOX_HANGTIME   : uint32_t, ms,      default 800  (pause before TX ends)
  VOX_ATTACK     : uint32_t, ms,      default 50   (delay before TX starts)

Structure in the firmware:
  enum VoxState { VOX_IDLE, VOX_ATTACK, VOX_ACTIVE, VOX_HANGTIME };
  
  void voxProcess(uint16_t rms):
    VOX_IDLE:
      if rms > threshold → start the attack timer, go to VOX_ATTACK
    VOX_ATTACK:
      if the timer expired and rms > threshold → activate TX, go to VOX_ACTIVE
      if rms < threshold → reset, return to VOX_IDLE (protection against clicks)
    VOX_ACTIVE:
      if rms < threshold → start the hangtime timer, go to VOX_HANGTIME
    VOX_HANGTIME:
      if rms > threshold → return to VOX_ACTIVE (speech continues)
      if the timer expired → deactivate TX → play the Roger Beep → VOX_IDLE

TX control modes (mutually exclusive):
  MODE_PTT : manual control (a button in the app)
  MODE_VOX : automatic (VOX algorithm)
  Switched with BLE command 0x11 SET_TX_MODE

VOX on the ESP32:
  - RMS is computed on Core 0 in loraTask from the buffer of incoming audio from BLE
  - voxProcess() is called every 40 ms (one Codec2 frame)
  - When VOX activates → set the voxActive flag, start TX
  - Notify the phone with command 0x12 VOX_STATUS (byte 1: 0=idle, 1=active)

VOX on Android:
  - AudioEngine computes the RMS of every 320-sample buffer
  - In VOX mode: send the VOX level to the ESP32 with command 0x13 VOX_LEVEL
    bytes 1-2: RMS uint16 (every 40 ms)
  - The ESP32 applies the algorithm and controls TX
  - Alternative: the VOX algorithm can be implemented entirely on Android,
    then the APP itself sends PTT_START / PTT_END based on the microphone level
    (simpler, recommended for v1)
```

### 4.11 Call system (call_manager.h / call_manager.cpp)
```
A single module that manages all call types.

─── States ───────────────────────────────────────

  enum CallState {
    CALL_IDLE,           // no active call
    CALL_OUTGOING,       // outgoing, waiting for an answer (30 s timer)
    CALL_INCOMING,       // incoming, waiting for our action
    CALL_ACTIVE,         // call accepted, conversation in progress
    CALL_EMERGENCY_TX,   // SOS being sent (auto-repeat every 30 s)
    CALL_EMERGENCY_RX,   // SOS received from another device
  };

─── Handling incoming (in loraTask) ─────────────────

  0xE0 ALL CALL:
    → Notify BLE (0x1F type=ALL) + OLED blinks + LED

  0xE1 PRIVATE CALL:
    → If target == our device_id → BLE 0x1F + OLED + callState=INCOMING
    → Otherwise → a quiet notification to the phone

  0xE2 GROUP CALL:
    → If our device_id is in members[] → BLE 0x1F + OLED

  0xE3 EMERGENCY:
    → Always! → callState=CALL_EMERGENCY_RX
    → BLE 0x1F + OLED red inverted screen
    → LED blinking until CALL_CANCEL is received

  0xE4 ACCEPT / 0xE5 REJECT / 0xE6 CANCEL:
    → Update callState, notify the phone 0x20 CALL_STATUS

─── Sending (from bleTask) ───────────────────────────

  0x18 CALL_ALL:
    → LoRaCallAll → TX → callState=IDLE (no answer expected)

  0x19 CALL_PRIVATE:
    → LoRaCallPrivate with a unique call_seq → TX
    → callState=OUTGOING → 30 s timer (TIMEOUT if no answer)

  0x1A CALL_GROUP:
    → LoRaCallGroup → TX → callState=IDLE

  0x1B CALL_EMERGENCY:
    → LoRaCallEmergency with TTL_MAX=4 → TX
    → callState=EMERGENCY_TX → auto-repeat every 30 s
    → OLED: full-screen SOS mode

  0x1C/0x1D/0x1E ACCEPT/REJECT/CANCEL:
    → LoRaCallResponse → TX → callState=IDLE

─── OLED call indication ──────────────────────────

  Incoming ALL CALL:
    Line 0: ">>> ALL CALL <<<"    (blinking inversion 500 ms)
    Line 1: "From: ALPHA"
    Line 2: "Respond!"
    Line 3: "-085dBm  TTL:1"

  Incoming PRIVATE CALL:
    Line 0: ">>> CALL <<<"        (blinking)
    Line 1: "From: BRAVO"
    Line 2: "[ACCEPT / DECL]"     (hint for the buttons in the APP)
    Line 3: "-075dBm  TTL:2"

  Incoming EMERGENCY — the whole screen inverted:
    Line 0: "!!! S O S !!!"       (fast blinking)
    Line 1: "CHARLIE"
    Line 2: "59.437N 24.745E"
    Line 3: "RSSI:-080  TTL:3"

  Outgoing SOS ACTIVE — the whole screen inverted:
    Line 0: "!! SOS ACTIVE !!"
    Line 1: "Repeat in: 28s"
    Line 2: "Sent: 3"
    Line 3: "[USER button=cancel]"

─── Groups in NVS ────────────────────────────────────

  JSON in the NVS key "groups":
  { "groups": [
      { "id":1, "name":"Team A",
        "members":["AABBCCDD","EEFF0011","22334455"] },
      ...
  ]}
  Max: 8 groups × 8 members
  Sync: local only (everyone creates groups themselves)

─── Protecting SOS from accidental presses ────────────────

  In the APP: double confirmation (button → "Send SOS?" dialog) 
  On the board: hold the USER button 5 s (different from 3 s = REPEATER)
  Cancel SOS: the CANCEL button in the APP or the USER button for 2 s during an SOS

─── Transmission priority ──────────────────────────────

  EMERGENCY > CALL_ALL/PRIVATE/GROUP > FILE > TEXT > AUDIO > BEACON
  EMERGENCY interrupts the current TX (except someone else's RX — wait for the packet to end)

```

### 4.8 Roger Beep — end-of-transmission tone (roger_beep.h / roger_beep.cpp)
```
Roger Beep — a short tone signal sent over LoRa right after
the speech ends (PTT released or VOX hung up). The receiving side
plays it through the phone's speaker — the "transmission over" signal.

Tone types (chosen in settings):
  BEEP_NONE       : tone off
  BEEP_SHORT      : one 440 Hz tone, 150 ms  (classic radio)
  BEEP_MORSE_K    : dah-dit-dah (Morse "K" = "over, go ahead"), ~500 ms
  BEEP_TWO_TONE   : 880 Hz 80 ms → 440 Hz 120 ms  (professional style)
  BEEP_CHIRP      : sweep 600→1200 Hz over 200 ms  (modern)

Implementation (ESP32 side):
  - Generate a PCM sine in memory (precompute at initialization)
  - Encode through Codec2 → pack into a LoRaAudioPacket with the ROGER_BEEP flag
  - Send 1–3 packets (depending on the tone length) right after PTT_END
  - Flag in the packet: LoRaAudioPacket.flags |= PKT_FLAG_ROGER_BEEP (bit 2)

  Sine generation (example for 440 Hz, 8000 Hz PCM):
    for i in 0..319: pcm[i] = (int16_t)(amplitude * sin(2π * 440 * i / 8000))
  
  Store the precomputed buffers in PROGMEM / flash (not in RAM)

Implementation (Android side):
  - On receiving a packet with PKT_FLAG_ROGER_BEEP:
    * Decode Codec2 as usual — that is the tone
    * AudioEngine plays it via AudioTrack (like normal audio)
  - Additionally: show a visual indicator "⊙ end of transmission" for 1 s

LoRaAudioPacket flags (updated):
  PKT_FLAG_PTT_START   = 0x01
  PKT_FLAG_PTT_END     = 0x02
  PKT_FLAG_ROGER_BEEP  = 0x04
  PKT_FLAG_VOX         = 0x08  // the packet was sent via VOX (not manual PTT)
```

### 4.9 Codec2 on the ESP32
```
Use the library: https://github.com/drowe67/codec2
Ported version for the ESP32: include only the encode/decode files
Mode: CODEC2_MODE_1200 (1200 bit/s)
  - Frame size: 40 ms of audio = 8 bytes of Codec2
  - In one LoRa packet: 48 bytes = 6 frames = 240 ms of audio
Sample rate: 8000 Hz (mono, 16-bit PCM)

IMPORTANT: port Codec2 as a static library in lib/codec2/
Minimal files needed: codec2.c, kiss_fft.c, nlp.c, lpc.c,
  postfilter.c, quantise.c, pack.c, sine.c, phase.c, interp.c
```

---

## 5. Android app (Kotlin + Android Studio)

### 5.1 Configuration (build.gradle)
```gradle
minSdk 26  (Android 8.0 — needed for BLE MTU)
targetSdk 34
compileSdk 34

dependencies:
  implementation "androidx.lifecycle:lifecycle-viewmodel-ktx:2.7.0"
  implementation "androidx.lifecycle:lifecycle-livedata-ktx:2.7.0"
  implementation "org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3"
  implementation "com.google.android.gms:play-services-location:21.0.1"  // FusedLocationProvider
  implementation "org.osmdroid:osmdroid-android:6.1.17"                  // OpenStreetMap map
  // Codec2 via JNI (built from the C code in jni/)
```

### 5.2 Permissions (AndroidManifest.xml)
```xml
<uses-permission android:name="android.permission.BLUETOOTH_SCAN"
    android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.BLUETOOTH_ADVERTISE" />
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.BLUETOOTH"
    android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.BLUETOOTH_ADMIN"
    android:maxSdkVersion="30" />
<uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />          <!-- Android 13+ -->
<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE"
    android:maxSdkVersion="32" />                                                  <!-- Android 12- -->
<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE"
    android:maxSdkVersion="28" />                                                  <!-- for saving received files -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />        <!-- GPS for the beacon -->
<uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
<uses-permission android:name="android.permission.INTERNET" />                    <!-- osmdroid tiles -->
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />        <!-- osmdroid -->
<uses-feature android:name="android.hardware.bluetooth_le" android:required="true" />

<!-- FileProvider for sharing received files -->
<provider
    android:name="androidx.core.content.FileProvider"
    android:authorities="${applicationId}.fileprovider"
    android:exported="false"
    android:grantUriPermissions="true">
  <meta-data android:name="android.support.FILE_PROVIDER_PATHS"
      android:resource="@xml/file_paths" />
</provider>
```

### 5.3 BleManager.kt
```
Functions:
  - startScan(): scan for BLE devices named "MeshTRX-*"
  - connect(device): connect, request MTU 128, enable Notify on the TX Char
  - sendAudioData(bytes: ByteArray): write to the RX Char (type 0x01)
  - sendPttStart(): write 0x03
  - sendPttEnd(): write 0x04
  - setChannel(ch: Int): write [0x05, ch]
  - sendMessage(seq: Int, text: String): write [0x07, seq, ...UTF8]
  - sendSettings(settings: DeviceSettings): serialize to JSON, write [0x0A, ...JSON]
  - requestSettings(): write [0x0B]
  - sendFile(header: FileTransferHeader, data: ByteArray):
      1. Send [0x0D, ...LoRaFileHeader bytes]
      2. Cut data into 200-byte chunks
      3. For each chunk: send [0x0E, chunk_index_low, chunk_index_high, ...data]
      4. Wait for FILE_PROGRESS notifications
  - onAudioReceived: callback (ByteArray)
  - onStatusUpdate: callback (channel, rssi, snr)
  - onMessageReceived: callback (text, rssi, senderId)
  - onMessageAck: callback (seq)
  - onSettingsReceived: callback (DeviceSettings)
  - onFileReceived: callback (fileType, fileName, data: ByteArray)
  - onFileProgress: callback (sessionId, done, total)

MTU handling:
  - When receiving large audio data, reassemble fragments by sequence number
  - Send chunks of (MTU-3) bytes with a 20 ms delay between packets
```

### 5.4 AudioEngine.kt
```
Recording:
  - AudioRecord: 8000 Hz, mono, PCM 16-bit
  - Buffer size: 320 samples = 40 ms (one Codec2 frame)
  - In a thread: read the buffer → encode with Codec2 → accumulate 6 frames (48 bytes)
    → pass to BleManager.sendAudioData()

Playback:
  - AudioTrack: STREAM mode, 8000 Hz, mono, PCM 16-bit
  - Receive 48 bytes of Codec2 → decode 6 frames of 320 samples
    → write to the AudioTrack
  - Buffering: a 3-packet queue (720 ms) to smooth out jitter

Codec2Wrapper.kt:
  - Load the native library: System.loadLibrary("codec2jni")
  - encode(pcm: ShortArray): ByteArray   — 320 samples → 8 bytes
  - decode(encoded: ByteArray): ShortArray — 8 bytes → 320 samples
```

### 5.5 UI — activity_main.xml
```
Layout: BottomNavigation with 4 tabs + a separate Settings screen

─── TAB 1: VOICE ────────────────────────────────

  [Top bar]
    - TextView: "MeshTRX"
    - ImageView: BLE icon (gray/blue)
    - IconButton: gear → open SettingsActivity

  [Status block]
    - TextView: ESP32 device name
    - TextView: "Channel: 0 | 863.15 MHz  |  14 dBm"
    - Horizontal ProgressBar (RSSI)
    - TextView: "RSSI: -85 dBm | SNR: 8 dB"
    - Chip: "DC: OFF" (green) or "DC: ON" (yellow) — duty cycle status

  [Channel selection]
    - Spinner with 23 channels (generate programmatically)
    - Button "Apply"

  [Center — PTT button / VOX indicator]
    - In PTT mode: a round 160dp Button "TALK"
    - In VOX mode: VU meter + VOX status
    - Switch in the corner: "PTT / VOX"

  [Call panel — below the PTT button]
    - Button "All call" (ALL CALL) → dialog with a short message field
    - Button "Call..." → open CallPickerSheet (choose from the peer list)
    - Button "SOS" (red, small) → double confirmation

─── SCREEN / SHEET: INCOMING CALL ──────────────────

  Shown on top of any screen (like a system phone call):
  - Full-screen overlay with a pulse animation
  - Large text: "INCOMING CALL"
  - Caller name/call sign (large)
  - Type: "Common channel" / "Private call" / "Group: Team A"
  - Caller RSSI
  - Two buttons: [ACCEPT] green  [DECLINE] red
    (for ALL CALL — only [ANSWER PTT] and [CLOSE])
  - Vibration: ···---··· pattern (SOS-like for a call)
  - Sound: system ringtone or a tone (configurable)
  - AUTO-DISMISS: after 30 s without an answer (TIMEOUT)

─── SOS SCREEN (outgoing) ───────────────────────────

  Full-screen red overlay:
  - "!! SOS ACTIVE !!" blinking text
  - Countdown: "Next repeat: 28 s"
  - Counter: "Sent: 3 times"
  - Coordinates: "59.4370°N 24.7453°E"
  - A big [CANCEL SOS] button — with confirmation

─── SOS SCREEN (incoming) ────────────────────────────

  Red overlay over everything:
  - "!! SOS !!" + sender name
  - Coordinates + a "Show on map" button
  - Distance from us (if we have GPS too)
  - A [Dismiss notification] button (the SOS continues on the device)

─── CallPickerSheet (choosing the recipient) ────────────────

  BottomSheet with a list of peers:
  - "Devices" tab: list of visible peers with RSSI
    Tap → PRIVATE CALL to that device
  - "Groups" tab: list of saved groups
    Tap → GROUP CALL
    LongTap → edit the group
  - FAB "New group" → GroupEditSheet

  [Bottom status + connect button]

─── TAB 2: MESSAGES (CHAT) ─────────────────────

  [RecyclerView — history]
    - Bubbles: text + attachments
    - If a message contains a photo: a 120×90dp ImageView inside the bubble
    - Statuses: sending / delivered ✓ / error ✗

  [Input panel]
    - ImageButton: paperclip → open FilePickerBottomSheet
    - EditText: "Message..." (max 84 characters)
    - Character counter
    - Button "Send"

─── TAB 3: FILES ────────────────────────────────

  [Button "Send photo"] → PhotoPickerFragment
  [Button "Send file"] → system Intent
  [History of transferred files — RecyclerView]

─── TAB 4: NETWORK (PEERS) ────────────────────────

  [Header]
    - TextView: "Devices on channel X"
    - TextView: "Updated: 2 min ago" (time of the last ping)
    - Button "Map" → open MapActivity (map icon)

  [Peer list — RecyclerView]
    Row for each device:
    ┌─────────────────────────────────────────────────┐
    │  🟢 [CALL SIGN]             [RSSI bar] -85 dBm  │
    │  ID: AABBCCDD  · 14dBm · 🔋78%                  │
    │  📍 59.437°N 24.745°E  · alt: 34m               │
    │  Seen: 2 min ago  ·  ↑ 1h 23min (uptime)        │
    └─────────────────────────────────────────────────┘

    Status indicator (colored circle):
      🟢 green   — active (lastSeen < 1 × interval)
      🟡 yellow  — possibly out of range (lastSeen 1–2 × interval)
      🔴 red     — not responding (lastSeen > 2 × interval)
      🔵 blue    — transmitting right now (BUSY flag)

    RSSI bar: 5 segments (≥-70 / -80 / -90 / -100 / <-110 dBm)

    Tap on a row → PeerDetailSheet:
      - Full information about the device
      - Button "Write" → open the chat filtered by callsign
      - Button "Show on map"

  [Bottom line]
    - TextView: "My device: [call sign] · ID: XXXX"
    - TextView: "Next ping in: 4:32"
    - Button "Send ping now" (manual beacon)

─── MAP / RADAR SCREEN (MapFragment, 5th tab) ────────

  Two modes switched by tabs at the top: [Map] [Radar]

  === MAP MODE ===

  Library: OpenStreetMap via osmdroid (v6.1.17)
    (free, no API key, works offline with a tile cache)

  Map layers:
    - OSM tiles (online + offline cache)
    - "Me" marker: a blue dot with a GPS accuracy circle
    - Peer markers: colored dots with a callsign label

  Peer marker:
    - Color by age: green (<5 min), yellow (<10 min), red (>10 min)
    - Label: "[callsign] -85dBm"
    - Tap → InfoWindow:
        Call sign, RSSI, SNR
        Coordinates (59.4370°N 24.7453°E)
        Battery %, power, age
        [Write] [Close]

  Distance lines:
    - From "Me" to each peer: a dashed line
    - Label: distance in km (Haversine)

  Controls:
    - FAB "My position" → center on myself
    - FAB "All devices" → zoom to fit
    - Button "Download area" → CacheManager downloads tiles for the current area
      (for working without internet)
    - Auto-zoom: on first open the zoom fits all peers

  === RADAR MODE ===

  Fully offline, needs no maps/tiles/internet.
  Tactical military style.

  RadarView.kt (custom Canvas View):
    - Background: black (#000000)
    - Distance circles: dark green (#1a3a1a), concentric
      Auto-scale: the rings are chosen by the farthest peer
      Examples: 100m, 500m, 1km, 5km, 10km, 50km
      Distance labels on the rings
    - Center: own position, a green dot with a pulse
    - Peers: bright green dots (#4ade80) at the real bearing and distance
      Label: callsign + distance
      Dot size: by RSSI (stronger = bigger)
    - North line: a bright "N" mark at the top
    - Compass: orientation from the phone's magnetic sensor
      TYPE_ROTATION_VECTOR → azimuth
      North always up (or rotate with the phone's heading — a setting)
    - Crosshair in the center: thin lines across the whole screen
    - Sweep effect (optional): a rotating line like a real radar

  Tap on a peer → the same InfoWindow as on the map

  === GPS (LocationHelper.kt) ===

  - FusedLocationProviderClient for the phone's coordinates
  - Updates: every 30 s (while the app is active)
  - Coordinates are stored in ServiceState.myLat / ServiceState.myLon
  - Sent to the ESP32 for inclusion in the beacon
  - On request from the ESP32 (0x14 GET_LOCATION): reply with the latest coordinates
  - Permission: ACCESS_FINE_LOCATION
  - Setting in Settings: "Include GPS in the ping" (privacy)

  === Navigation ===

  5 tabs in BottomNavigationView:
    PTT | Messages | Files | Map | Settings

  distanceKm() already exists in Models.kt (Haversine)

─── SETTINGS SCREEN (SettingsActivity / SettingsFragment) ────

  [Section: VOX]
    - Switch "VOX mode (automatic voice-activated transmit)"
      Hint: "On — the microphone is always active, TX is started by voice"
    - SeekBar "VOX threshold (sensitivity)": 0–100%
      Converted to uint16: threshold = value * 327
      Label: "Low — reacts to whispers and noise; High — loud speech only"
      Button "Test" → show a live VU meter for 5 seconds with the current threshold
    - SeekBar "End-of-transmission delay (hangtime)": 300–2000 ms
      Label: "Pause after the voice before TX stops"

  [Section: Roger Beep]
    - RadioGroup "End-of-transmission tone":
        ○ None
        ● Short (440 Hz, 150 ms)  ← default
        ○ Morse "K" (~500 ms)
        ○ Two-tone (professional)
        ○ Chirp (sweep 600→1200 Hz)
    - Button "Play" → play the selected tone locally through the speaker

  [Section: File transfer]
    - SeekBar "Thumbnail quality": 10–80% JPEG
    - Switch "Auto-acknowledge every chunk"
    - TextView: "Max recommended file: 20 KB"

  [Section: Radio]
    - SeekBar "TX power": 1–22 dBm
    - Switch "Observe Duty Cycle (EU868 1%)"
    - Spinner "Region": EU868 / US915 / AS923

  [Section: Interface]
    - EditText "Call sign / name" (max 8 characters)

  [Section: Beacon / presence ping]
    - Spinner "Ping period":
        Never (off)
        1 minute
        3 minutes
        5 minutes (default)
        15 minutes
        30 minutes
        1 hour
    - TextView: "The ping contains: call sign, ID, phone coordinates, battery level"
    - Switch "Include GPS in the ping"
      Hint: "Off — coordinates are not transmitted (privacy)"
    - Button "Send ping now" → command to the ESP32 immediately

  [Button "Apply and save"]
    - Send SET_SETTINGS (0x0A) to the ESP32
    - Show a Toast "Settings applied"

─── COMPONENT: PhotoPickerFragment ─────────────────

  Launch: ActivityResultContracts.PickVisualMedia (Android 13+)
          or Intent(Intent.ACTION_PICK) for older versions

  After a photo is chosen → ImageProcessor.kt:
    1. Load the Bitmap via ContentResolver
    2. Determine the orientation via ExifInterface, rotate if needed
    3. Scale to at most 160×120 pixels (keep the aspect ratio)
    4. Compress to JPEG with the quality from settings (40% by default)
    5. Get a ByteArray — show a preview and the size in KB
    6. If the size > 20 KB → offer to lower the quality (SeekBar in the dialog)
    7. Confirmation → call BleManager.sendFile()

  ImageProcessor.kt — methods:
    - preparePhoto(uri: Uri, quality: Int): Result<ByteArray>
    - estimateSize(width: Int, height: Int, quality: Int): Int
    - rotateBitmap(bitmap: Bitmap, exifOrientation: Int): Bitmap
```

### 5.6 MainViewModel.kt
```
LiveData:
  - connectionState: BleState (DISCONNECTED, SCANNING, CONNECTING, CONNECTED)
  - currentChannel: Int (0–22)
  - rssi: Int (dBm)
  - snr: Int
  - isPttActive: Boolean
  - isReceiving: Boolean
  - scanResults: List<BleDevice>
  - statusMessage: String
  - messages: LiveData<List<ChatMessage>>
  - unreadCount: Int
  - deviceSettings: LiveData<DeviceSettings>
  - fileTransfers: LiveData<List<FileTransfer>>

data class DeviceSettings(
  val dutyCycleEnabled: Boolean = false,
  val txPowerDbm: Int = 14,
  val region: String = "EU868",
  val photoQuality: Int = 40,
  val callSign: String = "",
  val ackEveryChunk: Boolean = true,
  val voxEnabled: Boolean = false,
  val voxThreshold: Int = 800,
  val voxHangtime: Int = 800,
  val rogerBeep: Int = 1,
  val beaconIntervalSec: Int = 300    // 0=never, 60/180/300/900/1800/3600
)

data class FileTransfer(
  val sessionId: Int,
  val fileName: String,
  val fileType: Int,                   // FILE_TYPE_*
  val totalSize: Int,
  val chunksTotal: Int,
  val chunksDone: Int,
  val isOutgoing: Boolean,
  val status: FileStatus,
  val localPath: String?,              // path after saving (incoming)
  val thumbnail: Bitmap?               // for photos
)

enum class FileStatus { PENDING, TRANSFERRING, DONE, FAILED }

data class ChatMessage(
  val id: Long,
  val text: String?,                   // null if this is a file/photo
  val fileTransferId: Int?,            // reference to a FileTransfer if it's an attachment
  val isOutgoing: Boolean,
  val senderId: String,
  val channel: Int,
  val rssi: Int?,
  val status: MessageStatus,
  val time: String
)

enum class MessageStatus { SENDING, SENT, DELIVERED, FAILED }

data class Peer(
  val deviceId: String,               // hex string "AABBCCDD"
  val callSign: String,               // call sign/name
  val lat: Double?,                   // null if GPS is unavailable
  val lon: Double?,
  val altitudeM: Int?,
  val rssi: Int,                      // dBm of the last received packet
  val snr: Int,
  val txPower: Int,
  val batteryPct: Int?,               // null if USB
  val isBusy: Boolean,                // transmitting right now?
  val isGpsValid: Boolean,
  val uptimeSec: Long,
  val lastSeenMs: Long,               // System.currentTimeMillis() on receipt
  val beaconSeq: Int
)

LiveData (in addition to the existing ones):
  - peers: LiveData<List<Peer>>       // list of devices on the channel
  - myLocation: LiveData<Location?>   // the phone's current coordinates

Methods (additionally):
  - onPeerSeen(peer: Peer)  → update peers (upsert by deviceId), remove if
                              lastSeen > 3 × beaconInterval (stale)
  - requestMyLocation()     → FusedLocationProviderClient.getCurrentLocation()
  - onLocationRequested()   → reply to the ESP32 with command 0x15 LOCATION_UPDATE
  - getPeersOnMap(): List<Peer>  → only peers with isGpsValid=true
```

---

## 6. Codec2 JNI (android/jni/)

### CMakeLists.txt
```cmake
cmake_minimum_required(VERSION 3.22)
project(codec2jni)

# Codec2 sources (copy from the drowe67/codec2 repository)
set(CODEC2_SOURCES
    codec2/codec2.c
    codec2/kiss_fft.c
    codec2/nlp.c
    codec2/lpc.c
    codec2/postfilter.c
    codec2/quantise.c
    codec2/pack.c
    codec2/sine.c
    codec2/phase.c
    codec2/interp.c
    codec2/lsp.c
    codec2/mbest.c
)

add_library(codec2jni SHARED codec2_jni.cpp ${CODEC2_SOURCES})
target_include_directories(codec2jni PRIVATE codec2/)
target_link_libraries(codec2jni android log)
```

### codec2_jni.cpp — exported functions
```cpp
// Java_com_meshtrx_app_Codec2Wrapper_nativeInit(mode: Int): Long  → handle
// Java_com_meshtrx_app_Codec2Wrapper_nativeEncode(handle: Long, pcm: ShortArray): ByteArray
// Java_com_meshtrx_app_Codec2Wrapper_nativeDecode(handle: Long, encoded: ByteArray): ShortArray
// Java_com_meshtrx_app_Codec2Wrapper_nativeFree(handle: Long)
// mode = 0 → CODEC2_MODE_1200
```

---

## 7. Automation scripts (scripts/)

### install_deps.sh
```bash
Must install:
  1. PlatformIO Core (pip install platformio)
  2. The command-line Android SDK (if there's no ANDROID_HOME)
  3. Gradle wrapper
  4. Download the Codec2 sources (git clone https://github.com/drowe67/codec2)
     and copy the needed .c and .h files into firmware/lib/codec2/ and android/jni/codec2/
  5. Check for: python3, pip, java 17+, git, adb
  6. Print the final status: what is installed, what is missing
```

### flash_firmware.sh
```bash
Arguments: [PORT] (default auto-detect /dev/ttyUSB* or /dev/ttyACM*)
Steps:
  1. Find the connected Heltec (lsusb | grep CP2102 → determine the port)
  2. cd firmware && pio run --target upload --upload-port $PORT
  3. After flashing: pio device monitor --port $PORT --baud 115200
Usage: ./scripts/flash_firmware.sh
       ./scripts/flash_firmware.sh /dev/ttyUSB0
```

### build_android.sh
```bash
Steps:
  1. cd android/MeshTRX
  2. ./gradlew assembleDebug
  3. If a phone is connected (adb devices): offer to install the APK
     adb install app/build/outputs/apk/site/debug/app-site-debug.apk
  4. Print the path to the APK file
```

---

## 8. Latency and performance

```
Transmission chain (estimate, BW=250 kHz SF7):
  Microphone → AudioRecord buffer:  40 ms (one Codec2 frame)
  Accumulating 6 frames:           240 ms
  BLE Write:                       10–20 ms
  LoRa TX (54 bytes, SF7 BW250):   ~37 ms  (was ~15 ms at BW500)
  LoRa RX + processing:            5 ms
  BLE Notify:                      10–20 ms
  AudioTrack jitter buffer:        120 ms (3 packets)
  Codec2 decode + playback:        40 ms
  ─────────────────────────────────────────
  Total end-to-end latency:       ~520 ms  (was ~500 ms at BW500)

BW500 vs BW250 difference: +22 ms — not noticeable in PTT mode.
Gain: 23 channels instead of 11.
To reduce latency: shrink the jitter buffer to 1 packet (risky with a poor signal).
```

---

## 9. Implementation order (current status)

```
=== DONE ===

Step 1: ESP32 firmware (firmware/) ✓
  → packet.h, lora_radio, ble_service, oled_display, audio_codec
  → vox, roger_beep, beacon, repeater, call_manager, main.cpp
  → Codec2 3200 bit/s (8 bytes per frame, 4 frames per packet)
  → BLE PIN authorization at the app level (0x25/0x26)
  → OLED: auto-sleep 60 s, battery, PIN on the USER button
  → LED: TX=on, RX=flash, BLE=5 s, idle=off
  → The call sign is set from the phone via SET_SETTINGS callsign

Step 2: Android app (android/MeshTRX/) ✓
  → Architecture: MeshTRXService (Foreground Service) + ServiceState singleton
  → 4 tabs: VoiceFragment, MessagesFragment, FilesFragment, SettingsFragment
  → BleManager: scan, connect, PIN check, auto-connect
  → AudioEngine: recording/playback 8kHz, Codec2 JNI, RMS
  → VoxEngine: state machine IDLE→ATTACK→ACTIVE→HANGTIME
  → CallPickerSheet: peer list with sorting (RSSI/name/distance)
  → Recent calls: the last 5 calls with redial
  → Peers persistence: save/load, cleanup by timeout
  → Call sign: set in Settings, saved + sent to the ESP32

Step 3: UI design ✓
  → Dark tactical theme (#141414) per MESHTRX_DESIGN_SPEC.md
  → PttButtonView: a custom round button with IDLE/TX/RX/VOX states
  → Wave animation: expanding circles during TX proportional to RMS
  → Colors.kt: full palette (green/blue/red/amber semantic)
  → Header: call sign large + device name in a half-tone
  → RSSI color indicator, styled call buttons

=== IN PROGRESS / PLANNED ===

Step 4: Foreground Service background audio
  → Audio keeps playing while the app is minimized
  → Notification actions: Mute, Disconnect

Step 5: Call system in Android
  → IncomingCallActivity (full-screen, over the lock screen)
  → Buzzer/vibration via CallRinger, auto-close after 10 s
  → A single OK button (close + stop the buzzer)
  → Modes: "Listen to all" / "Mine only" with volume control

Step 6: Roger Beep (asynchronous)
  → Sent through a queue, not from the BLE callback

Step 7: File/photo transfer
  → ImageProcessor, FileTransfer protocol

Step 8: Map + GPS
  → MapActivity (osmdroid), peer markers, Haversine

Step 9: scripts/
  → install_deps.sh, flash_firmware.sh, build_android.sh

Step 2: firmware/
  → packet.h (packet structure + VOX/ROGER_BEEP flags)
  → lora_radio.h/.cpp (RadioLib SX1262, ENFORCE_DUTY_CYCLE, TX_POWER)
  → ble_service.h/.cpp (NimBLE NUS, commands 0x01–0x13)
  → oled_display.h/.cpp (U8g2, VOX status on the display)
  → audio_codec.h/.cpp (Codec2 wrapper)
  → vox.h/.cpp (VOX state machine)
  → roger_beep.h/.cpp (PCM tone generation)
  → beacon.h/.cpp (beaconTask, CRC16)
  → repeater.h/.cpp (repeaterTask, dedup cache)
  → call_manager.h/.cpp (call system, all types, OLED indication, NVS groups)
  → main.cpp (FreeRTOS tasks, main loop; branching on REPEATER_MODE)
  → platformio.ini

Step 3: android/jni/
  → Copy the Codec2 sources
  → codec2_jni.cpp
  → CMakeLists.txt

Step 4: android/MeshTRX/
  → build.gradle (project + app)
  → AndroidManifest.xml + res/xml/file_paths.xml
  → Codec2Wrapper.kt
  → AudioEngine.kt
  → BleManager.kt  (0x01–0x10)
  → DeviceSettings.kt / FileTransfer.kt / ChatMessage.kt
  → ImageProcessor.kt  (resize, JPEG compress, EXIF rotate)
  → MainViewModel.kt
  → MainActivity.kt (BottomNavigation, 4 fragments)
  → VoiceFragment.kt + fragment_voice.xml
  → ChatFragment.kt + fragment_chat.xml
  → ChatAdapter.kt (text + photo attachments in bubbles)
  → FilesFragment.kt + fragment_files.xml
  → FileTransferAdapter.kt (list with progress bars)
  → SettingsFragment.kt + fragment_settings.xml
  → PhotoPickerFragment.kt (choose + preview + compress)
  → VoxEngine.kt (RMS calculation, VOX state machine on the Android side)
  → RogerBeepPlayer.kt (local tone playback)
  → VoxIndicatorView.kt (custom VU meter View)
  → LocationManager.kt
  → GeoUtils.kt (Haversine)
  → Peer.kt / Group.kt / CallState.kt
  → CallManager.kt (call logic, timers, states)
  → IncomingCallOverlay.kt (full-screen incoming call overlay)
  → SosActiveOverlay.kt (full-screen SOS screen)
  → CallPickerSheet.kt (choose a recipient from peers/groups)
  → GroupEditSheet.kt (create/edit a group)
  → PeersFragment.kt + fragment_peers.xml (device list)
  → PeersAdapter.kt (RecyclerView with RSSI bars and status circles)
  → PeerDetailBottomSheet.kt (device details)
  → MapActivity.kt + activity_map.xml (osmdroid map)
  → ImagePreviewDialog.kt (full-screen view of received photos)

Step 5: scripts/flash_firmware.sh
Step 6: scripts/build_android.sh

Step 7: Verification
  → Run flash_firmware.sh on the first Heltec
  → Run flash_firmware.sh on the second Heltec
  → Run build_android.sh → install the APK
  → Test the link
```

---

## 10. Known difficulties and solutions

| Problem | Solution |
|---|---|
| LoRa RX and TX are not simultaneous | PTT mode — one talks, the other listens |
| BLE MTU is limited | Packet fragmentation by seq number, 20 ms delay |
| ESP32-S3 and Codec2 (float) | Use the FPU; the 1200 bps mode is the least demanding |
| LoRa jitter | A 3-packet jitter buffer in AudioEngine |
| Android BLE on different versions | minSdk 26, handle both APIs |
| EU868 duty cycle 1% | ENFORCE_DUTY_CYCLE=false by default; controlled from settings |
| Idle power consumption | Event-driven LoRa task (DIO1 interrupt), BLE interval 60-100 ms, OLED Vext off. See docs/POWER_OPTIMIZATION.md |
| LoRa RX duty cycle | The API is ready: loraSetPowerMode(DUTY_CYCLE_RX) + loraSendWake() with a 32-symbol preamble. Beacons/calls use the long preamble |
| TX power > 14 dBm violates EU rules | A warning in the UI for values of 15–22 dBm |
| Text is lost with a poor signal | ACK + up to 3 retries with a 2 s timeout |
| Audio and file collision | File transfer waits for PTT to end; priority: audio > text > file |
| Large photos don't go through | ImageProcessor compresses to ≤20 KB, preview with a quality slider |
| A file chunk lost during LoRa RX | FILE_ACK with NACK → repeat the chunk up to 3 times |
| ESP32 heap for the file buffer | Use PSRAM if available (Heltec V3 has 8 MB), otherwise heap 200 KB max |
| VOX triggers on background noise | The threshold is adjustable; the "Test" button in settings helps calibrate |
| VOX doesn't release TX in silence | Hangtime 800 ms by default; increase if it cuts off the ends of phrases |
| Roger Beep overlaps the start of the reply | The beep is short (150 ms); the receiving side hears it before replying |
| LoRa broadcast — everyone hears a PRIVATE CALL | Addressing is only in the call; the voice content is broadcast — document this for the user |
| Accidental SOS | Double confirmation in the APP + 5 s button hold on the board |
| Two incoming calls at the same time | Priority: EMERGENCY > PRIVATE > GROUP > ALL; the second call goes to a queue |
| GROUP CALL without group sync | Groups are stored locally; members see the call by their device_id in members[] |
| CALL_TIMEOUT if the recipient is out of range | 30 s timeout + a "No answer" notification |
| The repeater hears its own TX | Half-duplex SX1262 — while TX, RX is off; packets at that moment are lost |
| Packet loop A→R1→R2→R1→... | TTL decrement + a dedup cache of 64 entries × 30 s |
| Switching mode without a phone | Hold the USER button > 3 s → switch + reboot |
| The repeater doesn't know its coordinates | GPS_VALID=false in the beacon; shown on the map without a position |
| The phone's coordinates are stale | The ESP32 requests fresh ones via 0x14 before every ping |
| GPS unavailable / off | GPS_VALID=false flag, coordinates 0; not shown on the map |
| Many devices → many pings | A random jitter of ±15% of the interval to avoid collisions |
| Stale peers in the list | Remove if lastSeen > 2 × beaconInterval, but not sooner than 10 min |
| osmdroid without internet | Cache tiles on first launch; offline mode on a button |

---

## 11. Testing

```
Test 1 — Loopback (one device):
  - Flash one device
  - Connect a phone over BLE
  - Send a test packet over BLE → the ESP32 should send it over LoRa
    and receive it back (the SX1262 supports receiving its own packets when configured)
  - Check that the data came back to the phone

Test 2 — Two devices in the same room:
  - Flash both devices
  - Connect two phones
  - PTT on phone A → the voice should come out of phone B
  - Send a text message from phone A → it appears on phone B + ACK
  - Check RSSI on the OLED and in the app
  - Change the channel on both devices → make sure the link works on the new channel

Test 3 — Range:
  - One device on a balcony/outdoors
  - The second indoors
  - Check the link, record the RSSI
```

---

## 12. Listening modes and the call system (v2)

### 12.1 Two receive modes

```
MODE 1: "Listen to all" (default)
  - Speaker at normal volume
  - We hear all conversations on the channel
  - Works in the background like a media player (Foreground Service)
  - With the app minimized — audio keeps playing
  - ALL CALL → a short sound + notification
  - PRIVATE/GROUP for me → buzzer + overlay
  - EMERGENCY → always: full screen + maximum volume

MODE 2: "My calls only" (quiet mode)
  - Channel volume = 0 (packets are received, audio isn't played)
  - The app keeps receiving packets in the background
  - On an incoming PRIVATE CALL / GROUP CALL for our device_id:
      * Call buzzer (if sound is on) or vibration (if the phone is on vibrate)
      * The speaker volume is raised automatically
      * An "Incoming call" overlay on the screen
      * After accepting → we hear the channel normally
      * After it ends (10 s of silence) → back to quiet mode
  - ALL CALL → ignored (no sound)
  - EMERGENCY → ALWAYS breaks through: full screen + maximum volume/vibration
```

### 12.2 Call sound priority

```
EMERGENCY (SOS)   → always: maximum volume or vibration, full screen
PRIVATE CALL      → always: buzzer/vibration (per the phone setting), overlay
GROUP CALL (for me) → always: buzzer/vibration, overlay
ALL CALL          → only in "Listen to all" mode: a short sound, notification
Normal audio      → only in "Listen to all" mode: normal volume
```

### 12.3 Incoming call buzzer/vibration

```
Determined automatically from AudioManager:
  - Phone in normal mode → audible buzzer (ringtone)
  - Phone on vibrate → vibration pattern (like a phone call)
  - Phone on silent → vibration (for PRIVATE/EMERGENCY)

Vibration patterns:
  PRIVATE CALL:   [0, 500, 200, 500, 200, 500]  (three pulses)
  GROUP CALL:     [0, 300, 200, 300]              (two pulses)
  EMERGENCY/SOS:  [0, 200, 100] × continuously    (alarm)
  ALL CALL:       [0, 200]                         (one short)
```

### 12.4 Foreground Service (MeshTRXService)

```
Responsibilities:
  - Keeps the BLE connection while the app is minimized
  - Keeps decoding and playing audio
  - Manages AudioFocus (other apps are ducked)
  - Persistent notification: "MeshTRX — CH:0 · Connected · Listening to all"
  - Notification actions: [Mute] [Disconnect]
  - On an incoming call — a heads-up notification with [Accept] [Decline] buttons

Lifecycle:
  - Starts when BLE connects
  - Stops when BLE disconnects
  - startForeground() with FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE + MICROPHONE
```

### 12.5 The call process

```
SENDER:
  1. Presses "Call" → chooses the type:
     - "Common channel" (ALL CALL) → message optional
     - "Private call" → choose the recipient from the peer list
     - "Group" → choose a group
     - "SOS" → double confirmation
  2. The peer list is sorted: by RSSI (signal strength) and by distance (GPS)
  3. The ESP32 sends the call packet over LoRa
  4. For PRIVATE: wait for ACCEPT/REJECT/TIMEOUT (30 s)

RECEIVER:
  1. The ESP32 receives the call packet → sends it to the phone (BLE 0x1F)
  2. Android checks: call type + listening mode + recipient
  3. Decision:
     - Show an overlay (PRIVATE/GROUP for me, EMERGENCY)
     - Show a notification (ALL CALL in "Listen to all" mode)
     - Ignore (ALL CALL in "Mine only" mode)
  4. The user accepts/declines
  5. The ESP32 sends ACCEPT/REJECT over LoRa
```

---

## 13. Android app structure (v2 — multi-screen)

### 13.1 Navigation: BottomNavigation with 4 tabs

```
┌─────────────────────────────────────────────┐
│              [Tab contents]                  │
│                                              │
├──────┬──────────┬────────┬──────────────────┤
│ PTT  │ Messages │ Files  │ Settings         │
└──────┴──────────┴────────┴──────────────────┘
```

### 13.2 Tab 1: PTT (Voice)

```
Dark theme (#141414), design per MESHTRX_DESIGN_SPEC.md

┌─────────────────────────────────────────────┐
│ [CALL SIGN]             ● Connected         │  ← header #1a1a1a
│ MeshTRX-7E88                                 │  ← device name #555555
├─────────────────────────────────────────────┤
│ [CH 0 — 863.15 MHz  ▼]  [PTT ○ VOX]        │  ← same height 40dp
├─────────────────────────────────────────────┤
│                                              │
│          ╔═══════════════╗                  │
│          ║               ║                  │
│          ║     TALK      ║  PttButtonView   │
│          ║   (custom)    ║  200×200dp circle│
│          ║               ║  waves on TX     │
│          ╚═══════════════╝                  │
│                                              │
│         ● standby  ← status line            │
│                                              │
│  ○ Listen to all    ○ Mine only             │
│                                              │
│  [ALL]  [CALL]  │  [  SOS  ]                │
│                                              │
│  RECENT                                      │
│  ┌─ ▌ TX-6770    17:01 · Prv · -24dBm  📞 ┐│
│  ├─ ▌ All        16:44 · All             📞 ┤│
│  └─ ▌ SOS        16:30 · SOS             📞 ┘│
├─────────────────────────────────────────────┤
│ [PTT]  [Chat]  [Files]  [Settings]          │  ← navbar #111111
└─────────────────────────────────────────────┘

PttButtonView states:
  IDLE:     green (#1a3a1a), label "TALK"
  TX:       red (#4a0a0a), label "TRANSMIT", waves by RMS
  RX:       blue (#0a2a4a), label "RECEIVE"
  VOX_IDLE: green, label "VOX"
  VOX_TX:   red, label "VOX TX", waves by RMS

"Call" → CallPickerSheet (BottomSheet):
  Tabs: [Stations] [Groups]
  Sorting: [By signal] [By name] [By distance]
  List: call sign, RSSI bar, status color, time, call button

VOX settings (threshold, delay) — on the Settings screen
```

### 13.3 Tab 2: Messages

```
┌─────────────────────────────────────────────┐
│ Messages            [● All] [○ Private]     │
│─────────────────────────────────────────────│
│ (list of chats / common channel)             │
│                                              │
│  14:32 TX-6770: Hi! [-75dBm]                │
│  14:33 → Me: Copy                           │
│  14:35 TX-A1B2: How do you read? [-88dBm]   │
│                                              │
│─────────────────────────────────────────────│
│ Private messages → choose a recipient:       │
│   [TX-6770 ▼] [Message...          ] [>]    │
│                                              │
│ Channel messages → no recipient:             │
│   [Message (max 84)...              ] [>]    │
└─────────────────────────────────────────────┘
```

### 13.4 Tab 3: Files

```
┌─────────────────────────────────────────────┐
│ Files               [Send ▼]                 │
│─────────────────────────────────────────────│
│ To: [● All] [○ Choose station ▼]            │
│                                              │
│ [📷 Photo]  [📎 File]                        │
│                                              │
│ History:                                     │
│ ← photo_001.jpg  12KB  ✓  TX-6770  14:20   │
│ → report.txt      2KB  ✓  →all     14:18   │
│ ← photo_002.jpg  18KB  ▇▇▇░ 65%   TX-A1B2 │
└─────────────────────────────────────────────┘
```

### 13.5 Tab 4: Settings

```
┌─────────────────────────────────────────────┐
│ Settings                                     │
│─────────────────────────────────────────────│
│ Station                                      │
│   Name/call sign: [TX-7E88    ] (max 8)     │
│   Device ID: DB527E88                        │
│   PIN: 2392                                  │
│                                              │
│ Radio                                        │
│   TX power: [▇▇▇▇▇░░░░] 14 dBm              │
│   Duty Cycle EU868: [OFF]                    │
│   Region: [EU868 ▼]                          │
│                                              │
│ VOX                                          │
│   Threshold: [▇▇▇░░░░░░░] 800               │
│   Delay: [▇▇▇▇░░░░░] 800 ms                 │
│                                              │
│ Beacon                                       │
│   Interval: [5 min ▼]                        │
│   GPS in the ping: [ON]                      │
│                                              │
│ Roger Beep                                   │
│   Type: [● Short ○ Morse ○ Two-tone]        │
│                                              │
│ [Apply and save]                             │
└─────────────────────────────────────────────┘
```

---

## 14. v2 implementation stages

```
STAGE 1: Foreground Service + background audio
  → MeshTRXService (Foreground Service)
  → Move the BLE/Audio logic into the Service
  → Notification with controls
  → Audio keeps playing while the app is minimized

STAGE 2: Multi-screen (4 tabs)
  → BottomNavigationView + Fragments
  → VoiceFragment (PTT/VOX/channel/calls)
  → MessagesFragment (chat)
  → FilesFragment (file transfer)
  → SettingsFragment (configuration)

STAGE 3: Listening modes
  → "Listen to all / Mine only" switch
  → Programmatic volume control (AudioManager)
  → Automatic volume raise on a PRIVATE call

STAGE 4: Call system in Android
  → CallManager on the Android side
  → IncomingCallOverlay (full-screen)
  → Buzzer/vibration according to the AudioManager state
  → PeerPickerSheet (station list with sorting)
  → Notification actions for calls

STAGE 5: Roger Beep (asynchronous)
  → A queue for the roger beep in the firmware
  → Sent after PTT_END without blocking BLE

STAGE 6: File/photo transfer
  → ImageProcessor (resize, JPEG compress)
  → FileTransfer protocol over BLE→LoRa
  → Progress bars, retry on error

STAGE 7: Map + GPS
  → MapActivity (osmdroid OpenStreetMap)
  → Peer markers with RSSI
  → LocationManager + coordinates in the beacon
  → Haversine distance
```

---

*Specification v2.0 — added: listening modes (listen to all / mine only), buzzer/vibration according to the phone setting, Foreground Service for background audio, multi-screen navigation (4 tabs), PeerPickerSheet with sorting, v2 implementation stages.*
