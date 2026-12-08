#include "../board.h"
#if HAS_HANDSET
#include "hs_input.h"
#include <Wire.h>

// The trackball is four hall sensors: each produces a pulse train while the
// ball rolls that way. A couple of pulses make one step, so a flick moves a
// list a few lines rather than to its end.
#define TB_PULSES_PER_STEP 2

static volatile int16_t tbCount[4];   // up, down, left, right
static void IRAM_ATTR isrUp()    { tbCount[0]++; }
static void IRAM_ATTR isrDown()  { tbCount[1]++; }
static void IRAM_ATTR isrLeft()  { tbCount[2]++; }
static void IRAM_ATTR isrRight() { tbCount[3]++; }

static bool btnState = false;
static uint32_t btnChangedAt = 0, btnDownAt = 0;
static uint32_t lastKbPoll = 0;

static HsEvent pending[16];
static uint8_t pHead = 0, pTail = 0;
static void push(HsEventType t, char k = 0) {
  uint8_t next = (pHead + 1) % 16;
  if (next == pTail) return;
  pending[pHead] = {t, k};
  pHead = next;
}

void hsInputInit() {
  Wire.begin(I2C_SDA_PIN, I2C_SCL_PIN);
  Wire.setClock(400000);
  pinMode(TB_UP_PIN, INPUT_PULLUP);
  pinMode(TB_DOWN_PIN, INPUT_PULLUP);
  pinMode(TB_LEFT_PIN, INPUT_PULLUP);
  pinMode(TB_RIGHT_PIN, INPUT_PULLUP);
  attachInterrupt(digitalPinToInterrupt(TB_UP_PIN), isrUp, FALLING);
  attachInterrupt(digitalPinToInterrupt(TB_DOWN_PIN), isrDown, FALLING);
  attachInterrupt(digitalPinToInterrupt(TB_LEFT_PIN), isrLeft, FALLING);
  attachInterrupt(digitalPinToInterrupt(TB_RIGHT_PIN), isrRight, FALLING);
  pinMode(PIN_USER_BTN, INPUT_PULLUP);
  pinMode(KB_INT_PIN, INPUT_PULLUP);
}

bool hsButtonDown() { return btnState; }

bool hsInputPoll(HsEvent* ev) {
  // Trackball button, debounced
  bool raw = digitalRead(PIN_USER_BTN) == LOW;
  if (raw != btnState) {
    if (!btnChangedAt) btnChangedAt = millis() ? millis() : 1;
    else if (millis() - btnChangedAt > 20) {
      btnState = raw;
      btnChangedAt = 0;
      if (raw) { btnDownAt = millis(); push(EV_PRESS); }
      else {
        push(EV_RELEASE);
        if (millis() - btnDownAt < 400) push(EV_CLICK);
      }
    }
  } else {
    btnChangedAt = 0;
  }

  // Trackball rolls
  static const HsEventType dirs[4] = {EV_UP, EV_DOWN, EV_LEFT, EV_RIGHT};
  for (int i = 0; i < 4; i++) {
    if (tbCount[i] >= TB_PULSES_PER_STEP) {
      noInterrupts();
      tbCount[i] -= TB_PULSES_PER_STEP;
      interrupts();
      push(dirs[i]);
    }
  }

  // Keyboard: the controller hands over one character per read, 0 when idle
  if (millis() - lastKbPoll > 25) {
    lastKbPoll = millis();
    if (Wire.requestFrom((uint8_t)KB_I2C_ADDR, (uint8_t)1) == 1) {
      char c = Wire.read();
      if (c == 0x0D || c == 0x0A) push(EV_KEY, '\r');
      else if (c == 0x08 || c == 0x7F) push(EV_KEY, '\b');
      else if (c >= 0x20 && c < 0x7F) push(EV_KEY, c);
    }
  }

  if (pTail == pHead) return false;
  *ev = pending[pTail];
  pTail = (pTail + 1) % 16;
  return true;
}

#endif  // HAS_HANDSET
