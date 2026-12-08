#pragma once
// T-Deck audio: ES7210 microphone, MAX98357A speaker, Codec2 3200 on the device.
#include <Arduino.h>

typedef void (*HsAudioSendFn)(const uint8_t* data, size_t len);

bool hsAudioInit(HsAudioSendFn send);

// Push-to-talk. Start sends nothing itself (the app sends PTT_START first);
// stop flushes the last packet and then sends PTT_END. Abort stops at once,
// without PTT_END — for when the radio already ended the transmission.
void hsTxStart();
void hsTxStop();
void hsTxAbort();
bool hsTxActive();
uint8_t hsMicLevel();          // 0..100, for the meter

// One received voice packet: AUDIO_RX flags and the 32 Codec2 bytes
void hsRxPacket(uint8_t flags, const uint8_t* payload);
bool hsRxActive();             // something is playing
uint8_t hsRxLevel();           // 0..100

void hsBeep(uint16_t freqHz, uint16_t ms, uint8_t count = 1);
void hsSetVolume(uint8_t v);   // 0..10
void hsSetMicGain(uint8_t g);  // 0..10
