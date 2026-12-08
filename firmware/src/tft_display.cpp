// Status screen for the Heltec Wireless Tracker: the same information the V3's
// OLED shows, on its 160x80 color TFT. Implements oled_display.h.
#include "oled_display.h"
#if HAS_TFT && !HAS_HANDSET
#include "lgfx_board.h"
#include "version.h"
#include <stdio.h>

static LGFX tft;

static const uint16_t C_BG     = 0x0000;
static const uint16_t C_TEXT   = 0xFFFF;
static const uint16_t C_DIM    = 0x8410;
static const uint16_t C_YELLOW = 0xFDE0;
static const uint16_t C_ORANGE = 0xFC40;
static const uint16_t C_GREEN  = 0x2FE6;
static const uint16_t C_RED    = 0xF800;
static const uint16_t C_BLUE   = 0x4C9F;

#define SCREEN_TIMEOUT_MS 30000

static bool awake = true;
static uint32_t sleepAt = 0;
static uint32_t tempUntil = 0;
static char tempLine1[32];
static char tempLine2[32];
static bool needClear = true;
static int lastMode = -1;   // 0 main, 1 message, 2 repeater, 3 big

static void begin(int mode) {
  if (mode != lastMode || needClear) {
    tft.fillScreen(C_BG);
    lastMode = mode;
    needClear = false;
  }
}

// Draw text over its own background so a redraw never flickers
static void text(int x, int y, uint16_t color, const lgfx::IFont* font, const char* s, int width) {
  tft.setFont(font);
  tft.setTextColor(color, C_BG);
  tft.setCursor(x, y);
  tft.print(s);
  int w = tft.textWidth(s);
  if (w < width) tft.fillRect(x + w, y, width - w, tft.fontHeight(), C_BG);
}

void oledInit() {
  tft.init();
  tft.setRotation(3);
  tft.setBrightness(200);
  tft.fillScreen(C_BG);
  tft.setTextColor(C_YELLOW);
  tft.setFont(&fonts::Font2);
  tft.setCursor(36, 16);
  tft.print("MeshTRX");
  tft.setFont(&fonts::Font0);
  tft.setTextColor(C_DIM);
  tft.setCursor(36, 40);
  tft.print(FW_VERSION);
  tft.setCursor(36, 54);
  tft.print("Starting...");
  awake = true;
  sleepAt = millis() + SCREEN_TIMEOUT_MS;
  needClear = true;
}

void oledClear() {
  tft.fillScreen(C_BG);
  needClear = true;
}

void oledShowMain(uint8_t channel, float freqMHz, int16_t rssi, int8_t snr,
                  int8_t txPower, bool bleConn, bool dutyCycle,
                  bool pttActive, bool voxActive, float batteryV) {
  (void)dutyCycle;
  if (!awake) return;
  if (tempUntil && millis() < tempUntil) {
    begin(1);
    text(4, 20, C_YELLOW, &fonts::Font2, tempLine1, 156);
    text(4, 44, C_TEXT, &fonts::Font2, tempLine2, 156);
    return;
  }
  tempUntil = 0;
  begin(0);

  char buf[32];
  // Top line: name, then TX / VOX, Bluetooth and battery on the right
  text(0, 0, C_YELLOW, &fonts::Font0, "MeshTRX", 44);
  const char* state = pttActive ? "TX" : voxActive ? "VOX" : "";
  text(46, 0, C_RED, &fonts::Font0, state, 20);
  text(70, 0, bleConn ? C_BLUE : C_DIM, &fonts::Font0, bleConn ? "BT" : "--", 14);
  int pct = batteryV < 3.0f ? 0 : batteryV > 4.1f ? 100 : (int)((batteryV - 3.0f) / 1.2f * 100);
  if (batteryV < 0.5f) snprintf(buf, sizeof(buf), "USB");
  else snprintf(buf, sizeof(buf), "%3d%% %.2fV", pct, batteryV);
  text(88, 0, pct < 20 ? C_ORANGE : C_GREEN, &fonts::Font0, buf, 72);

  // Channel, large
  snprintf(buf, sizeof(buf), "CH %u", channel);
  text(0, 14, C_TEXT, &fonts::Font4, buf, 72);
  snprintf(buf, sizeof(buf), "%.3f", freqMHz);
  text(76, 18, C_TEXT, &fonts::Font2, buf, 60);
  text(138, 22, C_DIM, &fonts::Font0, "MHz", 22);

  // Signal and power
  snprintf(buf, sizeof(buf), "RSSI %d  SNR %d", rssi, snr);
  text(0, 50, C_TEXT, &fonts::Font0, buf, 160);
  snprintf(buf, sizeof(buf), "PWR %d dBm", txPower);
  text(0, 64, C_DIM, &fonts::Font0, buf, 160);
}

void oledShowMessage(const char* line1, const char* line2, uint16_t durationMs) {
  snprintf(tempLine1, sizeof(tempLine1), "%s", line1 ? line1 : "");
  snprintf(tempLine2, sizeof(tempLine2), "%s", line2 ? line2 : "");
  tempUntil = millis() + durationMs;
  if (!awake) return;
  begin(1);
  text(4, 20, C_YELLOW, &fonts::Font2, tempLine1, 156);
  text(4, 44, C_TEXT, &fonts::Font2, tempLine2, 156);
}

void oledShowBig(const char* t, const char* sub) {
  oledWake();
  needClear = true;
  begin(3);
  tft.setTextDatum(lgfx::middle_center);
  tft.setTextColor(C_YELLOW, C_BG);
  tft.setFont(&fonts::Font4);
  tft.drawString(t, 80, 32);
  if (sub) {
    tft.setFont(&fonts::Font0);
    tft.setTextColor(C_DIM, C_BG);
    tft.drawString(sub, 80, 62);
  }
  tft.setTextDatum(lgfx::top_left);
}

void oledShowRepeater(uint8_t channel, float freqMHz, int8_t txPower, bool dutyCycle,
                      int16_t rssi, int8_t snr, uint8_t lastTtlFrom, uint8_t lastTtlTo,
                      const char* lastPktType, uint32_t fwdCount, uint32_t dropCount,
                      uint32_t uptimeSec) {
  (void)dutyCycle;
  if (!awake) return;
  if (tempUntil && millis() < tempUntil) return;
  begin(2);
  char buf[40];
  text(0, 0, C_ORANGE, &fonts::Font0, "REPEATER", 60);
  snprintf(buf, sizeof(buf), "up %luh%02lum", (unsigned long)(uptimeSec / 3600),
           (unsigned long)((uptimeSec / 60) % 60));
  text(80, 0, C_DIM, &fonts::Font0, buf, 80);
  snprintf(buf, sizeof(buf), "CH %u  %.3f MHz", channel, freqMHz);
  text(0, 14, C_TEXT, &fonts::Font0, buf, 160);
  snprintf(buf, sizeof(buf), "PWR %d  RSSI %d  SNR %d", txPower, rssi, snr);
  text(0, 28, C_TEXT, &fonts::Font0, buf, 160);
  snprintf(buf, sizeof(buf), "FWD %lu  DROP %lu", (unsigned long)fwdCount, (unsigned long)dropCount);
  text(0, 42, C_GREEN, &fonts::Font0, buf, 160);
  snprintf(buf, sizeof(buf), "last %s TTL %u>%u", lastPktType ? lastPktType : "---",
           lastTtlFrom, lastTtlTo);
  text(0, 56, C_DIM, &fonts::Font0, buf, 160);
}

void oledShowCallIncoming(const char* callType, const char* callSign,
                          const char* message, int16_t rssi, uint8_t ttl) {
  (void)message; (void)ttl;
  char l2[32];
  snprintf(l2, sizeof(l2), "%s %ddBm", callSign ? callSign : "", rssi);
  oledWake();
  oledShowMessage(callType ? callType : "CALL", l2, 10000);
}

void oledShowSosActive(uint8_t sentCount, uint8_t countdownSec) {
  char l2[32];
  snprintf(l2, sizeof(l2), "sent %u, next %us", sentCount, countdownSec);
  oledShowMessage("SOS", l2, 3000);
}

void oledShowSosIncoming(const char* callSign, int32_t lat_e7, int32_t lon_e7,
                         int16_t rssi, uint8_t ttl) {
  (void)lat_e7; (void)lon_e7; (void)ttl;
  char l2[32];
  snprintf(l2, sizeof(l2), "%s %ddBm", callSign ? callSign : "", rssi);
  oledWake();
  oledShowMessage("SOS", l2, 10000);
}

void oledRepeaterTxBlink(bool on) {
  if (!awake) return;
  tft.fillCircle(154, 4, 3, on ? C_RED : C_BG);
}

void oledWake() {
  if (!awake) {
    tft.wakeup();
    tft.setBrightness(200);
    awake = true;
    needClear = true;
  }
  sleepAt = millis() + SCREEN_TIMEOUT_MS;
}

bool oledIsAwake() { return awake; }

void oledSleepTick() {
  if (awake && sleepAt && millis() > sleepAt) oledOff();
}

void oledOff() {
  tft.setBrightness(0);
  tft.sleep();
  awake = false;
}

#endif  // HAS_TFT && !HAS_HANDSET
