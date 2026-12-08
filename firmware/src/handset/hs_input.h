#pragma once
// T-Deck keyboard (I2C controller) and trackball.
#include <Arduino.h>

enum HsEventType : uint8_t {
  EV_KEY,       // key: a character, '\b' backspace, '\r' enter
  EV_UP, EV_DOWN, EV_LEFT, EV_RIGHT,
  EV_PRESS,     // trackball button went down
  EV_RELEASE,   // ... and up
  EV_CLICK,     // a short press, sent after EV_RELEASE
};

struct HsEvent {
  HsEventType type;
  char key;
};

void hsInputInit();
bool hsInputPoll(HsEvent* ev);   // call often; false when nothing is waiting
bool hsButtonDown();
