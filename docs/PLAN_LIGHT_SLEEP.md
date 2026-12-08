# MeshTRX — ESP32-S3 Light Sleep Implementation Plan

> Date: 2026-04-07
> Goal: reduce consumption from ~100 mA to ~10-15 mA (idle, BLE connected)
> Result: 1200 mAh → 80-120 hours (3-5 days) instead of the current 12 hours

---

## 1. Key limitation

**Arduino framework 2.x does NOT support auto light sleep** (tickless idle).
- `esp_pm_configure()` is a stub that returns `ESP_ERR_NOT_SUPPORTED`
- `CONFIG_PM_ENABLE` and `CONFIG_FREERTOS_USE_TICKLESS_IDLE` are not compiled in
- BLE modem sleep (`CONFIG_BT_CTRL_MODEM_SLEEP`) is disabled

### Two paths

| Approach | Complexity | Result |
|--------|-----------|-----------|
| **A. Manual light sleep** (Arduino 2.x) | Medium | ~15-25 mA (only when BLE is disconnected) |
| **B. Migrate to pioarduino** (Arduino 3.x + IDF 5.x) | High | ~5-10 mA (BLE + light sleep) |

**Recommendation**: start with **Path A** (quick result, no migration), then **Path B** (full savings).

---

## 2. Path A: Manual Light Sleep (current Arduino 2.x)

### Principle

`esp_light_sleep_start()` works in Arduino 2.x. The CPU sleeps and wakes on GPIO or a timer. But BLE **loses the connection** during manual light sleep (the BLE stack does not know about the sleep).

**So manual light sleep is used only when BLE is DISCONNECTED.**

### Current state (BLE disconnected)

Currently with `!bleConnected`:
```cpp
loraSetPowerMode(LORA_POWER_SLEEP);  // radio.standby() ~1.5 mA
vTaskDelay(pdMS_TO_TICKS(1000));     // the CPU sleeps 1 s... BUT the CPU draws ~30 mA!
```

The CPU keeps running at 240 MHz and simply blocks on vTaskDelay.

### What to do

Replace `vTaskDelay(1000)` with `esp_light_sleep_start()`:

```cpp
if (!bleConnected && !repeaterIsEnabled()) {
    loraSetPowerMode(LORA_POWER_SLEEP);
    
    // Configure wakeup
    gpio_wakeup_enable(GPIO_NUM_0, GPIO_INTR_LOW_LEVEL);   // USER button
    esp_sleep_enable_gpio_wakeup();
    esp_sleep_enable_timer_wakeup(5000000);  // 5 s for the beacon check
    
    // The CPU sleeps (~0.8 mA)
    esp_light_sleep_start();
    
    // Woke up — check the reason
    continue;  // the loop will check bleConnected
}
```

### Expected result of Path A

| State | Now | After |
|-----------|--------|-------|
| BLE disconnected | ~35-40 mA | **~3-5 mA** |
| BLE connected | ~100 mA | ~100 mA (unchanged) |

**Runtime with BLE disconnected: 1200 mAh ÷ 4 mA = ~300 hours = 12 days**

### Files to change (Path A)

- `main.cpp` — loraTask: replace vTaskDelay with esp_light_sleep_start
- Add `#include <esp_sleep.h>` and `#include <driver/gpio.h>`

### Path A tests

- [ ] Device without BLE: consumption < 5 mA (multimeter)
- [ ] Beacon is sent every 5 min (another device sees it)
- [ ] The USER button wakes the device (OLED turns on)
- [ ] BLE connection after wake works
- [ ] The BLE connected → disconnected → light sleep transition is smooth
- [ ] No watchdog crash during long sleep

---

## 3. Path B: Migrate to pioarduino (Arduino 3.x + IDF 5.x)

### Principle

pioarduino allows rebuilding the ESP-IDF libraries with `CONFIG_PM_ENABLE=y`. After that `esp_pm_configure()` works, and FreeRTOS tickless idle automatically puts the CPU to sleep when all tasks are blocked.

BLE modem sleep is coordinated with the power manager — the BLE connection is **kept** during light sleep.

### What is needed

#### 3.1 platformio.ini

```ini
[env]
platform = https://github.com/pioarduino/platform-espressif32/releases/download/stable/platform-espressif32.zip
framework = arduino

custom_sdkconfig =
    CONFIG_PM_ENABLE=y
    CONFIG_FREERTOS_USE_TICKLESS_IDLE=y
    CONFIG_FREERTOS_IDLE_TIME_BEFORE_SLEEP=3
    CONFIG_BT_CTRL_MODEM_SLEEP=y
    CONFIG_BT_CTRL_MODEM_SLEEP_MODE_1=y
    CONFIG_BT_CTRL_LPCLK_SEL_MAIN_XTAL=y
    CONFIG_BT_CTRL_MAIN_XTAL_PU_DURING_LIGHT_SLEEP=y
    CONFIG_ESP_PHY_MAC_BB_PD=y
```

#### 3.2 Power management initialization

```cpp
#include <esp_pm.h>
#include <esp_sleep.h>

void setupPowerManagement() {
    esp_pm_config_esp32s3_t pm = {
        .max_freq_mhz = 240,
        .min_freq_mhz = 40,      // XTAL frequency
        .light_sleep_enable = true
    };
    esp_pm_configure(&pm);

    // GPIO wakeup
    gpio_wakeup_enable(GPIO_NUM_14, GPIO_INTR_HIGH_LEVEL);  // LoRa DIO1
    gpio_wakeup_enable(GPIO_NUM_0, GPIO_INTR_LOW_LEVEL);    // User button
    esp_sleep_enable_gpio_wakeup();
    esp_sleep_enable_bt_wakeup();  // BLE connection events
}
```

#### 3.3 PM locks for active operations

```cpp
esp_pm_lock_handle_t voiceLock;
esp_pm_lock_create(ESP_PM_NO_LIGHT_SLEEP, 0, "voice", &voiceLock);

// PTT START:
esp_pm_lock_acquire(voiceLock);  // forbid sleep during voice

// PTT END:
esp_pm_lock_release(voiceLock);  // allow sleep
```

#### 3.4 FREERTOS_UNICORE

BLE power save requires `CONFIG_FREERTOS_UNICORE=y`. Task-to-core pinning must be **removed**:

```cpp
// Before:
xTaskCreatePinnedToCore(loraTaskFunc, "lora", 16384, nullptr, 5, &loraTaskHandle, 0);
xTaskCreatePinnedToCore(bleTaskFunc, "ble", 4096, nullptr, 5, nullptr, 1);

// After:
xTaskCreate(loraTaskFunc, "lora", 16384, nullptr, 5, &loraTaskHandle);
xTaskCreate(bleTaskFunc, "ble", 4096, nullptr, 5, nullptr);
```

#### 3.5 Removing busy loops

**loraSend TX wait** — replace polling with a task notification:
```cpp
// Before:
while (!loraTxDone && (millis() - start) < 500) { delay(1); }

// After:
static void IRAM_ATTR onTxDone(void) {
    loraTxDone = true;
    BaseType_t wake = pdFALSE;
    vTaskNotifyGiveFromISR(loraTxTaskHandle, &wake);
    portYIELD_FROM_ISR(wake);
}
// In loraSend:
ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(500));
```

**Beacon location wait** — replace polling with a notification:
```cpp
// Before:
while (!locationReceived && (millis() - start) < 2000) {
    vTaskDelay(pdMS_TO_TICKS(100));
}

// After:
ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(2000));  // woken from the BLE callback
```

### Expected result of Path B

| State | Now | After |
|-----------|--------|-------|
| BLE connected idle | ~100 mA | **~8-15 mA** |
| BLE disconnected | ~35-40 mA | **~1-3 mA** |
| PTT voice active | ~120-150 mA | ~120-150 mA |

**Runtime with BLE connected: 1200 mAh ÷ 12 mA = ~100 hours ≈ 4 days**

### Path B risks

| Risk | Probability | Mitigation |
|------|-------------|------------|
| NimBLE API changed in Arduino 3.x | Medium | Test BLE before integration |
| RadioLib incompatible | Low | RadioLib 6.4+ supports IDF 5.x |
| U8g2 incompatible | Low | Stable API |
| Codec2 float — different FPU behavior | Low | Test voice |
| UNICORE reduces performance | Medium | One core is enough for all tasks |
| BLE disconnect during heavy LoRa TX | Medium | PM lock during TX |

### Files to change (Path B)

- `platformio.ini` — platform + custom_sdkconfig
- `main.cpp` — remove PinnedToCore, add PM locks, setupPowerManagement()
- `lora_radio.cpp` — loraSend TX notification instead of polling
- `beacon.cpp` — location wait notification
- `ble_service.cpp` — check NimBLE 2.x API compatibility

### Path B tests

- [ ] Builds with pioarduino without errors
- [ ] BLE connection works
- [ ] BLE is kept during light sleep (does not disconnect)
- [ ] PTT voice without artifacts
- [ ] File transfer works
- [ ] Calls go through
- [ ] Beacon is sent
- [ ] Idle consumption with BLE connected < 15 mA
- [ ] Idle consumption with BLE disconnected < 3 mA
- [ ] No watchdog crash during long operation
- [ ] V3 and V4 build and work

---

## 4. Implementation order

### Phase 1: Path A — Manual Light Sleep (1-2 hours)

1. Add `esp_light_sleep_start()` to loraTask when BLE is disconnected
2. Configure GPIO0 + timer wakeup
3. Test: consumption, beacon, BLE reconnect

### Phase 2: Path B — pioarduino migration (4-8 hours)

1. Switch the platform to pioarduino
2. Add custom_sdkconfig
3. Check that all libraries compile
4. Remove PinnedToCore → xTaskCreate
5. Add setupPowerManagement()
6. Add PM locks (PTT, file transfer)
7. Remove busy loops (loraSend, beacon)
8. Test all features

### Phase 3: Tuning (2-3 hours)

1. Optimize BLE connection parameters for sleep
2. Optimize beacon interval vs wake frequency
3. Measure real consumption with a multimeter
4. Field tests at a distance

---

## 5. Current blockers (busy loops in the code)

| File | Line | Problem | Solution |
|------|--------|----------|---------|
| `lora_radio.cpp` | 134 | `delay(1)` TX polling loop | Task notification from the onTxDone ISR |
| `main.cpp` | 288 | `delay(200)` main loop | Increase or make event-driven |
| `beacon.cpp` | 197 | Location polling 100 ms | Task notification from the BLE callback |
| `main.cpp` | 1030 | ACK wait polling 100 ms | Acceptable (transient) |
| `repeater.cpp` | 121 | 1 ms polling | Repeater mode only, not critical |

---

## 6. Compatibility with the existing code

### SPI (LoRa radio) through light sleep
- ✅ SPI peripheral state is **kept** through light sleep
- ✅ The SX1262 **keeps listening** (external chip, its own power)
- ✅ DIO1 wakes the ESP32 when a packet is received
- ✅ `radio.readData()` works right after wake
- ✅ The `IRAM_ATTR` ISR is already correct

### OLED through light sleep
- ✅ I2C state is kept
- ✅ GPIO36 (Vext) keeps its state

### Battery ADC through light sleep
- ✅ ADC state is kept
- ✅ The GPIO37 control pin keeps its state

### WiFi.mode(WIFI_OFF) + light sleep
- ✅ Fully compatible

---

## 7. Heltec V3/V4 specifics

### Heltec V3
- No external 32.768 kHz crystal → use the main XTAL for the BLE sleep clock
- The main XTAL stays powered in light sleep → +0.5-1 mA
- USB via CP2102 (UART) → Serial works through light sleep

### Heltec V4
- Also no external 32K crystal
- USB CDC (native) → disconnects during light sleep!
- The PA (GC1109) must be turned off before sleep (already implemented)
- `-DNDEBUG` is mandatory for V4 light sleep (USB CDC is incompatible)
