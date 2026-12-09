#pragma once
// The status screen. Despite the name, this is the display API for every board:
// the Heltec V3/V4 OLED (oled_display.cpp), the Wireless Tracker's color TFT
// (tft_display.cpp) and the T-Deck handset's screen (handset/hs_display.cpp).
#include "board.h"
#include <stdint.h>

#if HAS_OLED
#include <U8g2lib.h>
// OLED pins: Heltec V3/V4 unless board.h says otherwise
#ifndef OLED_SDA
#define OLED_SDA  17
#define OLED_SCL  18
#define OLED_RST  21
#define OLED_VEXT_PIN 36   // Heltec Vext: LOW powers the OLED
#endif
#endif

void oledInit();
void oledClear();

// Нормальный режим
void oledShowMain(uint8_t channel, float freqMHz, int16_t rssi, int8_t snr,
                  int8_t txPower, bool bleConnected, bool dutyCycle,
                  bool pttActive, bool voxActive, float batteryV);

// Временное сообщение (показать на N секунд)
void oledShowMessage(const char* line1, const char* line2, uint16_t durationMs = 3000);
// Крупная надпись по центру экрана (выключение, важные состояния)
void oledShowBig(const char* text, const char* sub = nullptr);

// Режим ретранслятора
void oledShowRepeater(uint8_t channel, float freqMHz, int8_t txPower, bool dutyCycle,
                      int16_t rssi, int8_t snr, uint8_t lastTtlFrom, uint8_t lastTtlTo,
                      const char* lastPktType, uint32_t fwdCount, uint32_t dropCount,
                      uint32_t uptimeSec);

// Индикация вызовов
void oledShowCallIncoming(const char* callType, const char* callSign,
                          const char* message, int16_t rssi, uint8_t ttl);
void oledShowSosActive(uint8_t sentCount, uint8_t countdownSec);
void oledShowSosIncoming(const char* callSign, int32_t lat_e7, int32_t lon_e7,
                         int16_t rssi, uint8_t ttl);

// Мигание TX при ретрансляции
void oledRepeaterTxBlink(bool on);

// Управление питанием экрана
void oledWake();       // включить на 60 сек
bool oledIsAwake();    // проверить активен ли экран
void oledSleepTick();  // вызывать из loop — гасит экран по таймеру
void oledOff();        // выключить немедленно

#if HAS_OLED
U8G2_SSD1306_128X64_NONAME_F_HW_I2C& oledGetDisplay();
#endif
