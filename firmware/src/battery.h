#pragma once

// Battery divider ratio and ADC pins are per board (board.h).
// V3: 5.55 — average over two units (4.03 → 4.15, 4.11 → 4.21).
// V4: the same 5.55 read 4.35 V at a real 4.20, hence 5.55 x 4.20 / 4.35.
#include "board.h"
#include <stdint.h>

void batteryInit();
float batteryReadVoltage();    // напряжение (3.0-4.2V)
uint8_t batteryReadPercent();  // 0-100%
