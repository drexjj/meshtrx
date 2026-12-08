#pragma once
#include <stdint.h>

// On-board GPS (T-Deck Plus, Wireless Tracker). Feeds our position to the beacon,
// the same way the phone app does with BLE_CMD_LOCATION_UPD, so a radio with
// its own GPS shows up on everyone's map without a phone.
void gpsInit();
bool gpsPresent();            // a receiver answered at start-up
bool gpsHasFix();
uint8_t gpsSatellites();
void gpsPowerOff();
