#include "board.h"
#include <SPI.h>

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
  // As in Meshtastic's T-Deck support: the shared SPI bus is started here, for
  // the radio, before the screen. The screen library then reuses the same
  // global SPI object.
  SPI.begin(LORA_SCK, LORA_MISO, LORA_MOSI, LORA_NSS);
  SPI.setFrequency(4000000);
#elif defined(BOARD_TRACKER)
  pinMode(PIN_VEXT, OUTPUT);
  digitalWrite(PIN_VEXT, PIN_VEXT_ON);
  delay(50);
#endif
}

#if defined(BOARD_TDECK)
// Runs before setup(), straight after the chip starts (Arduino core hook).
// GPIO10 powers everything on the T-Deck except the ESP32: keyboard controller,
// amplifier, SD card, backlight, trackball, microphone. Switched on later, the
// inrush pulls the supply down and the ESP32 resets on brownout. Meshtastic does
// the same in earlyInitVariant().
extern "C" void initVariant() {
  pinMode(PIN_POWER_ON, OUTPUT);
  digitalWrite(PIN_POWER_ON, HIGH);
  pinMode(LORA_NSS, OUTPUT);
  digitalWrite(LORA_NSS, HIGH);
  pinMode(PIN_SD_CS, OUTPUT);
  digitalWrite(PIN_SD_CS, HIGH);
  pinMode(TFT_CS_PIN, OUTPUT);
  digitalWrite(TFT_CS_PIN, HIGH);
  delay(100);
}
#endif
