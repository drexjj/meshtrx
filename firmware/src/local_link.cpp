#include "local_link.h"
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>

struct LocalLinkItem {
  uint16_t len;
  uint8_t  data[LOCAL_LINK_MAX_PACKET];
};

static QueueHandle_t q = nullptr;
static volatile bool active = false;

void localLinkInit() {
  // Voice arrives 12 times a second; 32 slots ride out a screen redraw or a
  // codec frame without dropping anything.
  if (!q) q = xQueueCreate(32, sizeof(LocalLinkItem));
}

bool localLinkActive() { return active && q; }
void localLinkSetActive(bool on) { active = on; }

bool localLinkSend(const uint8_t* data, size_t len) {
  if (!active || !q || len == 0 || len > LOCAL_LINK_MAX_PACKET) return false;
  LocalLinkItem item;
  item.len = (uint16_t)len;
  memcpy(item.data, data, len);
  return xQueueSend(q, &item, 0) == pdTRUE;
}

size_t localLinkReceive(uint8_t* buf, size_t maxLen, uint32_t waitMs) {
  if (!q) { vTaskDelay(pdMS_TO_TICKS(waitMs)); return 0; }
  LocalLinkItem item;
  if (xQueueReceive(q, &item, pdMS_TO_TICKS(waitMs)) != pdTRUE) return 0;
  size_t n = item.len < maxLen ? item.len : maxLen;
  memcpy(buf, item.data, n);
  return n;
}
