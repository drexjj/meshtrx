# Task: Migrate NimBLE to IDF 5.x (pioarduino)

> Status: PLAN
> Priority: HIGH
> Goal: unblock CPU scaling + light sleep → 4-5 days on 1200 mAh
> Estimate: 4-6 hours

---

## Problem

The BLE controller on the ESP32-S3 (Arduino 2.x, NimBLE-Arduino 1.4) requires 240 MHz.
Any CPU frequency reduction or enabling PM crashes BLE (Guru Meditation LoadProhibited).
This blocks:
- setCpuFrequencyMhz(160/80) — saves ~20-30 mA
- CONFIG_PM_ENABLE + tickless idle — auto light sleep
- BLE modem sleep — the CPU sleeps between BLE events

## Solution

Migrate to pioarduino (Arduino 3.x + ESP-IDF 5.x) with an updated NimBLE.
pioarduino without custom_sdkconfig already builds and runs (verified).
NimBLE-Arduino 2.x supports BLE modem sleep natively.

---

## Stages

### Stage 1: Preparation (no hardware)

- [ ] Study the NimBLE-Arduino 2.x API changes: https://github.com/h2zero/NimBLE-Arduino/blob/release/2.x/Migration_guide.md
- [ ] List all changes needed in ble_service.cpp
- [ ] Check RadioLib 6.4, U8g2, ArduinoJson compatibility with pioarduino

### Stage 2: Migrate platformio.ini

- [ ] Switch the platform to pioarduino
- [ ] Update NimBLE-Arduino to 2.x: `h2zero/NimBLE-Arduino @ ^2.0.0`
- [ ] Add custom_sdkconfig for PM:
  ```
  CONFIG_PM_ENABLE=y
  CONFIG_FREERTOS_USE_TICKLESS_IDLE=y
  CONFIG_BT_CTRL_MODEM_SLEEP=y
  CONFIG_BT_CTRL_MODEM_SLEEP_MODE_1=y
  CONFIG_BT_CTRL_LPCLK_SEL_MAIN_XTAL=y
  CONFIG_BT_CTRL_MAIN_XTAL_PU_DURING_LIGHT_SLEEP=y
  CONFIG_ESP_PHY_MAC_BB_PD=y
  ```

### Stage 3: Adapt ble_service.cpp

Known NimBLE 1.4 → 2.x API changes:

```cpp
// Power
NimBLEDevice::setPower(ESP_PWR_LVL_P6);  →  NimBLEDevice::setPower(6);

// Advertising
pAdvertising->setScanResponse(false);     →  pAdvertising->enableScanResponse(false);
pAdvertising->setMinPreferred(160);       →  (remove — or setPreferredParams)

// Callbacks — signatures may have changed
// Check: onConnect, onDisconnect, onMTUChange, onWrite
```

File: `firmware/src/ble_service.cpp` (~100 lines)

- [ ] Update setPower
- [ ] Update the Advertising API
- [ ] Update callback signatures (if changed)
- [ ] Check MTU handling
- [ ] Check setValue/notify

### Stage 4: Power management code

- [ ] Add esp_pm_configure() in setupPowerManagement()
- [ ] Add esp_sleep_enable_bt_wakeup()
- [ ] Add GPIO wakeup for DIO1 and the USER button
- [ ] Add PM locks for PTT and file transfer
- [ ] Optional: setCpuFrequencyMhz(160) at initialization

### Stage 5: Testing

**Automated (47 tests):**
- [ ] `pio test -e native` — 20 tests (CRC, bitmap, packet sizes)
- [ ] `pio test -e test_embedded` — 28 tests (hardware init, LoRa, BLE, OLED, GPIO)

**Manual:**
- [ ] BLE connection from the phone
- [ ] BLE does not drop when idle
- [ ] PTT voice works
- [ ] Text messages
- [ ] File transfer (File Transfer v2)
- [ ] Calls (ALL, PRIVATE)
- [ ] Beacon is visible to other devices
- [ ] OLED works
- [ ] Idle consumption with BLE connected < 20 mA (multimeter)
- [ ] Idle consumption with BLE disconnected < 5 mA
- [ ] No crash during long operation (8+ hours)

### Stage 6: Flash both devices + field test

- [ ] Flash both V3s
- [ ] Check voice at a distance
- [ ] Check file transfer
- [ ] Measure battery runtime

---

## Files to change

| File | Changes |
|------|-----------|
| `platformio.ini` | platform → pioarduino, NimBLE 2.x, custom_sdkconfig |
| `ble_service.cpp` | API adaptation (~10-15 lines) |
| `ble_service.h` | Possibly update includes |
| `main.cpp` | setupPowerManagement(), PM locks |

## Risks

| Risk | Probability | Mitigation |
|------|-------------|------------|
| NimBLE 2.x API breaking changes | High | Migration guide + 28 embedded tests |
| BLE modem sleep is unstable | Medium | Test separately, can be disabled |
| RadioLib incompatible | Low | 6.4+ supports IDF 5.x |
| Codec2 behavior changed | Low | Voice test |
| Heltec V3 board definition missing | Low | Already checked — pioarduino has the board |

## Expected result

| Metric | Now | After |
|---------|--------|-------|
| CPU idle | 240 MHz (~50 mA) | 80 MHz + light sleep (~3 mA) |
| BLE connected idle | ~100 mA | ~10-15 mA |
| BLE disconnected | ~35 mA | ~2-3 mA |
| Runtime on 1200 mAh (BLE) | ~12 hours | ~80-120 hours (3-5 days) |
| Runtime on 1200 mAh (standalone) | ~34 hours | ~400-600 hours (17-25 days) |
