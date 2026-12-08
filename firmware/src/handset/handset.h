#pragma once
// The T-Deck as a standalone handset: talk, read and type on the device itself.
//
// It is a client of this radio exactly like the phone app (local_link.h): it
// sends the app's commands and reads the app's notifications. Everything the
// radio does — push-to-talk, encryption, messages, channel changes — is the
// same code the phone drives.
#include <Arduino.h>

typedef void (*HandsetSendFn)(uint8_t* data, size_t len);

void handsetInit(HandsetSendFn send);
