#pragma once
#include <Arduino.h>

// A client of the radio that lives inside the firmware itself: the T-Deck's
// handset. It speaks exactly the phone app's protocol (ble_service.h): commands
// go to the same handler as Bluetooth and the cable, and every notification sent
// to the phone is copied here. So the handset reuses all of the radio logic —
// push-to-talk, messages, channels, scans, keys — without a second copy of it.
//
// On boards without a handset the queue is never created and every call is a
// no-op.

#define LOCAL_LINK_MAX_PACKET 192

void localLinkInit();
bool localLinkActive();
void localLinkSetActive(bool on);
// Radio → handset (called from bleSendNotify). Never blocks; false if full.
bool localLinkSend(const uint8_t* data, size_t len);
// Handset side: next notification, waiting up to waitMs. Returns its length, 0 if none.
size_t localLinkReceive(uint8_t* buf, size_t maxLen, uint32_t waitMs);
