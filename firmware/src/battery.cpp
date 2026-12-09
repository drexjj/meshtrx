#include "battery.h"
#include <Arduino.h>

static bool batInit = false;

void batteryInit() {
#if BAT_ADC_CTRL_PIN >= 0
  pinMode(BAT_ADC_CTRL_PIN, OUTPUT);
  digitalWrite(BAT_ADC_CTRL_PIN, !BAT_ADC_CTRL_ON);
#endif
#if defined(BAT_ADC_ATTEN) && BAT_ADC_PIN >= 0
  analogSetPinAttenuation(BAT_ADC_PIN, BAT_ADC_ATTEN);
#endif
  batInit = true;
}

float batteryReadVoltage() {
#if BAT_ADC_PIN < 0
  return 0;   // no battery sensing on this board
#endif
  if (!batInit) batteryInit();
#if BAT_ADC_CTRL_PIN >= 0
  digitalWrite(BAT_ADC_CTRL_PIN, BAT_ADC_CTRL_ON);
  delay(10);
#endif
  // Усреднение 8 замеров для стабильности
  int sum = 0;
  for (int i = 0; i < 8; i++) {
#if defined(BOARD_TDECK) || defined(BOARD_TRACKER) || defined(BOARD_T3S3)
    sum += analogReadMilliVolts(BAT_ADC_PIN);   // calibrated, any attenuation
#else
    sum += analogRead(BAT_ADC_PIN);
#endif
    delayMicroseconds(500);
  }
  int raw = sum / 8;
#if BAT_ADC_CTRL_PIN >= 0
  digitalWrite(BAT_ADC_CTRL_PIN, !BAT_ADC_CTRL_ON);
#endif
  // Множитель делителя подобран замером: у V3 и V4 разные номиналы, и общая
  // константа давала на V4 завышение — 4,35 В там, где на клеммах 4,20.
#if defined(BOARD_TDECK) || defined(BOARD_TRACKER) || defined(BOARD_T3S3)
  // Their divider ratios (from the Meshtastic project) apply to calibrated millivolts
  return raw / 1000.0f * BAT_DIVIDER;
#else
  return (raw / 4095.0f) * 3.3f * BAT_DIVIDER;
#endif
}

uint8_t batteryReadPercent() {
  float v = batteryReadVoltage();
  if (v > 4.1f) return 100;
  if (v < 3.0f) return 0;
  return (uint8_t)((v - 3.0f) / 1.2f * 100.0f);
}
