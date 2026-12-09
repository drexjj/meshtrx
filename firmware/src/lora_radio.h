#pragma once
#include <RadioLib.h>

// === Конфигурация ===
#define ENFORCE_DUTY_CYCLE  false
#define TX_POWER_DBM        14
#define MAX_RADIO_DBM       22   // SX1262 max output
#define MIN_RADIO_DBM       -9   // SX1262 min output (тесты на столе)
#include "board.h"   // pins, and the amplifier of boards that have one
#ifndef PA_GAIN_DB
#ifdef BOARD_V4
  #define PA_GAIN_DB        6    // GC1109 PA gain
#else
  #define PA_GAIN_DB        0    // V3 — без PA
#endif
#endif
#define MIN_TX_POWER_DBM    (MIN_RADIO_DBM + PA_GAIN_DB)
#define DUTY_CYCLE_PERCENT  1

// === Channel grid ===
// Default — US915 (FCC Part 15, 902–928 MHz ISM band): the same grid US LoRa
// mesh radios use — 104 channels of 250 kHz, 902.125 + n*0.250 MHz
// (902.125–927.875 MHz), power up to the board's limit (FCC allows 30 dBm
// conducted, the boards top out at 22/28 dBm). The default channel 60
// (917.125 MHz) sits between the LoRaWAN uplink (902.3–914.9) and downlink
// (923.3–927.5) channels and away from the common mesh default of 906.875 MHz.
// 868 (build with -DBAND_868, Europe): 863.150 + n*0.300 MHz, 23 channels.
// 433 (build with -DBAND_433, 433 MHz V3 boards): LPD band 433.075–434.790,
// 5 channels 433.225 + n*0.300 MHz of 250 kHz each, at most 10 mW. Not for
// licence-free use in the US: 433 MHz there is an amateur (ham) band.
#if defined(BAND_433)
  #define BAND_BASE_KHZ     433225
  #define BAND_STEP_KHZ     300
  #define NUM_CHANNELS      5
  #define MAX_TX_POWER_DBM  10
  #undef  TX_POWER_DBM
  #define TX_POWER_DBM      10
  #define DEFAULT_CHANNEL   0
#elif defined(BAND_868)
  #define BAND_BASE_KHZ     863150
  #define BAND_STEP_KHZ     300
  #define NUM_CHANNELS      23
  #define MAX_TX_POWER_DBM  (MAX_RADIO_DBM + PA_GAIN_DB)
  #define DEFAULT_CHANNEL   0
#else  // US915
  #define BAND_BASE_KHZ     902125
  #define BAND_STEP_KHZ     250
  #define NUM_CHANNELS      104
  #define MAX_TX_POWER_DBM  (MAX_RADIO_DBM + PA_GAIN_DB)
  #define DEFAULT_CHANNEL   60
#endif
// The scan result goes out as one BLE notification: [cmd, best, level per channel]
static_assert(NUM_CHANNELS + 2 <= 125, "channel scan must fit a 128-byte BLE MTU");

// === SX1262 pins: per board, see board.h ===
#include "board.h"

// === Внешний усилитель на V4 ===
// Ревизии различаются микросхемой, и путать их нельзя: у 4.2 стоит GC1109,
// у 4.3 — KCT8103L с другой разводкой управления.
//
// Общее для обеих: питание усилителя на GPIO7, включение (CSD) на GPIO2,
// а переключение приём/передача делает сам SX1262 линией DIO2 — трогать её
// из программы не нужно и вредно (двойное управление одним входом).
//
// У обеих микросхем управляющая линия одна и работает одинаково: HIGH — сигнал
// идёт через усилитель мощности на передачу, LOW — через малошумящий усилитель
// на приём. Отличается только вывод: GPIO46 у 4.2 (CPS) и GPIO5 у 4.3 (CTX).
//
// У 4.3 эта линия долгое время считалась «режимом приёма» и никогда не
// поднималась: передача уходила в антенну по приёмному тракту, мимо усилителя.
// Замер на паре плат при одинаковых 14 дБм: V3 без усилителя приходила на -56
// дБм, V4.3 с усилителем — на -72. Шестнадцать децибел потери там, где должен
// быть выигрыш, — отсюда и жалобы «на десяти метрах связи нет».
//
// GPIO46 у ESP32-S3 ещё и strapping-пин, поэтому вне передачи держим его LOW —
// это совпадает с тем, что нужно для приёма, так что правило одно на обе платы.
#ifdef BOARD_V4
  #define PA_FEM_POWER 7   // VFEM_Ctrl — питание усилителя (HIGH = вкл)
  #define PA_FEM_EN    2   // CSD — включение микросхемы (HIGH = вкл)
  #if BOARD_V4_REV >= 43
    #define PA_FEM_CTX 5    // KCT8103L CTX
  #else
    #define PA_FEM_CTX 46   // GC1109 CPS
  #endif
#endif
// Boards with an external amplifier (V4, and Tracker V2 in board.h)
#if defined(PA_FEM_POWER) && !defined(DISABLE_FEM)
  #define HAS_FEM 1
#else
  #define HAS_FEM 0
#endif

// === Радио параметры ===
#define LORA_BW          250.0   // кГц
#define LORA_SF          7
#define LORA_CR          7       // 4/7 — больше FEC для надёжности
#define LORA_SYNCWORD    0x34
#define LORA_PREAMBLE    8    // стандартная преамбула для голоса/файлов/чанков
#define LORA_CURRENT_LIMIT_MA 140.0f  // OCP SX1262: максимум регистра, как в Meshtastic (по умолчанию RadioLib — 60)

// === Power modes ===
#define LORA_PREAMBLE_SHORT  8    // для голоса/файлов (active mode)
#define LORA_PREAMBLE_LONG   32   // для будящих пакетов (idle wake)

enum LoRaPowerMode {
    LORA_POWER_CONTINUOUS_RX,   // постоянный RX (active voice/file)
    LORA_POWER_DUTY_CYCLE_RX,   // duty cycle RX (idle, BLE connected)
    LORA_POWER_SLEEP,           // radio sleep (BLE disconnected, только beacon TX)
};

extern SX1262 radio;
extern volatile bool loraRxFlag;
extern volatile bool loraTxDone;
extern TaskHandle_t loraTaskHandle;  // для task notification из ISR
extern SemaphoreHandle_t loraRadioMutex;  // mutex для доступа к радио
extern volatile bool loraAppBusy;  // идёт PTT или файловая передача — beacon откладывается

void loraInit();
bool loraSetChannel(uint8_t ch);
float loraGetFrequency(uint8_t ch);
bool loraSend(uint8_t* data, size_t len);
bool loraStartReceive();
int16_t loraGetRSSI();
int8_t loraGetSNR();
void loraSetTxPower(int8_t power);
void loraSetDutyCycle(bool enabled);
bool loraIsDutyCycleEnabled();
int8_t loraGetTxPower();
float loraGetCurrentLimit();   // предел тока усилителя SX1262 (OCP), мА
uint8_t loraGetChannel();

// Power management
void loraSetPowerMode(LoRaPowerMode mode);
// Усыпить радио перед выключением устройства (возврата не предполагается)
void loraSleepForPowerOff();
// Прослушать все каналы и вернуть уровень шума по каждому (дБм).
// На время сканирования приём прерывается.
void loraScanChannels(int16_t* out, uint8_t count, uint8_t samples = 12);
LoRaPowerMode loraGetPowerMode();
bool loraSendWake(uint8_t* data, size_t len);  // с длинной преамбулой
// Диагностика состояния чипа (для тестовой консоли)
uint16_t loraGetIrqStatus();
// Учёт времени в режимах радио — основа для оценки среднего тока
enum {
  RADIO_ACC_STANDBY = 0,
  RADIO_ACC_RX      = 1,
  RADIO_ACC_TX      = 2,
  RADIO_ACC_DUTY    = 3,
  RADIO_ACC_COUNT   = 4
};
void loraGetRadioTime(uint32_t out[RADIO_ACC_COUNT], uint32_t* windowMs,
                      uint32_t* txCount);
void loraResetRadioTime();

bool loraIsRxArmed();
bool loraIsTxInProgress();

void loraPaEnable();   // включить PA (V4)
void loraPaDisable();  // выключить PA (V4) — экономия ~5-10 мА
