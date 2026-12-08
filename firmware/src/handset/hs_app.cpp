// The T-Deck handset app: four screens (Talk, Chat, People, Setup), driven by
// the trackball and the keyboard.
//
//   trackball left/right  switch screens
//   trackball up/down     move through lists, scroll the chat
//   trackball press       Talk: hold to talk. Elsewhere: select
//   keyboard              type a message (from any screen), edit a setting
//
// It talks to the radio through the same protocol as the phone app.
#include "../board.h"
#if HAS_HANDSET
#include "handset.h"
#include "hs_display.h"
#include "hs_input.h"
#include "hs_audio.h"
#include "../local_link.h"
#include "../ble_service.h"
#include "../lora_radio.h"
#include "../crypto.h"
#include "../beacon.h"
#include "../packet.h"
#include "../audio_codec.h"
#include "../version.h"
#include "../debug.h"
#include "../gps.h"
#include <ArduinoJson.h>
#include <Preferences.h>
#include <math.h>

extern uint8_t currentChannel;
extern void meshPowerOff();

static HandsetSendFn sendCb = nullptr;
static void cmd(const uint8_t* d, size_t n) { sendCb((uint8_t*)d, n); }
static void cmd1(uint8_t c) { cmd(&c, 1); }
static void cmd2(uint8_t c, uint8_t v) { uint8_t b[2] = {c, v}; cmd(b, 2); }

// ================================================================ state

enum Screen : uint8_t { SCR_TALK, SCR_CHAT, SCR_PEOPLE, SCR_SETUP, SCR_COUNT };
static const char* SCREEN_NAMES[SCR_COUNT] = {"Talk", "Chat", "People", "Setup"};
static Screen screen = SCR_TALK;

struct Peer {
  uint8_t id[4];
  char name[10];
  int32_t lat, lon;
  int16_t rssi;
  int8_t snr;
  uint8_t battery;
  uint8_t flags;
  uint32_t heardMs;
};
#define MAX_PEERS 24
static Peer peers[MAX_PEERS];
static uint8_t peerCount = 0;

enum MsgStatus : uint8_t { MS_IN, MS_SENT, MS_DELIVERED, MS_STORED, MS_NOREPLY, MS_ALL };
struct Msg {
  char from[10];
  char text[86];
  uint32_t atMs;
  uint16_t peer;      // the other side (0 = everyone)
  uint8_t seq;
  uint8_t status;
  uint8_t tries;
  bool mine;
  bool toMe;
  bool encrypted;
};
#define MAX_MSGS 60
static Msg msgs[MAX_MSGS];
static uint8_t msgCount = 0;        // oldest first
static uint8_t unread = 0;
static uint8_t txSeq = 0;

// Radio status (from the radio's notifications)
static int16_t rssi = 0;
static int8_t snr = 0;
static uint8_t batt10 = 0;          // volts x 10, 0 = unknown
static char callSign[10] = "";
static int8_t txPower = TX_POWER_DBM;
static bool keySet = false;
static uint8_t keyFp[4];
static char fwVersion[24] = FW_VERSION;

// Voice
static bool talking = false;
static uint32_t talkStartMs = 0;
static uint16_t talkerId = 0;
static uint32_t talkerLastMs = 0;
static char lastHeardName[10] = "";
static uint32_t lastHeardMs = 0;

// Calls
static bool callRinging = false;
static uint8_t callSeq = 0, callType = 0;
static char callFrom[10] = "";
static uint32_t callAtMs = 0, callRingMs = 0;

// Chat input and view
static char input[86] = "";
static uint16_t chatPeer = 0;       // 0 = everyone
static int chatScroll = 0;          // messages scrolled up from the newest
static bool picking = false;        // choosing who to write to
static int pickIndex = 0;

// Lists
static int peopleIndex = 0;
static int setupIndex = 0;

// Setup editing
enum SetupItem : uint8_t {
  SI_CALLSIGN, SI_CHANNEL, SI_CHANNEL_ALL, SI_SCAN, SI_POWER, SI_VOLUME, SI_MIC,
  SI_BRIGHT, SI_KEY, SI_BT, SI_GPS, SI_OFF, SI_VERSION, SI_COUNT
};
static bool editing = false;
static int editValue = 0;
static char editText[65] = "";
static uint32_t confirmUntil = 0;
static int confirmItem = -1;

// Channel scan
static bool scanShown = false;
static bool scanning = false;
static uint8_t scanBest = 0;
static int8_t scanLevels[NUM_CHANNELS];

// Local settings
static uint8_t volume = 6, micGain = 5, brightness = 8;

static uint32_t lastInputMs = 0;
static bool dirty = true;
#define SCREEN_TIMEOUT_MS 60000

// ================================================================ helpers

static uint16_t shortId(const uint8_t* id4) { return id4[2] | (id4[3] << 8); }

static Peer* findPeer(uint16_t sid) {
  for (int i = 0; i < peerCount; i++) if (shortId(peers[i].id) == sid) return &peers[i];
  return nullptr;
}

static void nameOf(uint16_t sid, char* out, size_t n) {
  if (sid == 0) { snprintf(out, n, "Everyone"); return; }
  Peer* p = findPeer(sid);
  if (p && p->name[0]) snprintf(out, n, "%s", p->name);
  else snprintf(out, n, "TX-%02X%02X", sid & 0xFF, sid >> 8);
}

// The fonts have ASCII only: anything else becomes '?'
static void sanitize(char* s) {
  char* w = s;
  for (const char* r = s; *r; r++) {
    unsigned char c = *r;
    if (c < 0x80) { *w++ = (c < 0x20) ? ' ' : c; continue; }
    if ((c & 0xC0) == 0x80) continue;   // continuation byte
    *w++ = '?';
  }
  *w = 0;
}

static void ago(uint32_t ms, char* out, size_t n) {
  uint32_t s = (millis() - ms) / 1000;
  if (s < 60) snprintf(out, n, "now");
  else if (s < 3600) snprintf(out, n, "%lum ago", (unsigned long)(s / 60));
  else snprintf(out, n, "%luh ago", (unsigned long)(s / 3600));
}

// Distance in miles between two e7 positions
static float miles(int32_t lat1, int32_t lon1, int32_t lat2, int32_t lon2) {
  const float R = 3958.8f;
  float a1 = lat1 * 1e-7f * DEG_TO_RAD, a2 = lat2 * 1e-7f * DEG_TO_RAD;
  float dl = (lat2 - lat1) * 1e-7f * DEG_TO_RAD, dn = (lon2 - lon1) * 1e-7f * DEG_TO_RAD;
  float h = sinf(dl / 2) * sinf(dl / 2) + cosf(a1) * cosf(a2) * sinf(dn / 2) * sinf(dn / 2);
  return 2 * R * atan2f(sqrtf(h), sqrtf(1 - h));
}

static Msg* addMsg() {
  if (msgCount == MAX_MSGS) {
    memmove(&msgs[0], &msgs[1], sizeof(Msg) * (MAX_MSGS - 1));
    msgCount--;
  }
  Msg* m = &msgs[msgCount++];
  memset(m, 0, sizeof(*m));
  m->atMs = millis();
  return m;
}

static void wake() {
  lastInputMs = millis();
  if (!hsScreenIsOn()) { hsScreenOn(true); }
  dirty = true;
}

static void saveLocal() {
  Preferences p;
  p.begin("handset", false);
  p.putUChar("vol", volume);
  p.putUChar("mic", micGain);
  p.putUChar("bright", brightness);
  p.end();
}

static void loadLocal() {
  Preferences p;
  p.begin("handset", true);
  volume = p.getUChar("vol", 6);
  micGain = p.getUChar("mic", 5);
  brightness = p.getUChar("bright", 8);
  p.end();
  hsSetVolume(volume);
  hsSetMicGain(micGain);
  hsSetBrightness(brightness);
}

static void sendSettingsJson(const char* json) {
  uint8_t b[130];
  size_t n = strlen(json);
  if (n > sizeof(b) - 1) return;
  b[0] = BLE_CMD_SET_SETTINGS;
  memcpy(b + 1, json, n);
  cmd(b, n + 1);
}

// ================================================================ sending

static void sendText(const char* text, uint16_t dest, Msg* existing = nullptr) {
  Msg* m = existing;
  if (!m) {
    m = addMsg();
    m->mine = true;
    snprintf(m->from, sizeof(m->from), "%s", callSign[0] ? callSign : "me");
    snprintf(m->text, sizeof(m->text), "%s", text);
    m->peer = dest;
    m->seq = ++txSeq;
    m->status = dest ? MS_SENT : MS_ALL;
  }
  m->tries++;
  m->atMs = millis();
  uint8_t b[4 + 85];
  size_t n = strlen(m->text);
  if (n > 84) n = 84;
  b[0] = BLE_CMD_SEND_MESSAGE;
  b[1] = m->seq;
  b[2] = dest & 0xFF;
  b[3] = dest >> 8;
  memcpy(b + 4, m->text, n);
  cmd(b, 4 + n);
  chatScroll = 0;
  dirty = true;
}

static void startTalk() {
  if (talking) return;
  talking = true;
  talkStartMs = millis();
  cmd1(BLE_CMD_PTT_START);   // wakes the listeners with a long preamble
  hsTxStart();
  dirty = true;
}

static void stopTalk() {
  if (!talking) return;
  talking = false;
  hsTxStop();                // the audio task sends the last packet, then PTT_END
  dirty = true;
}

// ================================================================ notifications

static void onNotify(const uint8_t* d, size_t n) {
  switch (d[0]) {
    case BLE_CMD_AUDIO_RX: {
      if (n < 4 + CODEC2_PKT_BYTES) break;
      hsRxPacket(d[1], d + 4);
      uint16_t sid = d[2] | (d[3] << 8);
      if (sid != talkerId || millis() - talkerLastMs > 2000) {
        talkerId = sid;
        nameOf(sid, lastHeardName, sizeof(lastHeardName));
        if (!hsScreenIsOn()) hsScreenOn(true), lastInputMs = millis();
      }
      talkerLastMs = lastHeardMs = millis();
      if (d[1] & PKT_FLAG_PTT_END) talkerLastMs = 0;
      dirty = true;
      break;
    }
    case BLE_CMD_PTT_END:
      // The radio stopped us: 10-second limit
      if (talking || hsTxActive()) {
        talking = false;
        hsTxAbort();
        hsToastPost("10 SECOND LIMIT", "let go and press again", 2500);
      }
      break;
    case BLE_CMD_SET_CHANNEL:
      if (n >= 2) {
        char b[24];
        snprintf(b, sizeof(b), "now on channel %u", d[1]);
        hsToastPost("CHANNEL CHANGED", b, 3000);
      }
      dirty = true;
      break;
    case BLE_CMD_STATUS_UPDATE:
      if (n >= 6) {
        rssi = (int16_t)(d[2] | (d[3] << 8));
        snr = (int8_t)d[4];
        batt10 = d[5];
        dirty = true;
      }
      break;
    case BLE_CMD_RECV_MESSAGE: {
      if (n < 3) break;
      int16_t r = (int8_t)d[1];
      const char* text = (const char*)d + 2;
      size_t tl = strnlen(text, n - 2);
      if (2 + tl + 3 > n) break;
      uint16_t sid = d[2 + tl + 1] | (d[2 + tl + 2] << 8);
      bool enc = (2 + tl + 3 < n) ? d[2 + tl + 3] : 0;
      bool toMe = (2 + tl + 4 < n) ? d[2 + tl + 4] : 0;
      uint32_t ageSec = 0;
      if (n >= 2 + tl + 5 + 4) memcpy(&ageSec, d + 2 + tl + 5, 4);   // from the inbox
      Msg* m = addMsg();
      snprintf(m->text, sizeof(m->text), "%.*s", (int)tl, text);
      sanitize(m->text);
      nameOf(sid, m->from, sizeof(m->from));
      m->peer = sid;
      m->toMe = toMe;
      m->encrypted = enc;
      m->status = MS_IN;
      if (ageSec * 1000 < millis()) m->atMs = millis() - ageSec * 1000;
      rssi = r;
      if (screen != SCR_CHAT) unread++;
      hsBeep(toMe ? 1320 : 1000, 60, 2);
      wake();
      break;
    }
    case BLE_CMD_MESSAGE_ACK:
      if (n >= 2) {
        for (int i = msgCount - 1; i >= 0; i--) {
          if (msgs[i].mine && msgs[i].seq == d[1] && msgs[i].peer) {
            msgs[i].status = (n >= 3 && d[2] == TEXT_ACK_STORED) ? MS_STORED : MS_DELIVERED;
            break;
          }
        }
        dirty = true;
      }
      break;
    case BLE_CMD_SETTINGS_RESP: {
      JsonDocument doc;
      if (deserializeJson(doc, (const char*)d + 1, n - 1)) break;
      if (doc["callsign"].is<const char*>()) {
        snprintf(callSign, sizeof(callSign), "%s", (const char*)doc["callsign"]);
        sanitize(callSign);
      }
      if (doc["tx_power"].is<int>()) txPower = doc["tx_power"];
      dirty = true;
      break;
    }
    case BLE_CMD_PEER_SEEN: {
      if (n < 32) break;
      Peer* p = nullptr;
      for (int i = 0; i < peerCount; i++) if (!memcmp(peers[i].id, d + 1, 4)) p = &peers[i];
      if (!p) {
        if (peerCount == MAX_PEERS) {   // replace the one heard longest ago
          int old = 0;
          for (int i = 1; i < peerCount; i++) if (peers[i].heardMs < peers[old].heardMs) old = i;
          p = &peers[old];
        } else {
          p = &peers[peerCount++];
        }
        memset(p, 0, sizeof(*p));
        memcpy(p->id, d + 1, 4);
      }
      memcpy(p->name, d + 5, 9);
      p->name[9] = 0;
      sanitize(p->name);
      memcpy(&p->lat, d + 14, 4);
      memcpy(&p->lon, d + 18, 4);
      memcpy(&p->rssi, d + 22, 2);
      p->snr = (int8_t)d[24];
      p->battery = d[26];
      p->flags = d[27];
      p->heardMs = millis();
      dirty = true;
      break;
    }
    case BLE_CMD_INCOMING_CALL: {
      if (n < 24) break;
      callRinging = true;
      callType = d[1];
      memcpy(callFrom, d + 6, 9);
      callFrom[9] = 0;
      sanitize(callFrom);
      callSeq = d[23];
      callAtMs = millis();
      callRingMs = 0;
      wake();
      break;
    }
    case BLE_CMD_CALL_STATUS:
      if (n >= 2) {
        static const char* st[] = {"call idle", "calling...", "accepted", "declined",
                                   "no answer", "cancelled"};
        hsToastPost("CALL", d[1] < 6 ? st[d[1]] : "status", 2500);
        if (d[1] == 0 || d[1] >= 3) callRinging = false;
      }
      break;
    case BLE_CMD_SCAN_RESULT:
      if (n >= 2 + NUM_CHANNELS) {
        scanBest = d[1];
        for (int i = 0; i < NUM_CHANNELS; i++) scanLevels[i] = (int8_t)d[2 + i];
        scanning = false;
        scanShown = true;
        dirty = true;
      }
      break;
    case BLE_CMD_KEY_STATE:
      if (n >= 6) { keySet = d[1]; memcpy(keyFp, d + 2, 4); dirty = true; }
      break;
    case BLE_CMD_CRYPTO_ALIEN:
      hsToastPost("OTHER KEY NEARBY", "someone talks with a different key", 3000);
      break;
    case BLE_CMD_FW_VERSION:
      snprintf(fwVersion, sizeof(fwVersion), "%.*s", (int)(n - 1), (const char*)d + 1);
      break;
    case BLE_CMD_FILE_RECV: {
      if (n < 9) break;
      char who[10];
      nameOf(d[7] | (d[8] << 8), who, sizeof(who));
      hsToastPost(d[1] == FILE_TYPE_PHOTO ? "PHOTO RECEIVED" : "FILE RECEIVED", who, 4000);
      break;
    }
    default:
      break;
  }
}

// ================================================================ drawing

static LGFX_Sprite* cv;

static void drawStatusBar() {
  cv->fillRect(0, 0, 320, 20, HC_PANEL);
  cv->setFont(&fonts::Font2);
  cv->setTextColor(HC_YELLOW);
  char b[48];
  snprintf(b, sizeof(b), "CH %u", currentChannel);
  cv->drawString(b, 6, 2);
  cv->setTextColor(HC_TEXT);
  snprintf(b, sizeof(b), "%.3f", loraGetFrequency(currentChannel));
  cv->drawString(b, 52, 2);
  // Right side: phone, key, GPS, battery
  int x = 314;
  cv->setTextDatum(lgfx::top_right);
  if (batt10) {
    int pct = batt10 >= 41 ? 100 : batt10 <= 30 ? 0 : (batt10 - 30) * 100 / 11;
    snprintf(b, sizeof(b), "%d%%", pct);
    cv->setTextColor(pct < 20 ? HC_RED : HC_GREEN);
    cv->drawString(b, x, 2);
    x -= cv->textWidth(b) + 8;
  }
  if (gpsPresent()) {
    cv->setTextColor(gpsHasFix() ? HC_GREEN : HC_DIM);
    cv->drawString("GPS", x, 2);
    x -= 34;
  }
  cv->setTextColor(keySet ? HC_GREEN : HC_DIM);
  cv->drawString(keySet ? "KEY" : "OPEN", x, 2);
  x -= keySet ? 34 : 42;
  if (blePhoneConnected()) {
    cv->setTextColor(HC_BLUE);
    cv->drawString("PHONE", x, 2);
  }
  cv->setTextDatum(lgfx::top_left);
}

static void drawTabs() {
  int w = 320 / SCR_COUNT;
  cv->setFont(&fonts::Font2);
  cv->setTextDatum(lgfx::middle_center);
  for (int i = 0; i < SCR_COUNT; i++) {
    bool on = i == screen;
    if (on) cv->fillRect(i * w, 21, w, 20, HC_EDGE);
    cv->setTextColor(on ? HC_YELLOW : HC_DIM);
    char b[16];
    if (i == SCR_CHAT && unread) snprintf(b, sizeof(b), "%s (%u)", SCREEN_NAMES[i], unread);
    else snprintf(b, sizeof(b), "%s", SCREEN_NAMES[i]);
    cv->drawString(b, i * w + w / 2, 31);
  }
  cv->drawFastHLine(0, 41, 320, HC_EDGE);
  cv->setTextDatum(lgfx::top_left);
}

static void drawTalk() {
  const int cx = 82, cy = 140, r = 58;
  bool rx = hsRxActive() || (millis() - talkerLastMs < 600);
  uint16_t ring = talking ? HC_RED : rx ? HC_GREEN : HC_BLUE;
  // Level halo
  uint8_t lvl = talking ? hsMicLevel() : rx ? hsRxLevel() : 0;
  if (lvl) cv->fillCircle(cx, cy, r + 4 + lvl / 6, talking ? 0x7000 : 0x0320);
  cv->fillCircle(cx, cy, r, HC_PANEL);
  cv->drawCircle(cx, cy, r, ring);
  cv->drawCircle(cx, cy, r - 1, ring);
  cv->setTextDatum(lgfx::middle_center);
  if (talking) {
    uint32_t s = (millis() - talkStartMs) / 1000;
    cv->setFont(&fonts::FreeSansBold12pt7b);
    cv->setTextColor(HC_RED);
    cv->drawString("TALK", cx, cy - 10);
    char b[16];
    snprintf(b, sizeof(b), "%lus / %d", (unsigned long)s, PTT_MAX_SECONDS);
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_TEXT);
    cv->drawString(b, cx, cy + 18);
    // Time left of the 10-second turn
    float frac = (millis() - talkStartMs) / (PTT_MAX_SECONDS * 1000.0f);
    if (frac > 1) frac = 1;
    cv->fillArc(cx, cy, r + 2, r - 3, -90, -90 + (int)(360 * frac), HC_RED);
  } else if (rx) {
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_GREEN);
    cv->drawString("LISTENING", cx, cy - 14);
    cv->setFont(&fonts::FreeSansBold9pt7b);
    cv->setTextColor(HC_TEXT);
    cv->drawString(lastHeardName, cx, cy + 10);
  } else {
    cv->setFont(&fonts::FreeSansBold12pt7b);
    cv->setTextColor(HC_BLUE);
    cv->drawString("PTT", cx, cy - 8);
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_DIM);
    cv->drawString("hold trackball", cx, cy + 18);
  }
  cv->setTextDatum(lgfx::top_left);

  // Right column
  int x = 160, y = 54;
  char b[48];
  cv->setFont(&fonts::FreeSansBold18pt7b);
  cv->setTextColor(HC_TEXT);
  snprintf(b, sizeof(b), "CH %u", currentChannel);
  cv->drawString(b, x, y);
  y += 40;
  cv->setFont(&fonts::Font2);
  cv->setTextColor(HC_DIM);
  snprintf(b, sizeof(b), "%.3f MHz  %d dBm", loraGetFrequency(currentChannel), txPower);
  cv->drawString(b, x, y);
  y += 26;
  cv->setTextColor(HC_TEXT);
  if (lastHeardMs) {
    char a[16];
    ago(lastHeardMs, a, sizeof(a));
    snprintf(b, sizeof(b), "Heard: %s, %s", lastHeardName, a);
  } else {
    snprintf(b, sizeof(b), "Nobody heard yet");
  }
  cv->drawString(b, x, y);
  y += 20;
  snprintf(b, sizeof(b), "RSSI %d  SNR %d", rssi, snr);
  cv->setTextColor(HC_DIM);
  cv->drawString(b, x, y);
  y += 20;
  int fresh = 0;
  for (int i = 0; i < peerCount; i++) if (millis() - peers[i].heardMs < 30 * 60000UL) fresh++;
  snprintf(b, sizeof(b), "%d %s nearby", fresh, fresh == 1 ? "radio" : "radios");
  cv->drawString(b, x, y);
  y += 20;
  snprintf(b, sizeof(b), "Me: %s", callSign);
  cv->drawString(b, x, y);
  cv->setTextColor(HC_DIM);
  cv->drawString("Type to send a message", x, 220);
}

// Word-wrap into at most maxLines lines of width w; returns the line count
static int wrap(const char* s, int w, char lines[][90], int maxLines) {
  int count = 0;
  const char* p = s;
  while (*p && count < maxLines) {
    int len = strlen(p), take = len;
    char tmp[90];
    while (take > 0) {
      snprintf(tmp, sizeof(tmp), "%.*s", take, p);
      if (cv->textWidth(tmp) <= w) break;
      // back up to a space if there is one
      int sp = take - 1;
      while (sp > 0 && p[sp] != ' ') sp--;
      take = sp > 0 ? sp : take - 1;
    }
    if (take <= 0) take = 1;
    snprintf(lines[count++], 90, "%.*s", take, p);
    p += take;
    while (*p == ' ') p++;
  }
  return count;
}

static void drawChat() {
  char b[64], who[12];
  cv->setFont(&fonts::Font2);
  // Who we write to
  nameOf(chatPeer, who, sizeof(who));
  cv->setTextColor(HC_DIM);
  cv->drawString("To:", 6, 46);
  cv->setTextColor(chatPeer ? HC_ORANGE : HC_TEXT);
  cv->drawString(who, 32, 46);
  cv->setTextColor(HC_DIM);
  cv->setTextDatum(lgfx::top_right);
  cv->drawString("press: change", 314, 46);
  cv->setTextDatum(lgfx::top_left);

  // Messages, newest at the bottom
  int bottom = 204, top = 66;
  int y = bottom;
  int skip = chatScroll;
  for (int i = msgCount - 1; i >= 0 && y > top; i--) {
    Msg& m = msgs[i];
    // In a private conversation, show only that person's messages
    if (chatPeer && m.peer != chatPeer) continue;
    if (skip > 0) { skip--; continue; }
    char lines[4][90];
    int nl = wrap(m.text, 296, lines, 4);
    int h = 16 + nl * 16 + 4;
    y -= h;
    if (y < top) break;
    char a[16];
    ago(m.atMs, a, sizeof(a));
    const char* st = "";
    switch (m.status) {
      case MS_SENT: st = m.tries > 1 ? " - sent again" : " - sent"; break;
      case MS_DELIVERED: st = " - delivered"; break;
      case MS_STORED: st = " - waiting on their radio"; break;
      case MS_NOREPLY: st = " - no reply"; break;
      default: break;
    }
    if (m.mine) {
      nameOf(m.peer, who, sizeof(who));
      snprintf(b, sizeof(b), "me > %s, %s%s", who, a, st);
    } else {
      snprintf(b, sizeof(b), "%s%s, %s%s", m.from, m.toMe ? " (to me)" : "", a,
               m.encrypted ? "" : " - open");
    }
    cv->setTextColor(m.mine ? HC_YELLOW : (m.toMe ? HC_ORANGE : HC_BLUE));
    cv->drawString(b, 8, y);
    cv->setTextColor(HC_TEXT);
    for (int l = 0; l < nl; l++) cv->drawString(lines[l], 14, y + 16 + l * 16);
  }
  if (msgCount == 0) {
    cv->setTextColor(HC_DIM);
    cv->drawString("No messages yet.", 8, 100);
    cv->drawString("Type below and press Enter to send.", 8, 120);
  }

  // Input line
  cv->fillRect(0, 208, 320, 32, HC_PANEL);
  cv->drawFastHLine(0, 208, 320, HC_EDGE);
  if (input[0]) {
    cv->setTextColor(HC_TEXT);
    // Show the end of a long line
    const char* show = input;
    while (cv->textWidth(show) > 290 && *show) show++;
    cv->drawString(show, 8, 216);
    int cx = 8 + cv->textWidth(show) + 1;
    if ((millis() / 500) % 2) cv->fillRect(cx, 216, 2, 15, HC_YELLOW);
  } else {
    cv->setTextColor(HC_DIM);
    cv->drawString("Type a message, Enter to send", 8, 216);
  }
  snprintf(b, sizeof(b), "%u", (unsigned)(84 - strlen(input)));
  cv->setTextColor(HC_DIM);
  cv->setTextDatum(lgfx::top_right);
  cv->drawString(b, 314, 216);
  cv->setTextDatum(lgfx::top_left);

  // Recipient picker
  if (picking) {
    int n = 1 + peerCount;
    int h = 20 * (n < 8 ? n : 8) + 10;
    cv->fillRoundRect(40, 50, 240, h, 6, HC_PANEL);
    cv->drawRoundRect(40, 50, 240, h, 6, HC_YELLOW);
    int first = pickIndex > 7 ? pickIndex - 7 : 0;
    for (int i = first; i < n && i < first + 8; i++) {
      int yy = 55 + (i - first) * 20;
      if (i == pickIndex) cv->fillRect(44, yy, 232, 20, HC_EDGE);
      uint16_t sid = i == 0 ? 0 : shortId(peers[i - 1].id);
      nameOf(sid, who, sizeof(who));
      cv->setTextColor(i == pickIndex ? HC_YELLOW : HC_TEXT);
      cv->drawString(who, 52, yy + 2);
    }
  }
}

static void drawPeople() {
  char b[64];
  cv->setFont(&fonts::Font2);
  if (peerCount == 0) {
    cv->setTextColor(HC_DIM);
    cv->drawString("Nobody heard yet.", 10, 60);
    cv->drawString("Radios announce themselves every few", 10, 84);
    cv->drawString("minutes; this screen asks them to reply now.", 10, 102);
    return;
  }
  // Most recently heard first
  int order[MAX_PEERS];
  for (int i = 0; i < peerCount; i++) order[i] = i;
  for (int i = 1; i < peerCount; i++)
    for (int j = i; j > 0 && peers[order[j]].heardMs > peers[order[j - 1]].heardMs; j--) {
      int t = order[j]; order[j] = order[j - 1]; order[j - 1] = t;
    }
  if (peopleIndex >= peerCount) peopleIndex = peerCount - 1;
  int first = peopleIndex > 4 ? peopleIndex - 4 : 0;
  for (int k = first; k < peerCount && k < first + 5; k++) {
    Peer& p = peers[order[k]];
    int y = 46 + (k - first) * 38;
    if (k == peopleIndex) cv->fillRoundRect(4, y, 312, 36, 4, HC_EDGE);
    cv->setTextColor(HC_TEXT);
    cv->setFont(&fonts::FreeSansBold9pt7b);
    cv->drawString(p.name, 10, y + 3);
    cv->setFont(&fonts::Font2);
    cv->setTextDatum(lgfx::top_right);
    snprintf(b, sizeof(b), "RSSI %d  SNR %d", p.rssi, p.snr);
    cv->setTextColor(HC_DIM);
    cv->drawString(b, 310, y + 3);
    cv->setTextDatum(lgfx::top_left);
    char a[16], dist[20] = "";
    ago(p.heardMs, a, sizeof(a));
    int32_t myLat = beaconGetLat(), myLon = beaconGetLon();
    if ((p.flags & BEACON_FLAG_GPS_VALID) && (myLat || myLon)) {
      float mi = miles(myLat, myLon, p.lat, p.lon);
      if (mi < 0.1f) snprintf(dist, sizeof(dist), "%d ft - ", (int)(mi * 5280));
      else snprintf(dist, sizeof(dist), "%.1f mi - ", mi);
    }
    char bat[12] = "";
    if (p.battery <= 100) snprintf(bat, sizeof(bat), "%u%% - ", p.battery);
    snprintf(b, sizeof(b), "%s%s%s%s", dist, bat, a,
             (p.flags & BEACON_FLAG_REPEATER) ? " - repeater" : "");
    cv->drawString(b, 10, y + 20);
  }
  cv->setTextColor(HC_DIM);
  cv->drawString("Press to send a message", 10, 226);
}

static const char* setupLabel(int i) {
  static const char* L[SI_COUNT] = {
    "Call sign", "Channel", "Move my group here", "Find a quiet channel", "TX power",
    "Volume", "Mic gain", "Brightness", "Group key", "Bluetooth", "GPS", "Power off", "Firmware"};
  return L[i];
}

static void setupValue(int i, char* b, size_t n) {
  bool ed = editing && i == setupIndex;
  switch (i) {
    case SI_CALLSIGN: snprintf(b, n, "%s", ed ? editText : callSign); break;
    case SI_CHANNEL: {
      int ch = ed ? editValue : currentChannel;
      snprintf(b, n, "%d  %.3f MHz", ch, loraGetFrequency(ch));
      break;
    }
    case SI_CHANNEL_ALL: snprintf(b, n, "%s", confirmItem == i ? "press again" : "to CH now"); break;
    case SI_SCAN: snprintf(b, n, "%s", scanning ? "listening..." : "about 5 s"); break;
    case SI_POWER: snprintf(b, n, "%d dBm", ed ? editValue : txPower); break;
    case SI_VOLUME: snprintf(b, n, "%d / 10", ed ? editValue : volume); break;
    case SI_MIC: snprintf(b, n, "%d / 10", ed ? editValue : micGain); break;
    case SI_BRIGHT: snprintf(b, n, "%d / 10", ed ? editValue : brightness); break;
    case SI_KEY:
      if (ed) snprintf(b, n, "%s", editText[0] ? "********" : "(empty: off)");
      else if (keySet) snprintf(b, n, "on  %02X%02X%02X%02X", keyFp[0], keyFp[1], keyFp[2], keyFp[3]);
      else snprintf(b, n, "off (open air)");
      break;
    case SI_BT: snprintf(b, n, "%s  PIN %04lu", bleGetDeviceName().c_str(), (unsigned long)bleGetPin()); break;
    case SI_GPS:
      if (!gpsPresent()) snprintf(b, n, "none");
      else if (gpsHasFix()) snprintf(b, n, "fix, %u sats", gpsSatellites());
      else snprintf(b, n, "searching, %u sats", gpsSatellites());
      break;
    case SI_OFF: snprintf(b, n, "%s", confirmItem == i ? "press again" : ""); break;
    case SI_VERSION: snprintf(b, n, "%s", fwVersion); break;
  }
}

static void drawSetup() {
  char b[48];
  cv->setFont(&fonts::Font2);
  int first = setupIndex > 6 ? setupIndex - 6 : 0;
  for (int i = first; i < SI_COUNT && i < first + 7; i++) {
    int y = 46 + (i - first) * 24;
    bool sel = i == setupIndex;
    if (sel) cv->fillRect(0, y, 320, 23, editing ? 0x5180 : HC_EDGE);
    cv->setTextColor(sel ? HC_YELLOW : HC_TEXT);
    cv->drawString(setupLabel(i), 8, y + 4);
    setupValue(i, b, sizeof(b));
    cv->setTextDatum(lgfx::top_right);
    cv->setTextColor(sel && editing ? HC_ORANGE : HC_DIM);
    cv->drawString(b, 312, y + 4);
    cv->setTextDatum(lgfx::top_left);
  }
  cv->setTextColor(HC_DIM);
  const char* hint = !editing ? "Press to change" :
    (setupIndex == SI_CALLSIGN || setupIndex == SI_KEY) ? "Type, then Enter" :
    "Up/down to change, press to save";
  cv->drawString(hint, 8, 222);

  if (scanShown) {
    cv->fillRoundRect(6, 50, 308, 160, 6, HC_PANEL);
    cv->drawRoundRect(6, 50, 308, 160, 6, HC_YELLOW);
    cv->setTextColor(HC_TEXT);
    snprintf(b, sizeof(b), "Quietest: CH %u  %.3f MHz", scanBest, loraGetFrequency(scanBest));
    cv->drawString(b, 14, 56);
    // One bar per channel: taller = noisier
    int bw = 296 / NUM_CHANNELS;
    if (bw < 1) bw = 1;
    for (int c = 0; c < NUM_CHANNELS; c++) {
      int lvl = scanLevels[c];              // about -128 .. -40 dBm
      int h = (lvl + 128) * 100 / 88;
      if (h < 2) h = 2; if (h > 100) h = 100;
      cv->fillRect(12 + c * bw, 180 - h, bw > 1 ? bw - 1 : 1, h,
                   c == scanBest ? HC_GREEN : c == currentChannel ? HC_YELLOW : HC_BLUE);
    }
    cv->setTextColor(HC_DIM);
    cv->drawString("Press: switch to it   Left: close", 14, 188);
  }
}

static void drawOverlays() {
  // Incoming call
  if (callRinging) {
    cv->fillRoundRect(20, 70, 280, 100, 8, HC_PANEL);
    cv->drawRoundRect(20, 70, 280, 100, 8, HC_GREEN);
    cv->setTextDatum(lgfx::middle_center);
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_GREEN);
    static const char* kinds[] = {"ALL CALL", "PRIVATE CALL", "GROUP CALL", "SOS"};
    cv->drawString(callType < 4 ? kinds[callType] : "CALL", 160, 88);
    cv->setFont(&fonts::FreeSansBold12pt7b);
    cv->setTextColor(HC_TEXT);
    cv->drawString(callFrom, 160, 118);
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_DIM);
    cv->drawString("Press: answer    Backspace: decline", 160, 150);
    cv->setTextDatum(lgfx::top_left);
  }
  // Notices
  char a[40], b[40];
  if (hsToastCurrent(a, b, sizeof(a))) {
    sanitize(a); sanitize(b);
    cv->fillRect(0, 196, 320, 44, HC_YELLOW);
    cv->setFont(&fonts::Font2);
    cv->setTextColor(HC_BLACK);
    cv->drawString(a, 8, 200);
    cv->drawString(b, 8, 218);
  }
}

static void render() {
  hsDrawLock();
  cv = &hsCanvas();
  cv->fillScreen(HC_BG);
  drawStatusBar();
  drawTabs();
  switch (screen) {
    case SCR_TALK: drawTalk(); break;
    case SCR_CHAT: drawChat(); break;
    case SCR_PEOPLE: drawPeople(); break;
    case SCR_SETUP: drawSetup(); break;
    default: break;
  }
  drawOverlays();
  hsFlush();
  hsDrawUnlock();
}

// ================================================================ input

static void goScreen(int s) {
  screen = (Screen)((s + SCR_COUNT) % SCR_COUNT);
  editing = false;
  picking = false;
  scanShown = false;
  confirmItem = -1;
  if (screen == SCR_CHAT) { unread = 0; chatScroll = 0; }
  if (screen == SCR_PEOPLE) {
    static uint32_t lastAsk = 0;
    if (!lastAsk || millis() - lastAsk > 30000) {   // the radio limits replies anyway
      lastAsk = millis();
      cmd1(BLE_CMD_SCAN_PEERS);
    }
  }
}

static void typeKey(char k) {
  size_t n = strlen(input);
  if (k == '\b') { if (n) input[n - 1] = 0; }
  else if (k == '\r') {
    if (n) {
      sendText(input, chatPeer);
      input[0] = 0;
    }
  } else if (n < 84) {
    input[n] = k;
    input[n + 1] = 0;
  }
}

static bool confirm(int item) {
  if (confirmItem == item && millis() < confirmUntil) { confirmItem = -1; return true; }
  confirmItem = item;
  confirmUntil = millis() + 3000;
  return false;
}

static void setupSelect() {
  if (scanShown) {
    if (scanBest != currentChannel) cmd2(BLE_CMD_SET_CHANNEL, scanBest);
    scanShown = false;
    return;
  }
  int i = setupIndex;
  if (!editing) {
    switch (i) {
      case SI_CALLSIGN: editing = true; snprintf(editText, sizeof(editText), "%s", callSign); break;
      case SI_CHANNEL: editing = true; editValue = currentChannel; break;
      case SI_CHANNEL_ALL: if (confirm(i)) cmd2(BLE_CMD_SET_CHANNEL_ALL, currentChannel); break;
      case SI_SCAN:
        if (!scanning) {
          scanning = true;
          render();                     // show "listening..." before the radio goes quiet
          cmd1(BLE_CMD_SCAN_CHANNELS);  // blocks for the scan; the result arrives as a notice
        }
        break;
      case SI_POWER: editing = true; editValue = txPower; break;
      case SI_VOLUME: editing = true; editValue = volume; break;
      case SI_MIC: editing = true; editValue = micGain; break;
      case SI_BRIGHT: editing = true; editValue = brightness; break;
      case SI_KEY: editing = true; editText[0] = 0; break;
      case SI_OFF: if (confirm(i)) meshPowerOff(); break;
      default: break;
    }
    return;
  }
  // Save
  char json[64];
  switch (i) {
    case SI_CALLSIGN:
      if (editText[0]) {
        snprintf(json, sizeof(json), "{\"callsign\":\"%s\"}", editText);
        sendSettingsJson(json);
        snprintf(callSign, sizeof(callSign), "%s", editText);
      }
      break;
    case SI_CHANNEL: cmd2(BLE_CMD_SET_CHANNEL, (uint8_t)editValue); break;
    case SI_POWER:
      snprintf(json, sizeof(json), "{\"tx_power\":%d}", editValue);
      sendSettingsJson(json);
      txPower = editValue;
      break;
    case SI_VOLUME: volume = editValue; hsSetVolume(volume); saveLocal(); hsBeep(1000, 120); break;
    case SI_MIC: micGain = editValue; hsSetMicGain(micGain); saveLocal(); break;
    case SI_BRIGHT: brightness = editValue; hsSetBrightness(brightness); saveLocal(); break;
    case SI_KEY: {
      // A passphrase: the radio derives the key from it (like the app's "code word")
      uint8_t b[2 + 64];
      size_t n = strlen(editText);
      if (n == 0) { cmd1(BLE_CMD_SET_KEY); }
      else { b[0] = BLE_CMD_SET_KEY; b[1] = 0x01; memcpy(b + 2, editText, n); cmd(b, 2 + n); }
      memset(editText, 0, sizeof(editText));
      hsToastPost("GROUP KEY", n ? "set - everyone needs the same phrase" : "removed", 3000);
      break;
    }
  }
  editing = false;
}

static void setupAdjust(int d) {
  switch (setupIndex) {
    case SI_CHANNEL: editValue = (editValue + d + NUM_CHANNELS) % NUM_CHANNELS; break;
    case SI_POWER: editValue = constrain(editValue + d, MIN_TX_POWER_DBM, MAX_TX_POWER_DBM); break;
    case SI_VOLUME: case SI_MIC: editValue = constrain(editValue + d, 0, 10); break;
    case SI_BRIGHT:
      editValue = constrain(editValue + d, 1, 10);
      hsSetBrightness(editValue);   // preview
      break;
  }
}

static void handleEvent(const HsEvent& e) {
  bool wasOff = !hsScreenIsOn();
  wake();
  // Push-to-talk works even with the screen dark
  if (screen == SCR_TALK && !callRinging) {
    if (e.type == EV_PRESS) { startTalk(); return; }
    if (e.type == EV_RELEASE) { stopTalk(); return; }
    if (e.type == EV_CLICK) return;
  }
  if (wasOff && e.type != EV_KEY) return;   // the first touch only lights the screen

  if (callRinging) {
    if (e.type == EV_CLICK) { cmd2(BLE_CMD_CALL_ACCEPT, callSeq); callRinging = false; goScreen(SCR_TALK); }
    if (e.type == EV_KEY && e.key == '\b') { cmd2(BLE_CMD_CALL_REJECT, callSeq); callRinging = false; }
    return;
  }

  // Editing a text setting takes the keyboard
  if (screen == SCR_SETUP && editing && (setupIndex == SI_CALLSIGN || setupIndex == SI_KEY)) {
    if (e.type == EV_KEY) {
      size_t n = strlen(editText);
      size_t max = setupIndex == SI_CALLSIGN ? 8 : 64;
      if (e.key == '\r') setupSelect();
      else if (e.key == '\b') { if (n) editText[n - 1] = 0; }
      else if (n < max && e.key != '"' && e.key != '\\') { editText[n] = e.key; editText[n + 1] = 0; }
      return;
    }
    if (e.type == EV_CLICK) { setupSelect(); return; }
    if (e.type == EV_LEFT || e.type == EV_RIGHT) { editing = false; return; }
    return;
  }

  // Typing anywhere goes to the chat
  if (e.type == EV_KEY) {
    if (screen != SCR_CHAT) goScreen(SCR_CHAT);
    typeKey(e.key);
    return;
  }

  switch (screen) {
    case SCR_TALK:
      if (e.type == EV_LEFT) goScreen(screen - 1);
      if (e.type == EV_RIGHT) goScreen(screen + 1);
      break;
    case SCR_CHAT:
      if (picking) {
        if (e.type == EV_UP && pickIndex > 0) pickIndex--;
        if (e.type == EV_DOWN && pickIndex < peerCount) pickIndex++;
        if (e.type == EV_CLICK) {
          chatPeer = pickIndex == 0 ? 0 : shortId(peers[pickIndex - 1].id);
          picking = false;
          chatScroll = 0;
        }
        if (e.type == EV_LEFT || e.type == EV_RIGHT) picking = false;
        break;
      }
      if (e.type == EV_UP) chatScroll++;
      if (e.type == EV_DOWN && chatScroll > 0) chatScroll--;
      if (e.type == EV_CLICK) { picking = true; pickIndex = 0; }
      if (e.type == EV_LEFT) goScreen(screen - 1);
      if (e.type == EV_RIGHT) goScreen(screen + 1);
      break;
    case SCR_PEOPLE:
      if (e.type == EV_UP && peopleIndex > 0) peopleIndex--;
      if (e.type == EV_DOWN && peopleIndex < peerCount - 1) peopleIndex++;
      if (e.type == EV_CLICK && peerCount) {
        // the list is drawn most-recent first; find the same peer
        int order[MAX_PEERS];
        for (int i = 0; i < peerCount; i++) order[i] = i;
        for (int i = 1; i < peerCount; i++)
          for (int j = i; j > 0 && peers[order[j]].heardMs > peers[order[j - 1]].heardMs; j--) {
            int t = order[j]; order[j] = order[j - 1]; order[j - 1] = t;
          }
        chatPeer = shortId(peers[order[peopleIndex]].id);
        goScreen(SCR_CHAT);
      }
      if (e.type == EV_LEFT) goScreen(screen - 1);
      if (e.type == EV_RIGHT) goScreen(screen + 1);
      break;
    case SCR_SETUP:
      if (scanShown) {
        if (e.type == EV_CLICK) setupSelect();
        if (e.type == EV_LEFT || e.type == EV_RIGHT) scanShown = false;
        break;
      }
      if (editing) {
        if (e.type == EV_UP) setupAdjust(+1);
        if (e.type == EV_DOWN) setupAdjust(-1);
        if (e.type == EV_CLICK) setupSelect();
        if (e.type == EV_LEFT || e.type == EV_RIGHT) {
          editing = false;
          hsSetBrightness(brightness);   // undo a preview
        }
        break;
      }
      if (e.type == EV_UP && setupIndex > 0) setupIndex--;
      if (e.type == EV_DOWN && setupIndex < SI_COUNT - 1) setupIndex++;
      if (e.type == EV_CLICK) setupSelect();
      if (e.type == EV_LEFT) goScreen(screen - 1);
      if (e.type == EV_RIGHT) goScreen(screen + 1);
      break;
    default:
      break;
  }
}

// ================================================================ task

static void tick() {
  uint32_t now = millis();
  // Messages to one person: send once more if no answer, then give up
  for (int i = 0; i < msgCount; i++) {
    Msg& m = msgs[i];
    if (!m.mine || m.status != MS_SENT || !m.peer) continue;
    if (now - m.atMs > 10000) {
      if (m.tries < 2) sendText(nullptr, m.peer, &m);
      else { m.status = MS_NOREPLY; dirty = true; }
    }
  }
  // Ring for an incoming call
  if (callRinging) {
    if (now - callAtMs > CALL_TIMEOUT_SEC * 1000UL) { callRinging = false; dirty = true; }
    else if (!callRingMs || now - callRingMs > 3000) { callRingMs = now; hsBeep(880, 180, 3); }
  }
  // Screen timeout (not while talking or listening)
  if (hsScreenIsOn() && !talking && !hsRxActive() && !callRinging &&
      now - lastInputMs > SCREEN_TIMEOUT_MS) {
    hsScreenOn(false);
  }
  // Safety: the button was let go while we missed the event
  if (talking && !hsButtonDown() && now - talkStartMs > 300) stopTalk();
}

static void handsetTask(void*) {
  static uint8_t buf[LOCAL_LINK_MAX_PACKET];
  uint32_t lastRender = 0, lastTick = 0;
  // Ask the radio for what the phone would ask on connecting
  cmd1(BLE_CMD_GET_SETTINGS);
  cmd1(BLE_CMD_GET_KEY_STATE);
  cmd1(BLE_CMD_SCAN_PEERS);
  while (true) {
    size_t n = localLinkReceive(buf, sizeof(buf), 15);
    while (n) {
      onNotify(buf, n);
      n = localLinkReceive(buf, sizeof(buf), 0);
    }
    HsEvent e;
    while (hsInputPoll(&e)) handleEvent(e);
    uint32_t now = millis();
    if (now - lastTick > 250) { lastTick = now; tick(); }
    // Redraw: on change, and steadily while sound is moving (level meters)
    bool lively = talking || hsRxActive() || screen == SCR_CHAT;
    uint32_t every = dirty ? 60 : lively ? 120 : 1000;
    if (hsScreenIsOn() && now - lastRender >= every) {
      lastRender = now;
      dirty = false;
      render();
    }
  }
}

void handsetInit(HandsetSendFn send) {
  sendCb = send;
  localLinkInit();
  localLinkSetActive(true);
  hsInputInit();
  if (!hsAudioInit(cmd)) hsToastPost("AUDIO", "microphone or speaker not found", 5000);
  loadLocal();
  lastInputMs = millis();
  txSeq = (uint8_t)esp_random();
  hsAppRunning = true;
  xTaskCreatePinnedToCore(handsetTask, "handset", 12288, nullptr, 3, nullptr, 1);
  LOG_D("[Handset] ready");
}

#endif  // HAS_HANDSET
