#include "board.h"
#if HAS_GPS
#include "gps.h"
#include "beacon.h"
#include "debug.h"
#include <TinyGPS++.h>

static TinyGPSPlus parser;
static HardwareSerial& port = Serial1;
static volatile bool present = false;
static volatile bool fix = false;
static volatile uint8_t sats = 0;

// Listen at one baud rate and decide whether NMEA is coming in
static bool probe(uint32_t baud) {
  port.end();
  port.begin(baud, SERIAL_8N1, GPS_RX_PIN, GPS_TX_PIN);
  uint32_t start = millis();
  uint32_t dollars = 0, good = 0;
  while (millis() - start < 2500) {
    while (port.available()) {
      char c = port.read();
      if (c == '$') dollars++;
      if (parser.encode(c)) good++;
    }
    if (good >= 1 || dollars >= 3) return true;
    vTaskDelay(pdMS_TO_TICKS(20));
  }
  return false;
}

static void gpsTask(void*) {
  // The receiver may still be booting when the board powers up
  vTaskDelay(pdMS_TO_TICKS(1000));
  if (probe(GPS_BAUD_1) || (GPS_BAUD_2 != GPS_BAUD_1 && probe(GPS_BAUD_2))) {
    present = true;
    LOG_F("[GPS] receiver found at %lu baud\n", (unsigned long)port.baudRate());
  } else {
    // The original T-Deck has no GPS: nothing to do
    port.end();
    LOG_D("[GPS] no receiver");
    vTaskDelete(nullptr);
    return;
  }

  uint32_t lastPush = 0;
  while (true) {
    while (port.available()) parser.encode(port.read());
    sats = parser.satellites.isValid() ? (uint8_t)parser.satellites.value() : 0;
    fix = parser.location.isValid() && parser.location.age() < 5000;
    // Every 10 s is plenty: the beacon goes out every few minutes
    if (fix && millis() - lastPush > 10000) {
      lastPush = millis();
      int32_t lat = (int32_t)(parser.location.lat() * 1e7);
      int32_t lon = (int32_t)(parser.location.lng() * 1e7);
      int16_t alt = parser.altitude.isValid() ? (int16_t)parser.altitude.meters() : 0;
      beaconUpdateLocation(lat, lon, alt, true);
    }
    vTaskDelay(pdMS_TO_TICKS(100));
  }
}

void gpsInit() {
#ifdef GPS_RST_PIN
  pinMode(GPS_RST_PIN, OUTPUT);
  digitalWrite(GPS_RST_PIN, HIGH);   // reset is active low
#endif
  xTaskCreatePinnedToCore(gpsTask, "gps", 4096, nullptr, 1, nullptr, 1);
}

bool gpsPresent() { return present; }
bool gpsHasFix() { return fix; }
uint8_t gpsSatellites() { return sats; }
void gpsPowerOff() { port.end(); }

#endif  // HAS_GPS
