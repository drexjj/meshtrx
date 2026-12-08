# Heltec WiFi LoRa 32 V4 — Specifications

> Model: HTIT-WB32LAF (revision V4.3.1)
> Source: https://heltec.org/project/wifi-lora-32-v4/

---

## 1. MCU

- **ESP32-S3R2** (Xtensa 32-bit dual-core LX7)
- CPU: 240 MHz
- ROM: 384 KB
- SRAM: 512 KB
- RTC SRAM: 16 KB
- PSRAM: 2 MB (QSPI)
- Flash: **16 MB** external (QIO, 80 MHz) — the V3 has 8 MB
- USB VID/PID: `0x303a` / `0x1001`
- Deep sleep: **< 20 µA**

---

## 2. LoRa

- **Semtech SX1262**
- RX sensitivity: **-137 dBm** (SF12, BW=125 kHz)
- Frequencies: 433, 470-510, 863-928 MHz
- Without PA: **21 ± 1 dBm**
- With PA (GC1109): **28 ± 1 dBm**

---

## 3. PA (Power Amplifier) — optional

Selected at compile time. Three options:

| Option | Define | Max TX |
|---------|--------|--------|
| No PA (default) | `USE_NONE_PA` | 21 dBm |
| **GC1109** | `USE_GC1109_PA` | 28 dBm |
| KCT8103L | `USE_KCT8103L_PA` | 28 dBm |

### GC1109 pins

| Function | GPIO | Description |
|---------|------|----------|
| `LORA_PA_POWER` | **7** | PA power (HIGH = on) |
| `LORA_PA_EN` (CSD) | **2** | Enable |
| `LORA_PA_TX_EN` (CTX) | **46** | TX/RX switch (HIGH = TX) |

### KCT8103L pins

| Function | GPIO |
|---------|------|
| `LORA_PA_POWER` | **7** |
| `LORA_PA_CSD` | **2** |
| `LORA_PA_CTX` | **5** |

GC1109 datasheet: `https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/GC1109_EN_V0.9.2.pdf`

### RX LNA

An option in the board menu — use the PA as an LNA on receive.

---

## 4. Pinout

### LoRa SPI

| Function | GPIO |
|---------|------|
| SCK | **9** |
| MOSI | **10** |
| MISO | **11** |
| NSS (CS) | **8** |
| RST | **12** |
| DIO1 | **14** |
| BUSY | **13** |

### OLED I2C

| Function | GPIO |
|---------|------|
| SDA | **17** |
| SCL | **18** |
| RST | **21** |

Display: 0.96" OLED 128×64, **SSD1315** (SSD1306-compatible)

### Control

| Function | GPIO | Note |
|---------|------|-----------|
| **Vext** | **36** | External power (OLED, sensors). LOW = on |
| **LED** | **35** | Built-in white LED |
| **PRG Button** | **0** | Boot/user button |

### I2C (external sensors)

| Function | GPIO |
|---------|------|
| SDA | **3** |
| SCL | **4** |

### UART

| Function | GPIO |
|---------|------|
| TX | **43** |
| RX | **44** |

### Battery ADC

- GPIO: **1** (ADC1_CH0)
- Divider: 2×470 kΩ
- Range: 3.3V - 4.4V (3200-4150 mV)

---

## 5. USB

- **USB Type-C** with native ESP32-S3 USB
- **CP2102 removed** (the key difference from the V3!)
- CDC on boot: enabled
- 1200-baud touch reset: **not needed**
- USB JTAG debugging available

### PlatformIO upload

```ini
[env:heltec_wifi_lora_32_V4]
upload_protocol = esptool
upload_speed = 921600
# No 1200-baud reset
```

---

## 6. Power

- Battery: **SH1.25-2P** (JST 1.25 mm, 2-pin)
- Input: 3.3V - 4.4V (single LiPo cell)
- **Solar input: SH1.25-2P**, 4.7V - 6V — not on the V3!
- Deep sleep: **< 20 µA**

---

## 7. Wireless

- **WiFi**: 802.11 b/g/n, up to 150 Mbit/s
- **Bluetooth**: 5.0 BLE + Mesh
- **2.4 GHz antenna**: IPEX 1.0 + built-in FPC (V3 has IPEX only)

---

## 8. Connectors

| Connector | Type | Purpose |
|--------|-----|-----------|
| LoRa antenna | IPEX 1.0 (U.FL) | 868 MHz |
| WiFi/BLE antenna | IPEX 1.0 + FPC | 2.4 GHz |
| Battery | SH1.25-2P | LiPo 3.7V |
| Solar | SH1.25-2P | 4.7-6V input |
| GNSS | SH1.25-8P | GPS/GLONASS — not on the V3 |
| USB | Type-C | Power + programming |

---

## 9. Dimensions

- **51.7 × 25.4 × 10.7 mm**
- Weight: 35 g
- Operating temperature: -20 ... +70 °C

---

## 10. V4 vs V3 differences

| Parameter | V3 | V4 |
|----------|----|----|
| USB | **CP2102** (UART bridge) | **Native ESP32-S3 USB** |
| Flash | 8 MB integrated | **16 MB external** |
| PA | None | **GC1109 / KCT8103L** |
| Max TX power | 21 dBm | **28 dBm** (with PA) |
| Solar input | None | **SH1.25-2P, 4.7-6V** |
| GNSS connector | None | **SH1.25-8P** |
| OLED driver | SSD1306 | **SSD1315** (compatible) |
| Pin count | 36 | **40** |
| 2.4G antenna | IPEX only | **IPEX + FPC** |
| Pin plating | Silver | **Gold** |

### Pins identical on V3 and V4

- LoRa SPI: SCK=9, MOSI=10, MISO=11, NSS=8, RST=12, DIO1=14, BUSY=13
- OLED: SDA=17, SCL=18, RST=21
- Vext: GPIO36
- LED: GPIO35
- PRG: GPIO0

---

## 11. Heltec documentation

| Resource | URL |
|--------|-----|
| Product page | https://heltec.org/project/wifi-lora-32-v4/ |
| Schematic V4.3 | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/Schematic/HTIT-WB32LAF_V4.3.pdf |
| Pinmap | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/Pinmap/V4_pinmap.png |
| Datasheet V4.2 | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/WiFi_LoRa_32_V4.2.0.pdf |
| ESP32-S3 datasheet | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/esp32-s3_datasheet_en.pdf |
| GC1109 PA datasheet | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/GC1109_EN_V0.9.2.pdf |
| SSD1315 OLED datasheet | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/SSD1315_1.0_withcomand_.pdf |
| SX1261/1262 datasheet | https://resource.heltec.cn/download/WiFi_LoRa_32_V4/datasheet/SX1261_2%20V2-2.pdf |

---

## 12. Notes for the MeshTRX firmware

### Compatibility with the current firmware

The current pin definitions in `lora_radio.h` and `oled_display.h` **match** the V4. The firmware already supports the V4 (env `heltec_wifi_lora_32_V4` in platformio.ini).

### PA control (V4)

For the GC1109 to work correctly on the V4, three GPIOs must be controlled:
```cpp
// TX mode
digitalWrite(7, HIGH);   // PA power ON
digitalWrite(2, HIGH);   // PA enable
digitalWrite(46, HIGH);  // TX mode

// RX mode
digitalWrite(46, LOW);   // RX mode

// Sleep / power save
digitalWrite(7, LOW);    // PA power OFF (saves ~5-10 mA)
```

**Important**: `LORA_PA_POWER` (GPIO7) must be explicitly set HIGH to power the PA. For power saving, set it LOW to switch the PA off completely.

### Upload V4

The V4 does not use the CP2102, therefore:
- Port: `/dev/ttyACM0` (instead of `/dev/ttyUSB0` on the V3)
- No 1200-baud reset needed to enter the bootloader
- Speed: 921600 baud
