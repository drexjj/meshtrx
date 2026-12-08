#pragma once
// LovyanGFX panel setup for the boards with a color screen.
#include "board.h"
#if HAS_TFT
#define LGFX_USE_V1
#include <LovyanGFX.hpp>

class LGFX : public lgfx::LGFX_Device {
#if defined(BOARD_TDECK)
  lgfx::Panel_ST7789 _panel;
#else
  lgfx::Panel_ST7735S _panel;
#endif
  lgfx::Bus_SPI _bus;
  lgfx::Light_PWM _light;

 public:
  LGFX() {
    {
      auto cfg = _bus.config();
#if defined(BOARD_TDECK)
      // The radio and the SD card slot sit on this same bus. No DMA: once the
      // IDF driver sets SPI2 up for DMA, the radio's plain Arduino SPI transfers
      // stop reading back valid data. 3-wire mode keeps the screen off MISO,
      // which belongs to the radio.
      cfg.spi_host = SPI2_HOST;
      cfg.dma_channel = 0;
      cfg.spi_3wire = true;
      cfg.pin_sclk = LORA_SCK;
      cfg.pin_mosi = LORA_MOSI;
      cfg.pin_miso = -1;
      cfg.pin_dc = TFT_DC_PIN;
      cfg.freq_write = 40000000;
#else
      // Wireless Tracker: the screen has its own pins; the radio is on SPI3
      cfg.spi_host = SPI2_HOST;
      cfg.dma_channel = SPI_DMA_CH_AUTO;
      cfg.spi_3wire = true;
      cfg.pin_sclk = TFT_SCK_PIN;
      cfg.pin_mosi = TFT_MOSI_PIN;
      cfg.pin_miso = -1;
      cfg.pin_dc = TFT_DC_PIN;
      cfg.freq_write = 27000000;
#endif
      cfg.spi_mode = 0;
      cfg.freq_read = 16000000;
      cfg.use_lock = true;
      _bus.config(cfg);
      _panel.setBus(&_bus);
    }
    {
      auto cfg = _panel.config();
#if defined(BOARD_TDECK)
      cfg.pin_cs = TFT_CS_PIN;
      cfg.pin_rst = -1;
      cfg.pin_busy = -1;
      cfg.panel_width = 240;
      cfg.panel_height = 320;
      cfg.memory_width = 240;
      cfg.memory_height = 320;
      cfg.offset_x = 0;
      cfg.offset_y = 0;
      cfg.invert = true;
      cfg.bus_shared = true;
#else
      cfg.pin_cs = TFT_CS_PIN;
      cfg.pin_rst = TFT_RST_PIN;
      cfg.pin_busy = -1;
      cfg.panel_width = 80;
      cfg.panel_height = 160;
      cfg.memory_width = 80;
      cfg.memory_height = 160;
      cfg.offset_x = 26;
      cfg.offset_y = -1;
      cfg.invert = true;
      cfg.bus_shared = false;
#endif
      cfg.offset_rotation = 0;
      cfg.readable = false;
      cfg.rgb_order = false;
      cfg.dlen_16bit = false;
      _panel.config(cfg);
    }
    {
      auto cfg = _light.config();
      cfg.pin_bl = TFT_BL_PIN;
#if defined(BOARD_TDECK)
      cfg.invert = false;
#else
      cfg.invert = true;   // Tracker: backlight is active low
#endif
      cfg.freq = 12000;
      cfg.pwm_channel = 7;
      _light.config(cfg);
      _panel.setLight(&_light);
    }
    setPanel(&_panel);
  }
};

#endif  // HAS_TFT
