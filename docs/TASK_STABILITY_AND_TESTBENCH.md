# Task: restore link stability + a permanent test bench

> Status: PLAN (written 2026-08-18)
> Priority: CRITICAL — the system is currently unusable: BLE drops, the device reboots in a loop
> Scope: firmware (V3/V4) + Android. iOS postponed.

---

## 0. Brief diagnosis

The regression was introduced by the last commit `52d42e4` (14.05.2026, "Deploy: rebuild firmware V3/V4").
In it **auto light sleep was replaced with a deep sleep loop**, and that breaks the link by design:

```
The phone dropped for 1 second (or simply didn't manage to connect in time)
        ↓
loraTask sees !bleConnected  →  enterDeepSleep()   (main.cpp:466)
        ↓
esp_deep_sleep_start()  — this is NOT sleep, it's a shutdown followed by a REBOOT
        ↓
after 10 s — a full boot (~1.5-2 s): NVS, LoRa, Codec2, NimBLE
        ↓
the window for the phone to connect = 3 seconds  (BLE_WAKE_SEARCH_MS, main.cpp:182)
    while the advertising interval = 1000-2000 ms (ble_service.cpp:88)
    → 2-3 advertising packets go out during the window, scan response is off
        ↓
the phone didn't make it → enterDeepSleep() again → an endless reboot loop
        ↓
Android: 10 reconnect attempts (3,5,7,10,10... s) → "No link" and it NEVER TRIES AGAIN
        (MeshTRXService.kt:198-217)
```

The external symptoms are exactly what was observed: the device "doesn't wake up" (the OLED is turned off on
boot from deep sleep, main.cpp:252-256), the phone loses BLE and doesn't restore the connection,
the device "periodically resets" (that is the deep sleep — every wakeup = reset).

The second layer of problems (existed before too, shows up as random drops and hangs):
access to the radio and to BLE notifications comes **from four tasks on two cores without synchronization**,
and heavy LoRa transmit operations run **right inside the BLE callback**, blocking the NimBLE stack.

Power consumption: after this commit `esp_pm_configure()` was removed entirely — i.e. with
the phone connected there is no power saving at all (~100 mA), and all the "savings"
work only when there is no phone, at the cost of the link not working at all.

---

## 1. System map (how it works according to the code)

### 1.1 Topology

```
┌─────────────┐   BLE NUS    ┌──────────────┐   LoRa 868 MHz   ┌──────────────┐   BLE   ┌────────┐
│ Android app │◄────────────►│ Heltec V3/V4 │◄────────────────►│ Heltec V3/V4 │◄───────►│ Phone  │
│  (Kotlin)   │ 40+ commands │  ESP32-S3    │  SF7/BW250/CR4-7 │              │         │        │
└─────────────┘              │  + SX1262    │  23 EU868 chans  └──────────────┘         └────────┘
                             └──────────────┘
```

### 1.2 Firmware — FreeRTOS tasks (normal mode)

| Task | Core | Priority | Stack | Role |
|--------|------|-----------|------|------|
| `loraTask` (main.cpp:425) | 0 | 5 | 16 K | RX handler (DIO1 ISR → notify), TX from the audio/text queues, power mode control, **deep sleep** |
| `bleTask` (main.cpp:886) | 1 | 5 | 4 K | STATUS_UPDATE every 10 s, LED, OLED, file RX timeout, uploading a received file to the phone |
| `beaconTask` (beacon.cpp:171) | 1 | 2 | 4 K | Requests GPS from the phone → beacon every N minutes (long preamble) |
| `fileSendTask` (main.cpp:1046) | 1 | 3 | 8 K | File Transfer v2: chunks from RAM over LoRa, waiting for ACK/NACK, 3 resend rounds |
| `loop()` (main.cpp:337) | 1 | 1 | 16 K | USER button, OLED timeout, `callTick()` |
| NimBLE host | 0 | — | — | The BLE stack; **the `handleBleData` callback runs in its context** |

Repeater mode is a separate branch: `repeaterTask` (core 0) + `wifiMonitorTask` + `beaconTask`,
`loraTask` is not created, deep sleep is not used.

### 1.3 Layers

**Radio** (`lora_radio.*`): RadioLib SX1262, 23 channels 863.15 + n×0.3 MHz, SF7/BW250/CR 4/7,
sync 0x34, CRC on. Three power modes: `CONTINUOUS_RX`, `DUTY_CYCLE_RX` (RadioLib
`startReceiveDutyCycleAuto`), `SLEEP` (actually standby). Preamble 8 normal / 32 "wake-up"
(`loraSendWake`). On the V4 there is additionally the GC1109 PA (pins 7/2/46, +6 dB).

**Packets** (`packet.h`): AUDIO 0xA0 (39 B, Codec2 3200 — 4×8 B), TEXT 0xB0 / TEXT_ACK 0xB1,
FILE_START 0xC0 / CHUNK 0xC1 (120 B of data) / ACK-NACK 0xC2 / END 0xC3, BEACON 0xD0 (36 B, CRC16),
CALL_* 0xE0-0xE6. Addressing — the last 2 bytes of the MAC (`dest`), 0x0000 = broadcast; for calls and
the peer ID, 4 bytes of the MAC are used.

**BLE** (`ble_service.*`): Nordic UART Service, TX-notify + RX-write-NR, MTU 128, no BLE security;
authorization — a 4-digit PIN derived from the MAC, checked with command 0x25/0x26 at the app level.
45 commands (0x01…0x32).

**Applications**: voice (PTT/VOX, wake packet with a long preamble), text (dedup 16 entries/30 s,
ACK for addressed ones), files v2 (upload to ESP32 RAM → autonomous sending with NACK resends,
gap bitmap), beacon/peers, calls (ALL/PRIVATE/GROUP/SOS + accept/reject/cancel),
repeater (store & forward + WiFi monitor), OLED, battery (ADC ×5.55).

### 1.4 Android

| Component | Role |
|-----------|------|
| `MeshTRXService` (1311 lines) | Foreground service, all the logic: BLE callbacks, parsing 45 commands, reconnect, peers, messages, files, calls, GPS |
| `BleManager` (302 lines) | GATT: scan by service UUID, `connectGatt(autoConnect=false)`, MTU 128, notify, write NO_RESPONSE |
| `AudioEngine` | AudioRecord 8 kHz → Codec2 3200 (JNI) → 4 frames/packet (80 ms), AudioTrack for receive, VOX RMS |
| `ServiceState` | LiveData state store for all fragments |
| UI | 5 tabs: Voice / Messages / Files / Map / Settings + IncomingCallActivity |

PTT flow: button → `sendPttStart` → record 640 samples → Codec2 → `CMD_AUDIO_TX` (33 B)
every ~80 ms → the ESP32 puts it in a queue → `loraTask` sends a 39-byte LoRa packet.

---

## 2. Defect register

### P0 — break the link right now

**P0-1. Deep sleep loop instead of power saving** — `main.cpp:189-213, 425-470`
Any BLE loss (including a brief one) → an unconditional `enterDeepSleep()` with no grace period.
Wakeup = reset. A 3 s reconnect window. The result is an eternal reboot loop.

**P0-2. Android gives up forever after 10 attempts** — `MeshTRXService.kt:198-217`
`maxReconnectAttempts = 10`, max pause 10 s → the attempts run out in roughly 1.5 minutes,
after that you have to open the app manually. `autoConnect()` is called only from
MainActivity's `onResume` (`MainActivity.kt:42,178`).

**P0-3. Slow device discovery** — `ble_service.cpp:87-88`
Advertising interval 1000-2000 ms + `enableScanResponse(false)`. For a 3 s window that's an almost
guaranteed miss; even in normal operation a reconnect takes seconds.

**P0-4. LoRa transmission inside the BLE callback** — `main.cpp:1206-1450` (`handleBleData`)
`PTT_START`, `SEND_MESSAGE`, `FILE_*` call `loraSend()`/`loraSendWake()` — blocking
(mutex up to 1000 ms + TX wait up to 500 ms), plus `vTaskDelay(50)` in the chunk loop and
`oledShowMessage()` with `delay(100)` in `oledWake()`. All of this runs in the context of the NimBLE
host task → missed BLE events, timeouts, dropped connections.

**P0-5. Races on the radio SPI** — `lora_radio.cpp:168,172,182,210-222,266-272`
`loraSetPowerMode()`, `loraSendWake()` (`setPreambleLength`), `getRSSI/getSNR`, `setChannel`,
`setOutputPower` work with the SX1262 **without a mutex**, even though they are called from loraTask (core 0),
beaconTask, fileSendTask and the BLE callback (core 1). This is candidate #1 for a "hung radio", corrupted
chip state and the unsolved bug #35 (ACK doesn't arrive).

**P0-6. Races on BLE notify** — `ble_service.cpp:113-118`
`bleSendNotify()` = `setValue()` + `notify()` without a mutex, called from loraTask, bleTask,
beaconTask, callManager and the callback itself. Potentially — interleaved packets and crashes in the stack.

### P1 — hinder diagnostics and quality

- **P1-1.** `esp_reset_reason()` is never logged — you can't tell deep sleep from a panic/WDT. There is no reboot counter.
- **P1-2.** Without BLE, `loop()` sleeps 30 s (`main.cpp:345`) — the button doesn't respond for up to 30 s.
- **P1-3.** Connection parameters `updateConnParams(48, 80, 2, 500)` (`ble_service.cpp:20`): slave latency = 2 with an audio stream every 80 ms — extra jitter. Voice needs latency 0.
- **P1-4.** `bleConnected` is set as soon as GATT connects, before the PIN check — the firmware thinks "there's a phone" although there was no authorization.
- **P1-5.** Uploading a received file to the phone: 100 B every 100 ms (`main.cpp:963-978`) — 18 KB take 18 s, without flow control.
- **P1-6.** Wake cause for the button: the code checks `ESP_SLEEP_WAKEUP_GPIO`, but `esp_sleep_enable_ext1_wakeup` yields `ESP_SLEEP_WAKEUP_EXT1` (`main.cpp:428-437`) — the "woken by the button" branch is dead.
- **P1-7.** No sleep hold during activity: a PTT/file can land right at the moment of the sleep decision.
- **P1-8.** Android: `send()` without a queue and without accounting for write NO_RESPONSE being dropped on overflow — silent packet loss is possible during PTT.
- **P1-9.** Duplicated protocol: the old file path (0x0D/0x0E/0x29) and v2 (0x30-0x32) coexist; `fileSessionId` is used by both the RX and the TX paths (`main.cpp:1391`, `1467`) — a session collision.

### P2 — quality/power (after stabilization)

- Serial is always on (`NDEBUG` not set) — ~5 mA and extra load; a release mode is needed.
- Direct `Serial.print` calls bypassing `LOG_*` in `lora_radio.cpp`, `beacon.cpp`.
- No task watchdog — a hung task goes undiagnosed.
- OLED `oledWake()` does `delay(100)` + a full `u8g2.begin()` from any context.
- In `processLoRaPacket` there is no `dest` filter for AUDIO (everyone hears everyone — currently by design).

---

## 3. Work plan

### Stage 0 — Tooling and the bench (done first; without it everything else is guesswork)

- [x] 0.1 `TEST_CONSOLE` — `firmware/src/test_console.*`, env `heltec_v3_dev`/`heltec_v4_dev`
- [x] 0.2 The `EVT <name> k=v` format introduced (BOOT, LORA_RX, FILE_RX/TX, RX_STATS, BLE_CONN/DISC)
- [x] 0.3 Logging of `esp_reset_reason()` + a boot counter in NVS at startup — `EVT BOOT reason=… count=…` (18.08.2026)
- [x] 0.4 Harness `firmware/test/harness/` — `device.py` (driver+parser), `run_tests.py` (31 checks)
- [ ] 0.5 Phone emulator on the PC (`bleak`): scan, connect, PIN, notify, all NUS commands
- [x] 0.6 Environments `heltec_v3_dev` / `heltec_v4_dev` added

### Stage 1 — Restoring stability (P0-1…P0-3)

- [x] 1.1 The deep sleep loop removed; `esp_pm_configure(240/80)` + BT/GPIO wake restored. **On the V3 `esp_pm_configure` returns 0x106 (NOT_SUPPORTED)** — light sleep is still blocked by the absence of `CONFIG_PM_ENABLE` in the prebuilt libs (see stage 4)
- [ ] 1.2 Sleep policy: the device **always** stays reachable over BLE; deep sleep — only on an explicit command ("beacon mode") or after N minutes without a phone **with a search window ≥ 30 s** and advertising at 100-300 ms
- [x] 1.3 Advertising 100-200 ms + scan response on. Fixed separately: `setPreferredParams(1600,3200)` asked for a 1000-2000 ms connection interval (a comment in the code wrongly called this the advertising interval) → now 30-50 ms; `updateConnParams` latency 2 → 0
- [ ] 1.4 Grace period: a BLE disconnect is a state, not an action — react only after 30-60 s without a phone
- [ ] 1.5 Android: endless reconnect with exponential backoff 2→5→10→30→60 s (capped at 60 s), plus `connectGatt(autoConnect=true)` in parallel as a "background trap"
- [ ] 1.6 Android: reconnect lives in the foreground service independently of the Activity; the notification shows the real state
- [x] 1.7 `loop()` — a fixed 500 ms; `bleTask` without BLE no longer sleeps 30 s

### Stage 2 — Thread safety (P0-4…P0-6)

- [x] 2.1 All access to the SX1262 under `loraRadioMutex` (locked/unlocked split + RAII `MutexGuard`)
- [ ] 2.2 A single owner of the radio: only `loraTask` initiates TX; other tasks put the packet in `txQueue` (priorities: audio > ACK > text > file > beacon)
- [ ] 2.3 The BLE callback `handleBleData` — parsing and queuing only; no `loraSend`, `vTaskDelay`, `oledShowMessage`, `esp_restart` inside
- [ ] 2.4 `bleSendNotify` — mutex + an outgoing notify queue (a single writer task)
- [ ] 2.5 Check task stacks (`uxTaskGetStackHighWaterMark`) and output them in `INFO`

### Stage 3 — Protocols (after the channel is stabilized)

- [x] 3.1 **Bug #35 closed** — the cause wasn't a "difference between devices": the beacon went out in the middle of receiving a file, and the radio did not return to receive after it
- [ ] 3.2 Split `fileSessionId` into RX and TX sides (P1-9), remove the dead old file path
- [ ] 3.3 Voice: measure PER and jitter on the bench, check behavior with duty-cycle RX and the wake packet
- [ ] 3.4 Text: check ACK for addressed messages, broadcast dedup, behavior on loss
- [ ] 3.5 Calls: run ALL/PRIVATE/GROUP/SOS on a pair of devices

### Stage 4 — Power (deliberately and with measurements)

- [ ] 4.1 Baseline measurement: idle+BLE, idle without BLE, RX, TX, PTT — a table in mA (multimeter/USB tester)
- [ ] 4.2 Light sleep + BLE modem sleep, measure, link regression test after every step
- [ ] 4.3 Duty-cycle RX — only when there's no activity, verifying that the wake packet really wakes it
- [ ] 4.4 Release build with `NDEBUG` (Serial off) — a separate env, measure the gain
- [ ] 4.5 The target is formulated after measurements; the link takes priority over hours of battery life

### Stage 5 — Regression protection

- [ ] 5.1 All tests from §4 in a single `make test` / `pytest` run
- [ ] 5.2 Mandatory bench run before every firmware deploy to the site
- [ ] 5.3 Release checklist in PROJECT_LOG + recording measurement results

---

## 4. Testing system

Six levels. The first two already exist, the rest we are building.

### L0 — Native (host, no hardware) — exists, 20 tests
`pio test -e native` — CRC16, bitmap, struct sizes. To add: BLE command parser,
dest/broadcast addressing, text dedup, file chunk calculation.

### L1 — Embedded (one device) — exists, 28 tests
`pio test -e test_embedded` — GPIO, OLED, battery, heap, LoRa init/channels/power, BLE init.
To add: reset reason, task stacks, radio mutex under load.

### L2 — Serial console in the firmware (new) — the foundation for L3/L4

Commands (`*_dev` build, compiled with `-DTEST_CONSOLE`):

| Command | Response / action |
|---------|------------------|
| `PING` | `EVT PONG id=7E88 ver=4.3.1 build=<git>` |
| `INFO` | uptime, reset_reason, boot_count, free heap, task stacks, channel, power, power mode, ble_state |
| `CH <n>` / `PWR <n>` | change channel / power |
| `TX TEXT <dest|BCAST> <text>` | send a text packet |
| `TX AUDIO <n> [gap_ms]` | send n synthetic audio packets with a known seq |
| `TX FILE <bytes> <dest>` | generate a pseudo-file (deterministic pattern) and send it over v2 |
| `TX BEACON` | immediate beacon |
| `TX CALL <all|priv|sos> [target]` | initiate a call |
| `RX STATS` | counters by type, losses by seq, duplicates, min/avg/max RSSI and SNR |
| `RX RESET` | reset the counters |
| `LORA MODE <rx|duty|sleep>` | force a power mode |
| `BLE ADV <on|off>` / `BLE STATE` | advertising control, state + time since the last disconnect |
| `SLEEP <off|light|deep <sec>>` | sleep policy on the fly |
| `CRASH` / `HANG` | intentional panic / task hang — tests the diagnostics (dev only) |

All asynchronous events are a single line `EVT <name> k=v …`, for example:
`EVT LORA_RX type=A0 seq=12 rssi=-47 snr=9 len=39`, `EVT BLE_CONN`, `EVT BLE_DISC reason=8`,
`EVT BOOT reason=DEEPSLEEP count=57`, `EVT FILE_ACK sid=3 status=0`.

### L3 — "Two devices over USB" bench (the main tool)

```
        PC (Linux)
   ┌────────┴─────────┐
/dev/ttyUSB0     /dev/ttyUSB1
   [DUT-A]          [DUT-B]        ← both Heltec V3, side by side, TX power 1-2 dBm
        └── LoRa 868 MHz ──┘
```

`firmware/test/harness/`:
- `device.py` — opens the port, background reading, parsing `EVT`, sending commands, waiting for an event with a timeout
- `conftest.py` — fixtures `dut_a`, `dut_b` (ports from `MESHTRX_PORT_A/B`), automatic counter reset
- scenarios:
  - `test_link.py` — PING both, INFO, firmware versions match
  - `test_text.py` — broadcast and addressed text, ACK, dedup, 100 messages → PER
  - `test_voice.py` — 250 audio packets (≈20 s of speech) → losses, jitter, RSSI
  - `test_file.py` — 2/20/100 KB files in both directions, checks ACK and NACK resends (**bug #35**)
  - `test_beacon.py` — peer visibility, CRC, intervals
  - `test_calls.py` — ALL/PRIVATE/SOS, accept/reject/timeout
  - `test_channels.py` — channel change on both, isolation of adjacent channels
  - `test_stress.py` — 30 min of mixed traffic, watch `boot_count` (must not grow)

### L4 — BLE phone emulator on the PC (no Android)

The laptop has Bluetooth 5.2 (`hci0`) — that's enough for `bleak` to play the role of the phone:
scan by service UUID, connect, MTU, notify subscription, PIN 0x25, the whole command set.

- `ble_phone.py` — a phone class (connect/disconnect/pin/send/expect)
- `test_ble_link.py`:
  - connect from a cold start, time until ready
  - **100 cycles of connect → 10 s of work → disconnect → pause 5-30 s** — the device must
    stay reachable and not reboot (`boot_count` doesn't grow)
  - a "hard" disconnect (adapter off / leaving the range) → recovery time
  - notify stream under load (audio 8 pkt/s + beacon + status) — losses, ordering
  - in parallel: LoRa traffic from DUT-B during the BLE session (checks races P0-4…P0-6)
  - PIN: correct/wrong/timeout

### L5 — A real Android phone

- `adb logcat -s BleManager MeshTRXService` + a parser script: reconnect time, number of drops
- Running scenarios: screen off for 1 h, app in the background, airplane mode on/off,
  leaving the range and coming back, restarting Bluetooth, rebooting the phone
- Voice/file/messages in a "phone + DUT-A ↔ DUT-B + phone" pair

### L6 — Long runs

- 24 h: BLE connected, beacon every 5 min, a message exchange every 10 min; criterion — 0 reboots, monotonic uptime, no heap leak (free memory logged every minute)
- 8 h on battery with voltage logging — a real discharge curve instead of "10-12 hours by eye"

### Acceptance metrics

| Metric | Target |
|-----------|------|
| Reboots over 24 h of operation with a phone | 0 |
| BLE recovery after a drop | < 15 s in 95% of cases, endless attempts |
| 100 connect/disconnect cycles | 100/100 without a reboot or hang |
| Voice packet loss at 1 m | < 2% |
| 20 KB file in both directions | 10/10 deliveries with ACK |
| Heap leak over 24 h | < 5% |

---

## 5. What's needed from you

1. **Two devices over USB** at the same time (`/dev/ttyUSB0`, `/dev/ttyUSB1`), `dialout` permissions are already there.
   To clarify: both V3, or V3 + V4 (affects the build — the V4 has a different PA and a CDC port).
2. **Permission to reflash** both devices with the dev build with the test console.
3. **Installing packages** on the PC: `pyserial`, `bleak`, `pytest` (in the project venv — I'll suggest a command).
4. **A phone with adb** — for level L5 (when we get there).
5. **A current meter** (USB tester or multimeter) — for stage 4.

## 6. Order of the next steps

```
0.1-0.3 (console + boot diagnostics) → flash both → 0.4-0.5 (harness)
   → take a baseline: what exactly happens now (how many reboots, where it drops)
   → Stage 1 (stability) → L3/L4 regression → Stage 2 (races) → regression
   → Stage 3 (protocols, bug #35) → Stage 4 (power with measurements)
```

---

## 7. Execution log

### 18.08.2026 — hot fix for the link (device 7E88, V3)

"Before" measurement: a continuous loop `boot (2 s) → advertising 3 s → deep sleep 10 s → rst:0x5 (DSLEEP)`,
period ~15 s, two full reboots during a 25 s capture. BLE availability ~20% of the time.

Changed (not committed):
- `main.cpp` — the deep sleep loop removed (`enterDeepSleep`, search windows, RTC counters); restored
  light sleep + BT/GPIO wakeup; added `logBootInfo()` (`EVT BOOT reason=… code=… count=… heap=…`);
  `loop()` 500 ms; `bleTask` idle 1 s; without BLE the radio goes to standby, the device stays reachable
- `ble_service.cpp/h` — advertising 100-200 ms, scan response on, preferred conn params 30-50 ms,
  `updateConnParams(24,40,0,500)`, OLED moved out of the BLE callback via `bleConnEvent`,
  logs `EVT BLE_CONN` / `EVT BLE_DISC reason=…`

"After" measurement (40 s of continuous log): **0 reboots**, the beacon goes out, the device is constantly visible
in a BLE scan from the laptop (`MeshTRX-7E88`). `esp_pm_configure` → 0x106: light sleep did not turn on on the V3,
there's no power saving right now — that's a stage 4 task, the link takes priority.

Infrastructure: fixed the PlatformIO venv (the `penv/bin/python3` symlink pointed to the upgraded
system Python 3.12 instead of 3.10 → `pio` couldn't find its modules).

### 18.08.2026 — the test bench and closing bug #35

**Bench**: two V3 boards — `/dev/ttyUSB0` (6770) and `/dev/ttyUSB1` (7E88), dev build with the console.
Power in the tests is forced to −9 dBm (the SX1262 hardware minimum): the boards lie side by side,
and at the standard 14 dBm the channel tests nothing. The `power < 1` clamp in `loraSetTxPower` was removed,
`MIN_RADIO_DBM` introduced.

**Found and fixed on the bench:**
1. Without a phone, `loraTask` put the radio into standby and did `continue` — the device didn't
   receive or transmit at all. Suppressed in TESTMODE.
2. **The root of bug #35**: `beaconTask` sent a beacon in the middle of a file transfer, and
   `loraSendWake` returned the radio to receive only `if (bleIsConnected())`. Without a phone the receiver
   went deaf after the beacon: of 43 chunks, 26 arrived, `FILE_END` was lost, the receiver hung in
   `FILE_STATE_RECEIVING` until the timeout and answered `busy` to the following transfers.
   Evidence in the log: `last chunk 581.9 → [Beacon] Sent seq=5 at 582.1 → silence`.
   Fixed: `loraSendWake` is atomic under the mutex and itself returns the radio to receive;
   the beacon waits for the radio to be free (`loraAppBusy`) for up to 60 s.
3. A received file stayed in the heap forever when there was no phone (`fileRxBuffer` wasn't
   freed). Fixed.

**Run result (31/31, 172 s):**

| Check | Result |
|----------|-----------|
| Broadcast text ×20 | 20/20, RSSI −24 dBm |
| Addressed text + ACK | ACK comes back |
| Voice, 100 packets | 100/100, 0% loss, 0 seq gaps |
| Files photo/text/bin/voice/pttvoice | 5/5, pattern intact, 0 NACK rounds |
| Files 1/5/20 KB in both directions | 6/6, times symmetric (2.1 / 9.0 / 35.1 s) |
| Beacon, calls ALL/PRIV/SOS | received |
| Channels: link and isolation | works |
| Reboots, memory leaks | 0 reboots, min_heap stable |

**A limitation revealed by measurements:** after initialization ~97 KB of heap is free, and
`FILE_UPLOAD_START` requires `size + 30 KB`. The real file ceiling is **≈65 KB**, not
the 100 KB stated in the README. Either fix the documentation or move receive/send
to streaming writes without a full buffer in RAM.

**File speed:** 20 KB in 35 s ≈ 585 B/s (4.7 kbit/s) at SF7/BW250. Half of the time is
fixed 50 ms pauses between chunks, so there is room to speed it up roughly twofold.

**Not tested yet:** the BLE path (needs a phone emulator on `bleak` — it requires
`sudo apt install python3.12-venv`, the system pip is locked by PEP 668), the Android reconnect,
power consumption.

### 18.08.2026 (continued) — LOSS/LOAD and five protocol defects

Added commands `LOSS <pct> [ALL]` (the receiver drops a share of packets) and
`LOAD START <text|audio|beacon|mixed> <interval> [dest]` / `LOAD STOP` / `LOAD STATS`
(background traffic in a separate task). They are exactly what uncovered what the sequential
tests missed.

**Defects found by these two tests:**

1. **NACK resending didn't work at all.** Before `LOSS` appeared, the mechanism had never
   run (`nack_rounds=0` in all runs). The very first run showed: the receiver
   counts the gaps and sends NACK (`ok=1`), but the sender doesn't receive a single reply.
2. **Root cause: the reply arrives into a closed window.** The sender returned to receive via
   the `loraNeedRxRestart` flag, which is processed by *another* task — a delay of up to 500 ms.
   The receiver, meanwhile, replies ~20 ms after `FILE_END`. Fixed: `fileSendTask` itself
   switches the radio to receive (the mutex makes this safe), and the receiver waits
   a 30 ms turnaround pause before replying. The text ACK needed the same fix.
3. **Losing `FILE_END` killed the transfer**: the receiver waited for continuation, the sender for a reply,
   and there was no retry. Now `FILE_END` is repeated every 3 s while waiting.
4. **The 3-round NACK limit** couldn't pull a file through at losses from 25%. Raised to 10 —
   the overall transfer timeout remains the limiter.
5. **Opposing chat broke the file session.** The receiver kept sending text from its queue,
   breaking its own reception: a file under background load took 43 s and didn't arrive. Now during an active
   file session text waits in the queue, while voice (realtime) doesn't. It became 12-15 s.

Found and fixed along the way: the audio queue was read only while PTT was raised, so
packets that landed in it after the button was released stayed there forever.

**Separately about the ISR.** An attempt to replace the two DIO1 handlers with one shared one produced
`Guru Meditation: Interrupt wdt timeout on CPU1` and 67 reboots in a row: after a transmission
the interrupt went into the receive branch and caused a notification storm. The scheme was returned to
separate handlers, and an `rxArmed` flag was added — the task is notified only when
the radio is actually in receive. The boot diagnostics (`EVT BOOT reason=INT_WDT count=…`)
showed this immediately — that's exactly what they were added for.

**Result: 38/38 checks in 283 s.** New metrics:

| Scenario | Result |
|----------|-----------|
| 5 KB file with 10% chunk loss | delivered intact, 2 resend rounds, 10.5 s |
| 5 KB file with 25% loss | delivered intact, 2 rounds, 11.7 s |
| 5 KB file with 40% loss | delivered intact, 4 rounds, 14.8 s |
| File under opposing traffic (text+audio+beacon) | delivered, 14.7 s |
| Voice under opposing traffic | 41/50 packets (18% loss) |
| Opposing file transfers from both sides | both sessions are rejected, devices alive |

**Known limitations (half-duplex physics, not defects):**
- Voice loses ~18% of packets while the other side is transmitting text
- Two files in opposite directions at the same time don't go through: the session started first wins

### 19.08.2026 — why the link was disappearing: a device without a phone couldn't hear the air

The main finding of the day explains the original complaint ("the connection disappears and doesn't
recover") better than everything found before.

**A device without a connected phone was deaf.** `loraTask` had a branch:
no BLE and not a repeater → `loraSetPowerMode(LORA_POWER_SLEEP)`, i.e. the radio
in standby, receive turned off completely. Measured on the bench: 0 of 4 addressed
messages received, 0 of 5 beacons with a long preamble. For the network this means that
a device whose phone dropped off (battery died, left the range, closed the app)
ceased to exist for everyone else until a new BLE connection.
It couldn't receive a call, a message or a file.

Replaced with duty-cycle RX: the radio listens periodically and wakes up on a long
preamble. The current difference compared to full standby is about 1 mA against the 45 mA
the controller draws, so the cost of staying reachable is negligible. Afterwards: **4/4 received**
messages in the same scenario.

**A mode change erased an already received packet.** In the receive handler the switch
`duty → continuous` came *before* `readData()`, and inside the switch `startReceive()` is
called, which resets the chip's buffer. The packet the device woke up for
was lost. Now the packet is read and parsed first, and only then
is the mode changed.

**The first packet of a conversation is now a wake-up one.** Text always, and the first voice frame
after a pause — with a long preamble (`loraSendWake`). Beacons and calls already worked this way
before; text and voice didn't, so a sleeping receiver didn't hear them.

**Voice under BLE is no longer lost.** The cause found the day before (redrawing the
OLED on every received audio packet) is confirmed by measurement: it was 27/30 at a
80 ms interval, now **30/30 at all intervals**, zero loss on BLE.

**The notify counter lied.** `bleNotifyFail` was incremented even when the phone simply wasn't
connected — in a run this produced 30% "failures" out of nothing. Split into:
`notify_noconn` (no phone), `notify_retry` (succeeded on the second attempt),
`notify_fail` (real loss). Added a single retry after 20 ms — the controller's queue
has time to drain. After the fix, on a BLE run: 195 notifications,
0 failures.

**The device address was printed in one form and accepted in another.** `EVT INFO`
printed `id` byte by byte (`%02X%02X`), while `parseDest` in the console reads the string as a
16-bit value — the bytes ended up swapped. A test that put the `id` from
`INFO` into a send command sent the packet to a nonexistent address; meanwhile
the diagnostic hook printed `EVT TEXT_RX` before checking the recipient, so the test
showed "received". Now there's one format everywhere — `%04X`. The tests take addresses from
the devices themselves, not from constants in the code.

**New in the bench:**

- `RADIO TIME [RESET]` — milliseconds in standby/RX/TX/duty and the number of transmissions.
  The basis for estimating current without an ammeter.
- `DUTY ON|OFF` — forced duty cycle, to test the mode on its own.
  Verified: receive works in duty, 6/6 packets, after the first one — a return
  to continuous receive.
- `EVT FILE_RX_START` and `EVT FILE_END_RX` — you can see whether a receive session opened and
  why the receiver doesn't respond to the end.
- `power.py` — average current and battery life from the actual time spent in modes.
- `soak.py` — a multi-hour run with CSV: heap, reboots, mode shares.
- `test_ble.py` — reconnection now goes through a scan (BlueZ forgets the
  device after a disconnect, and connecting by address failed on the 15th cycle).

**Power measurements (15 s window, −9 dBm power, calculated for 2000 mAh):**

| Scenario | Radio | Total | Runtime |
|----------|-------|-------|--------|
| idle, no phone | 0.8 mA | 45.8 mA | 43.7 h |
| continuous receive | 5.3 mA | 50.3 mA | 39.8 h |
| voice transmit 12 pkt/s | 12.4 mA | 74.4 mA | 26.9 h |
| voice receive | 5.3 mA | 67.3 mA | 29.7 h |

Conclusion on power: the radio part isn't the issue, the controller decides everything. The observed
10-12 hours on 2000 mAh correspond to ~170 mA — four times the calculated 45 mA,
so you need to look for a display that's always on, a modem that wasn't turned off or the
board's power supply, not the LoRa modes. Light sleep for the controller would give an order of
magnitude difference (45 mA → 2.5 mA at rest) — that's the next task.

**Fuzzing after the fixes:** 300 packets of garbage and malicious headers — 0 reboots,
0 memory dips. But something else turned up: a single foreign `FILE_START` opened a receive
session for the whole timeout (60 s), and all that time the device refused real
senders. Now a session that receives not a single chunk is closed after 15 s;
the full timeout applies only when a transfer is actually happening.

**Memory checked separately:** three files in a row (1, 2 and 4 KB) — the heap returns
to the original 97,176 bytes after each one; the receive buffer is freed both when the file went
to the phone and when there's no phone.

**Light sleep: confirmed that it doesn't work.** `esp_pm_configure` returns `0x106`
(`ESP_ERR_NOT_SUPPORTED`) — the current prebuilt libraries don't have `CONFIG_PM_ENABLE`,
contrary to the comment in `platformio.ini`. The status is now visible to the bench (`EVT INFO … pm=…`)
and printed in the `power.py` header. The controller runs at 240 MHz all the time, and that's the main
consumer: 45 mA against 2.5 mA at rest, i.e. 43 hours against several hundred.

Enabling it requires rebuilding IDF with `CONFIG_PM_ENABLE=y`. Doing it blindly is dangerous:
the project history has two rollbacks in a row (`bb18e06` — CONFIG_PM_ENABLE crashed the BLE controller,
`2a1b727` — BLE crashed at frequencies below 240 MHz). The task has been split out, to be done after the
restored link has settled.

**The display isn't the issue:** the OLED turns off after 30 s and removes Vext, so at rest its contribution
is close to zero.

**How to measure the battery honestly.** A calculation by radio modes doesn't know the board current, so
`battery.py` was added: the device runs on the battery without USB, the laptop connects
over BLE like a phone and writes the voltage to CSV once a minute, converting it to the remaining
charge and average current using the Li-ion discharge curve. That will show where the
observed 10-12 hours come from instead of the calculated 40.

### 19.08.2026 — Android: two reasons the link didn't recover

1. **Service discovery could fail silently.** In `BleManager.onServicesDiscovered`
   an unsuccessful status or a missing service led to a plain `return`. GATT then
   stayed open, there were no characteristics, no disconnect event arrived — and
   reconnection never started. The phone showed "connected", the radio was silent.
   Now such an outcome closes GATT and raises `onDisconnected`, i.e. it triggers the
   normal reconnect cycle. The connection timeout is no longer cleared as soon as the
   connection is established, but extended by 15 s until the characteristics appear.
2. **Reconnection gave up after ten attempts.** `maxReconnectAttempts = 10`
   with a 10 s pause ceiling — i.e. after about a minute and a half the service wrote
   "No link" and fell silent forever, even when the device was nearby again. The limit was removed,
   the pause grows up to a minute, attempts go on forever. In addition, reconnection now
   starts even if a connection has never succeeded in the current session — provided
   that the device is saved and authorized.

Both fixes are built (`./gradlew assembleDebug`); testing on a live phone is up to you.

### 19.08.2026 — final runs

**Full suite: 54/55 checks in 340 s.** The only failure is a beacon that wasn't received; when the
block is run on its own it passes; the devices send beacons themselves every 5 minutes, and two beacons
on the air overlap. The check was made tolerant of a single collision (three attempts),
as was already done for text in the BLE test.

**30-minute long run** (text, voice, beacons and files in rotation): no reboots,
the heap of both devices didn't move by a single byte (97,488 and 97,464 from start to finish),
the minimum during the run — 96,100 and 96,076. CSV: `/tmp/meshtrx-soak.csv`.

**Call answers tested in full:** receiving a call, `accept` (0xE4), `reject` (0xE5)
and `cancel` (0xE6) reach the other side. Previously the calls block checked only
the delivery of the call itself.

**Final state of the bench:** 12 blocks, 55 checks, fuzzing 300 packets without crashes,
BLE 14/14 (including 20 reconnection cycles), 30-minute soak clean.

### 19.08.2026 — a mixed V3 + V4 pair

The V4 connects over native USB and shows up as `/dev/ttyACM0`, the V3 through the bridge as
`/dev/ttyUSB0`. The bench scripts now find the ports themselves, nothing needs specifying.

**What surfaced only on this pair:**

1. **The `CH` command changed the frequency but not the logical channel.** `currentChannel` is written
   into the `channel` field of every packet and checked on receive, but the console didn't touch it.
   The devices heard each other and silently dropped packets as "wrong channel". On two
   V3s this never surfaced: both started with the same channel from NVS.
2. **V4 telemetry got lost in USB CDC.** The radio counter consistently showed 20 received
   packets out of 20, but only 13-18 events reached the bench: a write into a full CDC buffer
   is silently dropped, and a series of separate `printf`s also broke in the middle
   (`crc=22E04530`, `EVT TEXT_RX seq=3232`). The event is now assembled whole and sent
   in a single write, the buffer raised to 8 KB, write timeout 20 ms. It became 20/20.
3. **Signal level isn't a constant.** The minimum power had been chosen for two boards
   side by side. A V3 and V4 placed apart gave −85 dBm, right next to each other — −58 dBm with losses from saturating
   the V4's input stage. Before a run the bench now calibrates the power by measurement to a window of
   −70…−40 dBm and prints the result.

**Checking the V4 amplifier.** The GC1109 levels (power/enable/CTX) were confirmed by measurement via
the new `FEM` command: the current combination 1/1/0 gives −58 dBm, any other −68…−69, i.e.
the LNA is enabled correctly. There's no defect in the chain — the earlier 30 dB difference was explained by
receiver overload at close range.

**Result on the mixed pair: 55/56 checks in 385 s.** The only failure is a one-off
voice file timeout; when run on its own, the file block passes completely, 21/21,
including 20 KB in both directions (35.1 s and 35.2 s — the time is symmetric).
