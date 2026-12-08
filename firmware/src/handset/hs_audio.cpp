// T-Deck audio path.
//
//   talk:   ES7210 (16 kHz) → low-pass + decimate to 8 kHz → AGC → Codec2 3200
//           → 4 frames (80 ms, 32 bytes) per AUDIO_TX packet
//   listen: AUDIO_RX packet → Codec2 decode → jitter buffer → MAX98357A (8 kHz)
//
// The phone app does the same work on its side; here it runs on the ESP32-S3,
// which manages Codec2 3200 in real time with room to spare.
#include "../board.h"
#if HAS_HANDSET
#include "hs_audio.h"
#include "../audio_codec.h"
#include "../ble_service.h"
#include "../debug.h"
#include <Wire.h>
#include <driver/i2s_std.h>
#include <esp_pm.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include "es7210.h"

extern "C" {
#include "codec2.h"
}

#define MIC_RATE      16000
#define CODEC_RATE    8000
#define FRAME         CODEC2_FRAME_SAMPLES      // 160 samples, 20 ms at 8 kHz
#define RING_SAMPLES  (CODEC_RATE * 2)          // 2 s of playback
#define START_SAMPLES (FRAME * 8)               // 160 ms buffered before playing

static HsAudioSendFn sendFn = nullptr;
static i2s_chan_handle_t micChan = nullptr;
static i2s_chan_handle_t spkChan = nullptr;
static bool micOn = false, spkOn = false;
static struct CODEC2* enc = nullptr;
static struct CODEC2* dec = nullptr;
static esp_pm_lock_handle_t cpuLock = nullptr;
static bool cpuLocked = false;

static volatile bool txWanted = false;   // the button is held
static volatile bool txRunning = false;  // the audio task is sending
static volatile bool txAbort = false;
static volatile uint8_t micLevel = 0, rxLevel = 0;
static volatile uint8_t volume = 6, micGain = 5;

struct RxItem { uint8_t flags; uint8_t payload[CODEC2_PKT_BYTES]; };
static QueueHandle_t rxQueue = nullptr;
struct Tone { uint16_t freq, ms; uint8_t count; };
static QueueHandle_t toneQueue = nullptr;

// Playback ring (8 kHz samples), written and read by the audio task only
static int16_t* ring = nullptr;
static uint32_t ringHead = 0, ringTail = 0;
static bool playing = false;
static bool streamEnded = false;
static uint32_t lastRxMs = 0;

static uint32_t ringCount() { return ringHead - ringTail; }
static void ringPut(const int16_t* s, size_t n) {
  for (size_t i = 0; i < n; i++) {
    if (ringCount() >= RING_SAMPLES) ringTail++;   // overflow: drop the oldest
    ring[ringHead % RING_SAMPLES] = s[i];
    ringHead++;
  }
}

// 31-tap low-pass at 3.5 kHz for 16 kHz input (Hamming window), Q15
static const int16_t FIR[31] = {
  54, 26, -80, -103, 122, 298, -90, -640, -171, 1093, 891, -1560, -2632, 1913, 10108,
  14310, 10108, 1913, -2632, -1560, 891, 1093, -171, -640, -90, 298, 122, -103, -80, 26, 54};
static int16_t firHist[31 + 2 * FRAME];

static void cpuMax(bool on) {
  if (!cpuLock || on == cpuLocked) return;
  if (on) esp_pm_lock_acquire(cpuLock); else esp_pm_lock_release(cpuLock);
  cpuLocked = on;
}

// ---------------------------------------------------------------- hardware

static bool micInit() {
  audio_hal_codec_config_t cfg = {};
  cfg.adc_input = AUDIO_HAL_ADC_INPUT_ALL;
  cfg.codec_mode = AUDIO_HAL_CODEC_MODE_ENCODE;
  cfg.i2s_iface.mode = AUDIO_HAL_MODE_SLAVE;
  cfg.i2s_iface.fmt = AUDIO_HAL_I2S_NORMAL;
  cfg.i2s_iface.samples = AUDIO_HAL_16K_SAMPLES;
  cfg.i2s_iface.bits = AUDIO_HAL_BIT_LENGTH_16BITS;
  esp_err_t r = es7210_adc_init(&Wire, &cfg);
  r |= es7210_adc_config_i2s(cfg.codec_mode, &cfg.i2s_iface);
  // Moderate analog gain; the AGC below does the rest without clipping loud talkers
  r |= es7210_adc_set_gain((es7210_input_mics_t)(ES7210_INPUT_MIC1 | ES7210_INPUT_MIC2),
                           (es7210_gain_value_t)GAIN_18DB);
  r |= es7210_adc_ctrl_state(cfg.codec_mode, AUDIO_HAL_CTRL_START);
  if (r != ESP_OK) LOG_F("[Audio] ES7210 setup returned %d\n", (int)r);

  i2s_chan_config_t cc = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
  cc.dma_desc_num = 6;
  cc.dma_frame_num = 320;
  if (i2s_new_channel(&cc, nullptr, &micChan) != ESP_OK) return false;
  i2s_std_config_t sc = {
    .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(MIC_RATE),
    .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO),
    .gpio_cfg = {
      .mclk = (gpio_num_t)MIC_MCLK_PIN,
      .bclk = (gpio_num_t)MIC_BCK_PIN,
      .ws = (gpio_num_t)MIC_WS_PIN,
      .dout = I2S_GPIO_UNUSED,
      .din = (gpio_num_t)MIC_DIN_PIN,
      .invert_flags = { .mclk_inv = false, .bclk_inv = false, .ws_inv = false },
    },
  };
  sc.clk_cfg.mclk_multiple = I2S_MCLK_MULTIPLE_256;   // 4.096 MHz, what the ES7210 expects
  return i2s_channel_init_std_mode(micChan, &sc) == ESP_OK;
}

static bool spkInit() {
  i2s_chan_config_t cc = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_1, I2S_ROLE_MASTER);
  cc.dma_desc_num = 4;
  cc.dma_frame_num = FRAME;
  cc.auto_clear = true;   // an underrun plays silence, not the last buffer again
  if (i2s_new_channel(&cc, &spkChan, nullptr) != ESP_OK) return false;
  i2s_std_config_t sc = {
    .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(CODEC_RATE),
    .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO),
    .gpio_cfg = {
      .mclk = I2S_GPIO_UNUSED,
      .bclk = (gpio_num_t)SPK_BCK_PIN,
      .ws = (gpio_num_t)SPK_WS_PIN,
      .dout = (gpio_num_t)SPK_DOUT_PIN,
      .din = I2S_GPIO_UNUSED,
      .invert_flags = { .mclk_inv = false, .bclk_inv = false, .ws_inv = false },
    },
  };
  // The amplifier plays the average of both slots: put the sample in both
  sc.slot_cfg.slot_mask = I2S_STD_SLOT_BOTH;
  return i2s_channel_init_std_mode(spkChan, &sc) == ESP_OK;
}

static void micEnable(bool on) {
  if (!micChan || on == micOn) return;
  if (on) i2s_channel_enable(micChan); else i2s_channel_disable(micChan);
  micOn = on;
}

static void spkEnable(bool on) {
  if (!spkChan || on == spkOn) return;
  if (on) i2s_channel_enable(spkChan); else i2s_channel_disable(spkChan);
  spkOn = on;
}

// ---------------------------------------------------------------- talking

// Read 20 ms from the microphone and return 160 samples at 8 kHz
static bool micFrame(int16_t* out) {
  static int16_t raw[2 * 2 * FRAME];   // stereo, 16 kHz, 20 ms
  size_t got = 0;
  if (i2s_channel_read(micChan, raw, sizeof(raw), &got, pdMS_TO_TICKS(100)) != ESP_OK ||
      got < sizeof(raw)) return false;
  // Left slot = MIC1. Shift it in after the filter's history.
  int16_t* x = firHist + 30;
  for (int i = 0; i < 2 * FRAME; i++) x[i] = raw[2 * i];
  // Low-pass and keep every second sample
  for (int i = 0; i < FRAME; i++) {
    int32_t acc = 0;
    const int16_t* p = firHist + 2 * i;
    for (int k = 0; k < 31; k++) acc += (int32_t)p[k] * FIR[k];
    out[i] = (int16_t)(acc >> 15);
  }
  memmove(firHist, firHist + 2 * FRAME, 30 * sizeof(int16_t));
  return true;
}

// Slow automatic gain: louder for soft voices, never clipping loud ones
static void agc(int16_t* s, int n) {
  static float gain = 2.0f;
  int peak = 1;
  for (int i = 0; i < n; i++) { int a = abs(s[i]); if (a > peak) peak = a; }
  float maxGain = 1.0f + micGain * 0.9f;               // 1x .. 10x
  float target = 12000.0f;
  if (peak > 300) {                                    // speech, not room noise
    float want = target / peak;
    if (want > maxGain) want = maxGain;
    if (want < gain) gain = want;                      // fast attack
    else gain += (want - gain) * 0.05f;                // slow release
  }
  if (gain > maxGain) gain = maxGain;
  int lvl = 0;
  for (int i = 0; i < n; i++) {
    int32_t v = (int32_t)(s[i] * gain);
    if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
    s[i] = (int16_t)v;
    int a = abs(v); if (a > lvl) lvl = a;
  }
  micLevel = (uint8_t)(lvl * 100 / 32768);
}

static void txLoop() {
  int16_t pcm[FRAME];
  uint8_t pkt[1 + CODEC2_PKT_BYTES];
  int frames = 0;
  pkt[0] = BLE_CMD_AUDIO_TX;
  memset(firHist, 0, sizeof(firHist));
  micEnable(true);
  cpuMax(true);
  txRunning = true;
  while (txWanted && !txAbort) {
    if (!micFrame(pcm)) continue;
    agc(pcm, FRAME);
    codec2_encode(enc, pkt + 1 + frames * CODEC2_FRAME_BYTES, pcm);
    if (++frames == CODEC2_FRAMES_PER_PKT) {
      sendFn(pkt, sizeof(pkt));
      frames = 0;
    }
  }
  if (!txAbort) {
    // The last words: fill the packet with silence rather than drop them
    if (frames) {
      memset(pcm, 0, sizeof(pcm));
      while (frames < CODEC2_FRAMES_PER_PKT) {
        codec2_encode(enc, pkt + 1 + frames * CODEC2_FRAME_BYTES, pcm);
        frames++;
      }
      sendFn(pkt, sizeof(pkt));
    }
    uint8_t end = BLE_CMD_PTT_END;
    sendFn(&end, 1);
  }
  micEnable(false);
  micLevel = 0;
  txRunning = false;
  txAbort = false;
}

// ---------------------------------------------------------------- listening

static void decodeIncoming() {
  RxItem it;
  while (xQueueReceive(rxQueue, &it, 0) == pdTRUE) {
    int16_t pcm[FRAME];
    for (int f = 0; f < CODEC2_FRAMES_PER_PKT; f++) {
      codec2_decode(dec, pcm, it.payload + f * CODEC2_FRAME_BYTES);
      ringPut(pcm, FRAME);
    }
    lastRxMs = millis();
    streamEnded = (it.flags & 0x02) != 0;   // PKT_FLAG_PTT_END
    if (streamEnded && (it.flags & 0x04)) {  // roger beep requested
      static Tone t = {1200, 120, 1};
      xQueueSend(toneQueue, &t, 0);
    }
  }
}

static void addTones() {
  Tone t;
  while (xQueueReceive(toneQueue, &t, 0) == pdTRUE) {
    int16_t buf[FRAME];
    uint32_t n = (uint32_t)t.ms * CODEC_RATE / 1000;
    for (uint8_t c = 0; c < t.count; c++) {
      uint32_t done = 0;
      while (done < n) {
        int m = min((uint32_t)FRAME, n - done);
        for (int i = 0; i < m; i++) {
          float ph = 2.0f * PI * t.freq * (done + i) / CODEC_RATE;
          buf[i] = (int16_t)(sinf(ph) * 9000);
        }
        ringPut(buf, m);
        done += m;
      }
      if (c + 1 < t.count) {   // a short gap between repeats
        memset(buf, 0, sizeof(buf));
        for (int g = 0; g < 4; g++) ringPut(buf, FRAME);
      }
    }
    streamEnded = true;
    lastRxMs = millis();
  }
}

static void playStep() {
  if (!playing) {
    if (ringCount() >= START_SAMPLES || (streamEnded && ringCount() > 0)) {
      playing = true;
      spkEnable(true);
      cpuMax(true);
    } else {
      vTaskDelay(pdMS_TO_TICKS(10));
      return;
    }
  }
  int16_t out[FRAME];
  uint32_t avail = ringCount();
  int n = avail >= FRAME ? FRAME : (int)avail;
  float g = volume / 5.0f;   // 5 = as decoded, 10 = twice as loud
  int lvl = 0;
  for (int i = 0; i < n; i++) {
    int32_t v = (int32_t)(ring[ringTail % RING_SAMPLES] * g);
    ringTail++;
    if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
    out[i] = (int16_t)v;
    int a = abs(v); if (a > lvl) lvl = a;
  }
  for (int i = n; i < FRAME; i++) out[i] = 0;   // underrun: silence
  rxLevel = (uint8_t)(lvl * 100 / 32768);
  size_t w;
  i2s_channel_write(spkChan, out, sizeof(out), &w, pdMS_TO_TICKS(100));
  // Done: the talker let go, or nothing came for a while
  if (ringCount() == 0 && (streamEnded || millis() - lastRxMs > 600)) {
    // Let the DMA play out what is queued, then stop the clock
    vTaskDelay(pdMS_TO_TICKS(100));
    spkEnable(false);
    playing = false;
    streamEnded = false;
    rxLevel = 0;
    cpuMax(false);
  }
}

static void audioTask(void*) {
  while (true) {
    if (txWanted) {
      // Talking wins: throw away whatever was being played
      if (playing) { spkEnable(false); playing = false; ringTail = ringHead; }
      xQueueReset(rxQueue);
      txLoop();
      cpuMax(false);
      continue;
    }
    decodeIncoming();
    addTones();
    if (playing || ringCount() > 0) playStep();
    else { cpuMax(false); vTaskDelay(pdMS_TO_TICKS(10)); }
  }
}

// ---------------------------------------------------------------- API

bool hsAudioInit(HsAudioSendFn send) {
  sendFn = send;
  ring = (int16_t*)heap_caps_malloc(RING_SAMPLES * sizeof(int16_t), MALLOC_CAP_SPIRAM);
  if (!ring) ring = (int16_t*)malloc(RING_SAMPLES * sizeof(int16_t));
  enc = codec2_create(CODEC2_MODE_3200);
  dec = codec2_create(CODEC2_MODE_3200);
  rxQueue = xQueueCreate(24, sizeof(RxItem));
  toneQueue = xQueueCreate(4, sizeof(Tone));
  esp_pm_lock_create(ESP_PM_CPU_FREQ_MAX, 0, "audio", &cpuLock);
  bool ok = ring && enc && dec && rxQueue && toneQueue;
  bool mic = micInit();
  bool spk = spkInit();
  LOG_F("[Audio] codec %s, mic %s, speaker %s\n", ok ? "ok" : "FAILED",
        mic ? "ok" : "FAILED", spk ? "ok" : "FAILED");
  if (!ok) return false;
  // Codec2 needs a deep stack (FFT work buffers); core 1, above the UI
  xTaskCreatePinnedToCore(audioTask, "audio", 20480, nullptr, 4, nullptr, 1);
  return mic && spk;
}

void hsTxStart() { txAbort = false; txWanted = true; }
void hsTxStop() { txWanted = false; }
void hsTxAbort() { if (txWanted || txRunning) txAbort = true; txWanted = false; }
bool hsTxActive() { return txWanted || txRunning; }
uint8_t hsMicLevel() { return micLevel; }

void hsRxPacket(uint8_t flags, const uint8_t* payload) {
  if (!rxQueue || txWanted) return;   // half duplex: we don't hear while talking
  RxItem it;
  it.flags = flags;
  memcpy(it.payload, payload, CODEC2_PKT_BYTES);
  xQueueSend(rxQueue, &it, 0);
}
bool hsRxActive() { return playing; }
uint8_t hsRxLevel() { return rxLevel; }

void hsBeep(uint16_t freqHz, uint16_t ms, uint8_t count) {
  if (!toneQueue || txWanted) return;
  Tone t = {freqHz, ms, count};
  xQueueSend(toneQueue, &t, 0);
}
void hsSetVolume(uint8_t v) { volume = v > 10 ? 10 : v; }
void hsSetMicGain(uint8_t g) { micGain = g > 10 ? 10 : g; }

#endif  // HAS_HANDSET
