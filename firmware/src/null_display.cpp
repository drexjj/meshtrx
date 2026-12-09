// Boards without a screen (XIAO ESP32S3 kit): the status-display API does nothing.
#include "oled_display.h"
#if !HAS_OLED && !HAS_TFT && !HAS_HANDSET

void oledInit() {}
void oledClear() {}
void oledShowMain(uint8_t, float, int16_t, int8_t, int8_t, bool, bool, bool, bool, float) {}
void oledShowMessage(const char*, const char*, uint16_t) {}
void oledShowBig(const char*, const char*) {}
void oledShowRepeater(uint8_t, float, int8_t, bool, int16_t, int8_t, uint8_t, uint8_t,
                      const char*, uint32_t, uint32_t, uint32_t) {}
void oledShowCallIncoming(const char*, const char*, const char*, int16_t, uint8_t) {}
void oledShowSosActive(uint8_t, uint8_t) {}
void oledShowSosIncoming(const char*, int32_t, int32_t, int16_t, uint8_t) {}
void oledRepeaterTxBlink(bool) {}
void oledWake() {}
bool oledIsAwake() { return false; }
void oledSleepTick() {}
void oledOff() {}

#endif
