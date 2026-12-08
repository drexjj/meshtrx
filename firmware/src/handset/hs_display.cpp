// T-Deck screen, and the status-display API (oled_display.h) for this board.
#include "../board.h"
#if HAS_HANDSET
#include "hs_display.h"
#include "../oled_display.h"
#include "../lora_radio.h"
#include "../version.h"
#include <freertos/semphr.h>

static LGFX tft;
static LGFX_Sprite canvas(&tft);
static SemaphoreHandle_t drawMutex = nullptr;
static bool screenOn = true;
static uint8_t brightness = 8;
volatile bool hsAppRunning = false;

static portMUX_TYPE toastMux = portMUX_INITIALIZER_UNLOCKED;
static char toast1[40], toast2[40];
static uint32_t toastUntil = 0;

LGFX_Sprite& hsCanvas() { return canvas; }

void hsDrawLock() { if (drawMutex) xSemaphoreTakeRecursive(drawMutex, portMAX_DELAY); }
void hsDrawUnlock() { if (drawMutex) xSemaphoreGiveRecursive(drawMutex); }

void hsDisplayInit() {
  if (!drawMutex) drawMutex = xSemaphoreCreateRecursiveMutex();
  tft.init();
  tft.setRotation(1);   // landscape, keyboard below
  tft.setBrightness(brightness * 25);
  canvas.setPsram(true);
  canvas.setColorDepth(16);
  canvas.createSprite(320, 240);
  canvas.fillScreen(HC_BG);
  canvas.setTextDatum(lgfx::middle_center);
  canvas.setTextColor(HC_YELLOW);
  canvas.setFont(&fonts::FreeSansBold18pt7b);
  canvas.drawString("MeshTRX", 160, 100);
  canvas.setFont(&fonts::Font2);
  canvas.setTextColor(HC_DIM);
  canvas.drawString(FW_VERSION " - starting", 160, 140);
  canvas.setTextDatum(lgfx::top_left);
  hsFlush();
}

void hsFlush() {
  // Before the radio is up there is no mutex and nothing else on the bus
  bool locked = false;
  if (loraRadioMutex) {
    if (xSemaphoreTake(loraRadioMutex, pdMS_TO_TICKS(200)) != pdTRUE) return;  // next frame
    locked = true;
  }
  canvas.pushSprite(0, 0);
  if (locked) xSemaphoreGive(loraRadioMutex);
}

void hsScreenOn(bool on) {
  if (on == screenOn) return;
  screenOn = on;
  tft.setBrightness(on ? brightness * 25 : 0);
}
bool hsScreenIsOn() { return screenOn; }
void hsSetBrightness(uint8_t level) {
  brightness = level < 1 ? 1 : level > 10 ? 10 : level;
  if (screenOn) tft.setBrightness(brightness * 25);
}

void hsToastPost(const char* l1, const char* l2, uint16_t ms) {
  portENTER_CRITICAL(&toastMux);
  snprintf(toast1, sizeof(toast1), "%s", l1 ? l1 : "");
  snprintf(toast2, sizeof(toast2), "%s", l2 ? l2 : "");
  toastUntil = millis() + ms;
  portEXIT_CRITICAL(&toastMux);
}

bool hsToastCurrent(char* l1, char* l2, size_t n) {
  bool on;
  portENTER_CRITICAL(&toastMux);
  on = toastUntil && (int32_t)(toastUntil - millis()) > 0;
  if (on) { strncpy(l1, toast1, n); l1[n - 1] = 0; strncpy(l2, toast2, n); l2[n - 1] = 0; }
  portEXIT_CRITICAL(&toastMux);
  return on;
}

// ------------------------------------------------- oled_display.h for the T-Deck
// The handset app draws the screen itself; these only pass notices on, or draw
// directly when the app isn't running (start-up, power-off, repeater mode).

static void bigScreen(const char* a, const char* b, uint16_t color) {
  hsDrawLock();
  canvas.fillScreen(HC_BG);
  canvas.setTextDatum(lgfx::middle_center);
  canvas.setFont(&fonts::FreeSansBold18pt7b);
  canvas.setTextColor(color);
  canvas.drawString(a ? a : "", 160, 100);
  if (b) {
    canvas.setFont(&fonts::Font2);
    canvas.setTextColor(HC_DIM);
    canvas.drawString(b, 160, 145);
  }
  canvas.setTextDatum(lgfx::top_left);
  hsFlush();
  hsDrawUnlock();
}

void oledInit() { hsDisplayInit(); }
void oledClear() {}
void oledShowMain(uint8_t, float, int16_t, int8_t, int8_t, bool, bool, bool, bool, float) {}

void oledShowMessage(const char* line1, const char* line2, uint16_t durationMs) {
  hsToastPost(line1, line2, durationMs);
}

void oledShowBig(const char* text, const char* sub) {
  hsScreenOn(true);
  bigScreen(text, sub, HC_YELLOW);
}

void oledShowRepeater(uint8_t channel, float freqMHz, int8_t txPower, bool dutyCycle,
                      int16_t rssi, int8_t snr, uint8_t lastTtlFrom, uint8_t lastTtlTo,
                      const char* lastPktType, uint32_t fwdCount, uint32_t dropCount,
                      uint32_t uptimeSec) {
  (void)dutyCycle;
  if (hsAppRunning || !screenOn) return;
  hsDrawLock();
  canvas.fillScreen(HC_BG);
  canvas.setFont(&fonts::FreeSansBold12pt7b);
  canvas.setTextColor(HC_ORANGE);
  canvas.drawString("REPEATER", 12, 10);
  canvas.setFont(&fonts::Font2);
  canvas.setTextColor(HC_TEXT);
  char b[64];
  int y = 50;
  snprintf(b, sizeof(b), "Channel %u   %.3f MHz   %d dBm", channel, freqMHz, txPower);
  canvas.drawString(b, 12, y); y += 24;
  snprintf(b, sizeof(b), "Last: %s  RSSI %d  SNR %d  TTL %u>%u",
           lastPktType ? lastPktType : "---", rssi, snr, lastTtlFrom, lastTtlTo);
  canvas.drawString(b, 12, y); y += 24;
  canvas.setTextColor(HC_GREEN);
  snprintf(b, sizeof(b), "Forwarded %lu   Dropped %lu", (unsigned long)fwdCount,
           (unsigned long)dropCount);
  canvas.drawString(b, 12, y); y += 24;
  canvas.setTextColor(HC_DIM);
  snprintf(b, sizeof(b), "Up %luh %02lum", (unsigned long)(uptimeSec / 3600),
           (unsigned long)((uptimeSec / 60) % 60));
  canvas.drawString(b, 12, y);
  hsFlush();
  hsDrawUnlock();
}

void oledShowCallIncoming(const char* callType, const char* callSign,
                          const char*, int16_t, uint8_t) {
  hsToastPost(callType, callSign, 5000);
}
void oledShowSosActive(uint8_t, uint8_t) {}
void oledShowSosIncoming(const char* callSign, int32_t, int32_t, int16_t, uint8_t) {
  hsToastPost("SOS", callSign, 10000);
}
void oledRepeaterTxBlink(bool) {}
void oledWake() { hsScreenOn(true); }
bool oledIsAwake() { return screenOn; }
void oledSleepTick() {}
void oledOff() { hsScreenOn(false); }

#endif  // HAS_HANDSET
