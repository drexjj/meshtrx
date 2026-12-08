#pragma once
#include "../lgfx_board.h"

// The T-Deck screen: a full-frame canvas in PSRAM, pushed in one go.
LGFX_Sprite& hsCanvas();
void hsDisplayInit();
// Push the canvas. The screen shares its SPI bus with the radio, so the push
// waits for the radio to be idle (the radio mutex) — a radio transfer and a
// screen transfer at the same time would corrupt both.
void hsFlush();
void hsDrawLock();
void hsDrawUnlock();

void hsScreenOn(bool on);
bool hsScreenIsOn();
void hsSetBrightness(uint8_t level);   // 1..10

// Short notices from anywhere in the firmware (oledShowMessage), shown by the app
void hsToastPost(const char* l1, const char* l2, uint16_t ms);
bool hsToastCurrent(char* l1, char* l2, size_t n);

// Set once the handset app runs; before that (and in repeater mode) the
// display functions draw directly
extern volatile bool hsAppRunning;

// Palette (RGB565)
#define HC_BG      0x08C6   // #0E1A33 navy
#define HC_PANEL   0x1128   // #14233F
#define HC_EDGE    0x21AB   // #22355A
#define HC_TEXT    0xEF9F   // #EEF2FA
#define HC_DIM     0x8CD6   // #8E9AB3
#define HC_YELLOW  0xFDE2   // #FABE14
#define HC_ORANGE  0xF383   // #F0731C
#define HC_BLUE    0x5CDF   // #5B9BFF
#define HC_GREEN   0x5E51   // #5CCB8A
#define HC_RED     0xEA28   // #EF4444
#define HC_BLACK   0x0000
