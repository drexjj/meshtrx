# Task: File protocol v2 — buffering on the ESP32

> Status: PLAN
> Priority: HIGH
> Estimate: ~4-6 hours of development
> Reason: the current protocol loses ~30% of chunks, NACK/retry is unreliable

---

## Problem

Current protocol: the phone sends chunks over BLE → the ESP32 immediately relays them over LoRa.
- The phone has no control over LoRa timing
- ~30% chunk loss even at close range
- FILE_END/NACK is unreliable
- No retry at the ESP32 level

## Solution

The file is first loaded completely into ESP32 RAM (~230 KB free), then the ESP32 itself manages sending over LoRa with retry.

---

## Architecture

### Sender

```
Phone                      ESP32 sender                 LoRa
   │                            │                        │
   │── BLE: FILE_UPLOAD ──────>│                        │
   │   (header + data)          │ store in RAM           │
   │                            │ busy = true            │
   │<── BLE: UPLOAD_ACK ──────│                        │
   │   (accepted, starting)     │                        │
   │                            │── FILE_START ────────>│
   │                            │── CHUNK 0 ───────────>│
   │                            │── CHUNK 1 ───────────>│
   │                            │── ... ───────────────>│
   │                            │── FILE_END ──────────>│
   │                            │                        │
   │                            │<── ACK ──────────────│ everything received
   │<── BLE: DELIVERED ───────│                        │
   │                            │ busy = false           │
   │                            │                        │
   │                            │<── NACK [5,12,99] ───│ gaps
   │                            │── CHUNK 5 ───────────>│
   │                            │── CHUNK 12 ──────────>│
   │                            │── CHUNK 99 ──────────>│
   │                            │── FILE_END ──────────>│
   │                            │<── ACK ──────────────│
   │<── BLE: DELIVERED ───────│                        │
   │                            │ busy = false           │
```

### Receiver

```
LoRa                      ESP32 receiver               Phone
  │                            │                        │
  │── FILE_START ────────────>│                        │
  │                            │ allocate buffer        │
  │                            │ 60 s timer             │
  │── CHUNK 0 ───────────────>│ bitmap[0] = 1          │
  │── CHUNK 1 ───────────────>│ bitmap[1] = 1          │
  │── ... ───────────────────>│                        │
  │── FILE_END ──────────────>│                        │
  │                            │ check bitmap           │
  │                            │ all present?           │
  │                            │  ├─ YES: ACK          │
  │<── ACK ──────────────────│                        │
  │                            │── BLE: FILE_RECV ────>│
  │                            │   (header + data)      │
  │                            │                        │
  │                            │  └─ NO: NACK         │
  │<── NACK [5,12,99] ──────│                        │
  │── CHUNK 5 ───────────────>│ retried chunks         │
  │── CHUNK 12 ──────────────>│                        │
  │── CHUNK 99 ──────────────>│                        │
  │── FILE_END ──────────────>│                        │
  │                            │ check again            │
  │                            │ ... (max 3 NACKs)      │
```

---

## Implementation stages

### Stage 1: BLE protocol for uploading a file to the ESP32

**Firmware (main.cpp, ble_service.h):**

New BLE commands:
```
0x30 = FILE_UPLOAD_START  (phone→ESP): file header
       Format: cmd(1) + file_type(1) + dest_mac(2) + total_size(4) + name(20) = 28 bytes

0x31 = FILE_UPLOAD_DATA   (phone→ESP): file data chunk
       Format: cmd(1) + data(up to 120 bytes)

0x32 = FILE_UPLOAD_STATUS (ESP→phone): upload/send status
       Format: cmd(1) + status(1) + progress(2)
       status: 0=ACCEPTED, 1=BUSY, 2=SENDING, 3=DELIVERED, 4=FAILED, 5=NO_MEMORY
```

**Android (MeshTRXService.kt):**
- `sendFile()` → upload the file to the ESP32 in BLE chunks (120 bytes, no LoRa)
- Wait for UPLOAD_STATUS = ACCEPTED
- Show the status "Uploading to module..."
- Wait for UPLOAD_STATUS = DELIVERED or FAILED (timeout configurable, 60 s by default)

**Tasks:**
- [ ] Add BLE commands 0x30, 0x31, 0x32 to ble_service.h
- [ ] Handle FILE_UPLOAD_START in handleBleData — allocate the buffer
- [ ] Handle FILE_UPLOAD_DATA — copy into the buffer
- [ ] Send FILE_UPLOAD_STATUS back to the phone
- [ ] Android: rewrite sendFile() for the new protocol
- [ ] Android: UI status "Uploading to module..." → "Sending..." → "Delivered"/"Error"

### Stage 2: LoRa sending from the ESP32 buffer

**Firmware (main.cpp):**

New FreeRTOS task `fileSendTask`:
```cpp
void fileSendTask(void* param) {
    while (true) {
        // Wait for the signal that the file is loaded
        ulTaskNotifyTake(pdTRUE, portMAX_DELAY);
        
        // Send FILE_START (long preamble)
        loraSendWake(FILE_START_packet);
        
        // Send all chunks with a 50 ms pause
        for (int i = 0; i < totalChunks; i++) {
            loraSend(chunk[i]);
            vTaskDelay(pdMS_TO_TICKS(50));
        }
        
        // Send FILE_END
        loraSend(FILE_END_packet);
        
        // Wait for ACK/NACK (5 s timeout)
        // On NACK — resend the missing chunks, max 3 rounds
        // On ACK or timeout (configurable, 60 s by default) — notify the phone
    }
}
```

**Tasks:**
- [ ] Create fileSendTask (Core 0, priority 3)
- [ ] Buffer: `uint8_t* fileTxBuffer` + metadata (size, chunks, dest, type, name)
- [ ] `fileTxBusy` flag — blocks new uploads
- [ ] Send chunks from RAM with a 50 ms pause
- [ ] FILE_END after the last chunk
- [ ] Handle ACK → DELIVERED → notify the phone
- [ ] Handle NACK → resend the missing chunks (max 3 rounds)
- [ ] 60 s timeout → FAILED → notify the phone, free the buffer

### Stage 3: Receiver — assembly and retry

**Firmware (main.cpp):**

The receiver already partly works (bitmap, NACK). To finish:

**Tasks:**
- [ ] 60 s timer from the first chunk
- [ ] After FILE_END: if there are gaps → NACK (max 50 indices)
- [ ] Max 3 NACK rounds
- [ ] After ACK: pass the file to the phone over BLE (as now)
- [ ] On timeout: free the buffer, drop the file
- [ ] Do not accept a new FILE_START until the current one is finished

### Stage 4: Collisions (receiving + sending at the same time)

**Rule: receiving takes priority.**

```
State             │ Command          │ Result
──────────────────┼──────────────────┼────────────────────
IDLE              │ Upload from phone│ Accept, start sending
IDLE              │ FILE_START LoRa  │ Accept, start receiving
SENDING           │ Upload from phone│ Reject: BUSY
SENDING           │ FILE_START LoRa  │ Ignore (we are TX)
RECEIVING         │ Upload from phone│ Reject: BUSY
RECEIVING         │ FILE_START LoRa  │ Ignore (already receiving)
```

**Tasks:**
- [ ] Single state: `FILE_STATE_IDLE / UPLOADING / SENDING / RECEIVING`
- [ ] Check the state on FILE_UPLOAD_START → BUSY if not IDLE
- [ ] Check the state on LoRa FILE_START → ignore if not IDLE
- [ ] Collision tests

### Stage 5: Limits and protection

**Tasks:**
- [ ] Maximum file size: 200 KB (leave 30 KB for stack/heap)
- [ ] Check free heap before allocating: `ESP.getFreeHeap() > fileSize + 30000`
- [ ] Reject the file if memory is low: UPLOAD_STATUS = NO_MEMORY
- [ ] Free the buffer right after ACK/FAIL/timeout
- [ ] Watchdog: do not block the main loop for more than 100 ms

---

## Settings

The file transfer timeout is controlled through settings:

**Firmware (NVS):**
```cpp
// settings namespace
file_timeout_sec = 60  // 60 s by default, range 30-180
```

**Android (Settings JSON):**
```json
{"file_timeout": 60}
```

**Android UI (SettingsFragment):**
- Slider "File transfer timeout" — 30/60/90/120/180 s
- Hint: "Increase for a poor link or large files"
- Sent to the ESP32 via SET_SETTINGS JSON
- Saved locally in SharedPreferences

**Tasks:**
- [ ] Firmware: load `file_timeout_sec` from NVS in loadSettings()
- [ ] Firmware: handle `file_timeout` in SET_SETTINGS JSON
- [ ] Android: SettingsFragment — timeout slider/spinner
- [ ] Android: send it in the JSON when saving settings
- [ ] Firmware: use the value instead of the hardcoded 60 s

---

## Compatibility

- Old BLE commands FILE_START (0x0D) / FILE_CHUNK (0x0E) — **remove** after the switch
- LoRa packets FILE_START / FILE_CHUNK / FILE_END / FILE_ACK — **unchanged**
- Android: only MeshTRXService.sendFile() changes, the UI is not touched

## Files to change

### Firmware:
- `ble_service.h` — new commands 0x30-0x32
- `main.cpp` — handleBleData: FILE_UPLOAD_START/DATA, fileSendTask, state machine
- `lora_radio.h/cpp` — no changes (loraSend/loraSendWake are already ready)

### Android:
- `BleManager.kt` — new CMD constants
- `MeshTRXService.kt` — rewrite sendFile(), handle UPLOAD_STATUS
- `FilesFragment.kt` — UI statuses (uploading/sending/delivered)
- `VoiceFragment.kt` — PTT voice also through the new protocol (sendFile with type 0x05)
- `MessagesFragment.kt` — voice messages too (type 0x04)

---

## Success metrics

- [ ] A 25 KB file is delivered in 95%+ of cases (now ~0%)
- [ ] Delivery time for 25 KB: < 45 s (206 chunks × 50 ms + retry)
- [ ] The timeout fires correctly on both sides
- [ ] A collision during simultaneous sending is handled without a crash
- [ ] Voice messages (up to 4 KB) are delivered in < 10 s
