#include "board.h"

void boardInit() {
#if PIN_LED >= 0
  pinMode(PIN_LED, OUTPUT);
  digitalWrite(PIN_LED, LOW);
#endif

#if defined(BOARD_TDECK)
  // Everything on the T-Deck except the ESP32 itself hangs off this switch:
  // screen, keyboard controller, microphone, amplifier, GPS.
  pinMode(PIN_POWER_ON, OUTPUT);
  digitalWrite(PIN_POWER_ON, HIGH);
  // Radio, screen and SD card share one SPI bus. Every chip select must sit high
  // before the first transfer, or two devices answer at once — the SD card in
  // particular, which nobody else ever selects.
  pinMode(PIN_SD_CS, OUTPUT);
  digitalWrite(PIN_SD_CS, HIGH);
  pinMode(TFT_CS_PIN, OUTPUT);
  digitalWrite(TFT_CS_PIN, HIGH);
  pinMode(LORA_NSS, OUTPUT);
  digitalWrite(LORA_NSS, HIGH);
  // The keyboard controller needs a moment after power-up before it answers
  delay(300);
#elif defined(BOARD_TRACKER)
  pinMode(PIN_VEXT, OUTPUT);
  digitalWrite(PIN_VEXT, PIN_VEXT_ON);
  delay(50);
#endif
}
