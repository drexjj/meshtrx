#pragma once
// Board support: everything that differs between the boards MeshTRX runs on.
//
// One build flag picks the board (set in platformio.ini):
//   (none)          Heltec WiFi LoRa 32 V3            — OLED, radio modem
//   BOARD_V4        Heltec WiFi LoRa 32 V4 / V4.3     — OLED, radio modem, PA
//   BOARD_TRACKER   Heltec Wireless Tracker V1.1      — small color TFT, GPS, radio modem
//     + BOARD_TRACKER_V2  Wireless Tracker V2         — same, plus a KCT8103L amplifier
//   BOARD_T3S3      LilyGO T3-S3 (SX1262 version)     — OLED, radio modem
//   BOARD_XIAO_S3   Seeed XIAO ESP32S3 + Wio-SX1262   — no screen, radio modem
//   BOARD_TDECK     LilyGO T-Deck / T-Deck Plus       — color TFT, keyboard, trackball,
//                                                       mic + speaker: a standalone handset
//
// Every board pairs with the phone and desktop apps the same way. The T-Deck can
// also be used on its own (see handset/).

#include <Arduino.h>

#if defined(BOARD_TDECK)
  #define BOARD_NAME        "T-Deck"
  // SX1262, sharing the SPI bus with the screen and the SD card slot
  #define LORA_SCK          40
  #define LORA_MISO         38
  #define LORA_MOSI         41
  #define LORA_NSS          9
  #define LORA_RST          17
  #define LORA_DIO1         45
  #define LORA_BUSY         13
  #define LORA_SPI_HOST     FSPI      // the same SPI peripheral as the screen
  #define LORA_TCXO_VOLTAGE 1.8f
  #define LORA_SPI_SHARED   1         // screen and radio take turns on one bus
  #define LORA_DIO2_RF_SWITCH 1

  #define PIN_POWER_ON      10        // peripherals (screen, keyboard, audio) — HIGH = on
  #define PIN_SD_CS         39        // SD card: kept deselected so it never answers on the bus
  #define PIN_LED           -1
  #define PIN_USER_BTN      0         // trackball press — push-to-talk on the handset
  #define PIN_PTT_BTN       -1
  #define I2C_SDA_PIN       18
  #define I2C_SCL_PIN       8

  #define TFT_CS_PIN        12
  #define TFT_DC_PIN        11
  #define TFT_BL_PIN        42

  #define KB_I2C_ADDR       0x55      // ESP32-C3 keyboard controller
  #define KB_INT_PIN        46
  #define TB_UP_PIN         3
  #define TB_DOWN_PIN       15
  #define TB_LEFT_PIN       1
  #define TB_RIGHT_PIN      2

  // ES7210 microphone ADC (I2S in) and MAX98357A amplifier (I2S out)
  #define MIC_MCLK_PIN      48
  #define MIC_BCK_PIN       47
  #define MIC_WS_PIN        21
  #define MIC_DIN_PIN       14
  #define SPK_BCK_PIN       7
  #define SPK_WS_PIN        5
  #define SPK_DOUT_PIN      6

  // GPS: only the T-Deck Plus has one. Detected at start-up by listening for NMEA.
  #define GPS_RX_PIN        44
  #define GPS_TX_PIN        43
  #define GPS_BAUD_1        38400     // u-blox M10 (T-Deck Plus)
  #define GPS_BAUD_2        9600      // L76K and most add-on modules

  #define BAT_ADC_PIN       4
  #define BAT_ADC_CTRL_PIN  -1
  #define BAT_DIVIDER       2.11f     // 100k/100k divider + 5 % for ADC droop

  #define HAS_TFT           1
  #define HAS_HANDSET       1
  #define HAS_GPS           1

#elif defined(BOARD_TRACKER)
  // Pins from Meshtastic's heltec_wireless_tracker and heltec_wireless_tracker_v2
  #ifdef BOARD_TRACKER_V2
    #define BOARD_NAME      "Wireless Tracker V2"
    // KCT8103L front end, wired like the WiFi LoRa 32 V4.3 except for CSD
    #define PA_FEM_POWER    7         // VFEM_Ctrl: amplifier supply (HIGH = on)
    #define PA_FEM_EN       4         // CSD: chip enable (HIGH = on)
    #define PA_FEM_CTX      5         // CTX: HIGH = through the PA (transmit), LOW = LNA (receive)
    #define PA_GAIN_DB      6
    #define LORA_TCXO_VOLTAGE 1.8f
  #else
    #define BOARD_NAME      "Wireless Tracker"
  #endif
  // Same SX1262 wiring as the WiFi LoRa 32 V3
  #define LORA_SCK          9
  #define LORA_MISO         11
  #define LORA_MOSI         10
  #define LORA_NSS          8
  #define LORA_RST          12
  #define LORA_DIO1         14
  #define LORA_BUSY         13
  #define LORA_SPI_HOST     HSPI
  #define LORA_DIO2_RF_SWITCH 1

  #define PIN_VEXT          3         // V1.1: HIGH powers the screen, GNSS and its LNA
  #define PIN_VEXT_ON       HIGH
  #define PIN_LED           18
  #define PIN_USER_BTN      0
  #define PIN_PTT_BTN       -1

  // ST7735S 0.96" 160x80
  #define TFT_CS_PIN        38
  #define TFT_DC_PIN        40
  #define TFT_RST_PIN       39
  #define TFT_SCK_PIN       41
  #define TFT_MOSI_PIN      42
  #define TFT_BL_PIN        21

  // UC6580 GNSS
  #define GPS_RX_PIN        33
  #define GPS_TX_PIN        34
  #define GPS_RST_PIN       35
  #define GPS_BAUD_1        115200
  #define GPS_BAUD_2        115200

  #define BAT_ADC_PIN       1
  #define BAT_ADC_CTRL_PIN  2         // HIGH connects the divider
  #define BAT_ADC_CTRL_ON   HIGH
  #define BAT_ADC_ATTEN     ADC_2_5db // high-impedance divider: lower attenuation reads truer
  #define BAT_DIVIDER       5.12f     // 4.9 x 1.045, as measured by the Meshtastic project

  #define HAS_TFT           1
  #define HAS_GPS           1

#elif defined(BOARD_T3S3)
  // LilyGO T3-S3, SX1262 version. Pins from Meshtastic's tlora_t3s3_v1.
  #define BOARD_NAME        "T3-S3"
  #define LORA_SCK          5
  #define LORA_MISO         3
  #define LORA_MOSI         6
  #define LORA_NSS          7
  #define LORA_RST          8
  #define LORA_DIO1         33
  #define LORA_BUSY         34
  #define LORA_SPI_HOST     HSPI
  #define LORA_TCXO_VOLTAGE 1.8f
  #define LORA_DIO2_RF_SWITCH 1

  #define PIN_LED           37
  #define PIN_USER_BTN      0
  #define PIN_PTT_BTN       -1

  // SSD1306 128x64 on I2C, always powered, no reset line
  #define OLED_SDA          18
  #define OLED_SCL          17
  #define OLED_RST          U8X8_PIN_NONE

  #define BAT_ADC_PIN       1
  #define BAT_ADC_CTRL_PIN  -1
  #define BAT_DIVIDER       2.11f     // 100k/100k divider + 5 %

  #define HAS_OLED          1

#elif defined(BOARD_XIAO_S3)
  // Seeed XIAO ESP32S3 on the Wio-SX1262 board (the "XIAO ESP32S3 & Wio-SX1262
  // kit"). Pins from Meshtastic's seeed_xiao_s3.
  #define BOARD_NAME        "XIAO S3"
  #define LORA_SCK          7
  #define LORA_MISO         8
  #define LORA_MOSI         9
  #define LORA_NSS          41
  #define LORA_RST          42
  #define LORA_DIO1         39
  #define LORA_BUSY         40
  #define LORA_RXEN         38        // receive switch, driven by RadioLib
  #define LORA_SPI_HOST     HSPI
  #define LORA_TCXO_VOLTAGE 1.8f
  #define LORA_DIO2_RF_SWITCH 1

  #define PIN_LED           48
  #define PIN_USER_BTN      21        // the button on the Wio-SX1262 board
  #define PIN_PTT_BTN       -1

  // Optional L76K GPS module for XIAO, found at start-up if fitted
  #define GPS_RX_PIN        44
  #define GPS_TX_PIN        43
  #define GPS_BAUD_1        9600
  #define GPS_BAUD_2        9600

  // No battery divider on the XIAO
  #define BAT_ADC_PIN       -1
  #define BAT_ADC_CTRL_PIN  -1
  #define BAT_DIVIDER       1.0f

  #define HAS_GPS           1

#else  // Heltec WiFi LoRa 32 V3 / V4
  #ifdef BOARD_V4
    #define BOARD_NAME      "V4"
  #else
    #define BOARD_NAME      "V3"
  #endif
  #define LORA_SCK          9
  #define LORA_MISO         11
  #define LORA_MOSI         10
  #define LORA_NSS          8
  #define LORA_RST          12
  #define LORA_DIO1         14
  #define LORA_BUSY         13
  #define LORA_SPI_HOST     HSPI

  #define PIN_LED           35
  #define PIN_USER_BTN      0
  // External PTT button: shorts the pin to ground. GPIO47 is on the header of
  // both the V3 and the V4 and is not connected to anything on the board.
  #define PIN_PTT_BTN       47

  #define BAT_ADC_PIN       1
  #define BAT_ADC_CTRL_PIN  37
  #define BAT_ADC_CTRL_ON   HIGH
  #ifdef BOARD_V4
    #define BAT_DIVIDER     5.36f
  #else
    #define BAT_DIVIDER     5.55f
  #endif

  #define HAS_OLED          1
#endif

#ifndef HAS_TFT
  #define HAS_TFT 0
#endif
#ifndef HAS_OLED
  #define HAS_OLED 0
#endif
#ifndef HAS_HANDSET
  #define HAS_HANDSET 0
#endif
#ifndef HAS_GPS
  #define HAS_GPS 0
#endif
#ifndef LORA_SPI_SHARED
  #define LORA_SPI_SHARED 0
#endif

// The LED, when the board has one
static inline void boardLed(bool on) {
#if PIN_LED >= 0
  digitalWrite(PIN_LED, on ? HIGH : LOW);
#else
  (void)on;
#endif
}

// Power up whatever the board needs before the screen and radio are touched
void boardInit();
