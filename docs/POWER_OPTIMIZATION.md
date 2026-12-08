# MeshTRX — Power Optimization

> Date: 2026-04-04 (updated)
> Platform: Heltec WiFi LoRa 32 V3/V4 (ESP32-S3 + SX1262)
> Firmware: RadioLib + NimBLE + FreeRTOS

---

## 1. Original power consumption (before optimizations)

| Component | Consumption | Note |
|-----------|------------|------------|
| ESP32-S3 CPU (240 MHz, busy polling) | 30-50 mA | Two cores, polling loops 1 ms/50 ms |
| LoRa SX1262 in continuous RX | 5-6 mA | `radio.startReceive()` continuously |
| BLE NimBLE (advertising) | 5-10 mA | Always, never stops |
| BLE NimBLE (connected, 12 ms interval) | 10-15 mA | Aggressive conn interval |
| OLED (sleeping, Vext powered) | 1-5 mA | GPIO36 was never switched off |
| Serial UART (idle) | 5-10 mA | 115200 baud, always on |
| **Total idle (BLE connected)** | **~70-130 mA** | |

---

## 2. Implemented optimizations

### 2.1 Event-driven LoRa task (saves 15-30 mA) ✅

Replaced 1 ms busy polling with `ulTaskNotifyTake()` — the task sleeps until the DIO1 interrupt:
```cpp
// ISR: wakes loraTask via vTaskNotifyGiveFromISR()
// loraTask: ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(50))
```
With PTT active the timeout is 5 ms (for the TX queue), otherwise 50 ms.

Files: `main.cpp`, `lora_radio.cpp`

### 2.2 BLE tuning (saves 7-12 mA) ✅

- Connection interval: 12 ms/12 ms → **60 ms/100 ms**
- Slave latency: 0 → **2** (skips 2 events)
- Supervision timeout: 200 ms → **500 ms**
- Advertising: scan response **disabled**, interval increased (100-200 ms)
- TX power: P9 → **P6** (+6 dBm instead of +9 dBm)

File: `ble_service.cpp`

### 2.3 OLED Vext full power-off (saves 1-5 mA) ✅

On sleep: `digitalWrite(36, HIGH)` — completely removes OLED power via Vext.
On wake: `digitalWrite(36, LOW)` + 50 ms delay before initializing the display.
Timeout: 30 seconds without activity → the screen turns off.

File: `oled_display.cpp`

### 2.4 Conditional Serial (saves 5-10 mA) ✅

`Serial.begin()` is wrapped in `#ifndef NDEBUG`. Macros in `debug.h`:
- `LOG_D(msg)` → `Serial.println(msg)` or `((void)0)`
- `LOG_F(fmt, ...)` → `Serial.printf(...)` or `((void)0)`

For release: uncomment `-DNDEBUG` in `platformio.ini`.

Files: `debug.h`, `main.cpp`

### 2.5 Main loop delay (saves 3-5 mA) ✅

`delay(50)` → `delay(200)` — the button responds within 200 ms (acceptable).

File: `main.cpp`

### 2.6 LoRa sleep when BLE is absent (saves ~5 mA) ✅

When BLE is not connected (and not a repeater):
- LoRa goes to SLEEP (~0.001 mA)
- Beacon TX continues to be sent every 5 min (the radio wakes for ~50 ms)
- When BLE connects — immediate switch to continuous RX

The repeater is **excluded** — always in continuous RX.

Files: `main.cpp`, `lora_radio.cpp`

### 2.7 Long 32-symbol preamble ✅

All packets are sent with a 32-symbol preamble (was 8). Adds ~12 ms to airtime — negligible.
Ensures reliable reception by any device, including those using duty-cycle RX.

```cpp
#define LORA_PREAMBLE  32  // was 8
```

File: `lora_radio.h`

### 2.8 GC1109 PA control for the V4 (saves ~5-10 mA) ✅

On the V4 with the GC1109 PA, full PA power control via GPIO7 was added:

| State | GPIO7 (power) | GPIO2 (enable) | GPIO46 (CTX) | PA consumption |
|-----------|:---:|:---:|:---:|---|
| **RX** (BLE connected) | HIGH | HIGH | LOW | ~5-10 mA |
| **TX** | HIGH | HIGH | HIGH | ~200-400 mA |
| **SLEEP** (BLE off) | LOW | LOW | LOW | ~0 mA |
| **Beacon TX** (from sleep) | HIGH→LOW | HIGH→LOW | LOW→HIGH→LOW | briefly |

```cpp
// lora_radio.h
#define PA_FEM_POWER 7   // PA power
#define PA_FEM_EN    2   // enable (CSD)
#define PA_FEM_CTX   46  // TX/RX switch (CTX)

// lora_radio.cpp
void loraPaEnable()  { GPIO7=HIGH, GPIO2=HIGH, GPIO46=LOW }
void loraPaDisable() { GPIO46=LOW, GPIO2=LOW, GPIO7=LOW }
```

The PA automatically:
- Turns on when switching to CONTINUOUS_RX
- Turns off when switching to SLEEP
- Turns on temporarily for beacon TX from sleep

Files: `lora_radio.h`, `lora_radio.cpp`

---

## 3. LoRa power management state machine

```
┌─────────────────────────────────┐
│  BLE DISCONNECTED               │
│  (not a repeater)               │
│                                 │
│  LoRa: SLEEP (~0 mA)            │
│  PA: OFF (V4)                   │
│  Beacon TX: every 5 min         │
│  loraTask: sleeps 1 s           │
└────────────┬────────────────────┘
             │ BLE connected
             ▼
┌─────────────────────────────────┐
│  BLE CONNECTED                  │
│                                 │
│  LoRa: CONTINUOUS RX (~5 mA)    │
│  PA: ON (V4)                    │
│  Full receive/transmit          │
└────────────┬────────────────────┘
             │ BLE disconnected
             ▼
             └──→ Back to SLEEP

┌─────────────────────────────────┐
│  REPEATER                       │
│                                 │
│  LoRa: CONTINUOUS RX (always)   │
│  PA: ON (V4, always)            │
│  WiFi AP: on                    │
│  Independent of BLE             │
└─────────────────────────────────┘
```

---

## 4. Resulting power consumption

### V3 (no PA)

| Mode | Consumption | Runtime on 1200 mAh |
|-------|------------|-------------------|
| BLE connected, idle | ~20-28 mA | **43-60 hours** |
| BLE connected, voice | ~80-120 mA | ~10-15 hours |
| BLE disconnected (beacon-only) | ~6-10 mA | **120-200 hours** |
| Repeater idle | ~25-35 mA | ~34-48 hours |

### V4 (with GC1109 PA)

| Mode | Consumption | Runtime on 1200 mAh |
|-------|------------|-------------------|
| BLE connected, idle (PA on) | ~25-38 mA | **32-48 hours** |
| BLE connected, TX 28 dBm | ~300-400 mA | ~3-4 hours continuous |
| BLE disconnected (PA off) | ~6-10 mA | **120-200 hours** |
| Repeater idle (PA on) | ~30-45 mA | ~27-40 hours |

### Compared with the original

| Metric | Before optimization | After | Improvement |
|---------|---------------|-------|-----------|
| Idle (BLE connected) | ~70-130 mA | ~20-28 mA | **4-5x** |
| BLE disconnected | ~70-130 mA (everything on) | ~6-10 mA | **10-15x** |
| Idle runtime on 1200 mAh | ~9-17 hours | ~43-60 hours | **3-4x** |

---

## 5. Not implemented (left for the future)

### 5.1 LoRa RX Duty Cycle (SX1262 hardware)

The API is implemented (`loraSetPowerMode(LORA_POWER_DUTY_CYCLE_RX)`) but **not enabled**.
Reason: all packets use the same 32-symbol preamble, and duty cycle gives no extra savings
with the current architecture (BLE disconnected → sleep, BLE connected → continuous RX).

It may be useful in the future for a "standalone repeater without WiFi" mode —
listening to LoRa with duty cycle instead of continuous RX.

### 5.2 ESP32-S3 Light Sleep

The ESP32-S3 can enter light sleep between tasks (~0.8 mA CPU).
Requires changing the FreeRTOS task architecture — tickless idle mode.
Potential savings: ~5-10 mA more.

### 5.3 NDEBUG release build

`-DNDEBUG` in platformio.ini is **commented out** for easier debugging.
Uncomment for production: saves ~5-10 mA (Serial UART off).

### 5.4 Dynamic TX power

Lower TX power when RSSI is good (nearby devices).
Potential TX savings: 50-200 mA on every packet.

---

## 6. Firmware files (touched by the optimization)

| File | Changes |
|------|-----------|
| `debug.h` | New — LOG_D/LOG_F macros with NDEBUG |
| `main.cpp` | Event-driven loraTask, BLE sleep logic, conditional Serial |
| `lora_radio.h` | PA_FEM_POWER pin, LoRaPowerMode enum, loraPaEnable/Disable |
| `lora_radio.cpp` | Task notification ISR, power mode switching, PA management |
| `ble_service.cpp` | Conn interval, advertising, TX power |
| `oled_display.cpp` | Vext GPIO36 full power cut |
| `beacon.cpp` | loraSendWake() for the beacon |
| `call_manager.cpp` | loraSendWake() for calls |
