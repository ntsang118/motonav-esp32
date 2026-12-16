#include <Arduino.h>
#include <NimBLEDevice.h>
#include <TFT_eSPI.h>
#include <TJpg_Decoder.h>

#define MAX_JPG_SIZE (48 * 1024)  // 48 KB du cho anh JPEG 240x320 chat luong cao

// Nut bam chuyen che do "Ve giua" <-> "Tong hanh trinh"
// Ho tro song song: nut BOOT co san tren board ESP32 (GPIO 0) va nut ngoai noi GPIO 32 <-> GND
#define BTN_BOOT_PIN 0
#define BTN_EXT_PIN  32
#define CMD_TOGGLE_OVERVIEW 0x20

// BLE UUIDs (dong bo voi App Android MotoNav)
#define SERVICE_UUID "7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50"
#define RX_CHAR_UUID "7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50"
#define TX_CHAR_UUID "7a1f0003-5d3c-4b6e-9a2e-3f0c1d2b4a50"

TFT_eSPI tft = TFT_eSPI();

uint8_t *jpgBuf = nullptr;
NimBLECharacteristic *pTxChar = nullptr;

volatile bool bleConnected = false;
volatile bool bleStateChanged = false;
volatile bool bleReceiving = false;
volatile bool bleFrameReady = false;
volatile uint32_t bleExpectedLen = 0;
volatile uint32_t bleRxPos = 0;
portMUX_TYPE bleMux = portMUX_INITIALIZER_UNLOCKED;

// Callback day tung block 16x16 pixel len TFT
bool tftOutput(int16_t x, int16_t y, uint16_t w, uint16_t h, uint16_t *bitmap) {
  if (y >= tft.height()) return false;
  tft.pushImage(x, y, w, h, bitmap);
  return true;
}

void drawStatusScreen(const char *line1, const char *line2, uint16_t accentColor) {
  tft.fillScreen(TFT_BLACK);

  // Thanh tieu de xanh la kieu Google Maps (man ngang 320x240)
  tft.fillRect(0, 0, 320, 48, 0x0407);
  tft.setTextColor(TFT_WHITE, 0x0407);
  tft.drawCentreString("MotoNav", 160, 12, 4);

  // Bieu tuong Bluetooth o ben trai
  tft.drawCircle(70, 132, 32, accentColor);
  tft.drawCircle(70, 132, 31, accentColor);
  tft.setTextColor(accentColor, TFT_BLACK);
  tft.drawCentreString("BLE", 70, 120, 4);

  // Thong tin trang thai ben phai
  tft.setTextColor(TFT_WHITE, TFT_BLACK);
  tft.drawString(line1, 118, 108, 2);

  tft.setTextColor(TFT_LIGHTGREY, TFT_BLACK);
  tft.drawString(line2, 118, 136, 2);

  char ramBuf[40];
  snprintf(ramBuf, sizeof(ramBuf), "Landscape 320x240 | RAM: %u KB", (unsigned)(ESP.getFreeHeap() / 1024));
  tft.setTextColor(TFT_DARKGREY, TFT_BLACK);
  tft.drawCentreString(ramBuf, 160, 216, 2);
}

// ---------- BLE Callbacks ----------
class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *pServer, ble_gap_conn_desc *desc) override {
    bleConnected = true;
    bleStateChanged = true;
    // Khoang ket noi nhanh nhat (7.5ms - 15ms) cho stream JPEG muot
    pServer->updateConnParams(desc->conn_handle, 6, 12, 0, 200);
    Serial.println("[BLE] Dien thoai da ket noi!");
  }

  void onDisconnect(NimBLEServer *pServer) override {
    portENTER_CRITICAL(&bleMux);
    bleConnected = false;
    bleStateChanged = true;
    bleReceiving = false;
    bleFrameReady = false;
    bleRxPos = 0;
    portEXIT_CRITICAL(&bleMux);
    Serial.println("[BLE] Ngat ket noi, quang ba lai...");
    NimBLEDevice::startAdvertising();
  }
};

class RxCallbacks : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic *pChar) override {
    std::string val = pChar->getValue();
    size_t len = val.size();
    if (len < 1 || !jpgBuf) return;

    const uint8_t *d = (const uint8_t *)val.data();
    portENTER_CRITICAL(&bleMux);
    if (d[0] == 0x10 && len >= 5) {
      // Goi START: [0x10, uint32_t totalLen (LE)]
      uint32_t total = (uint32_t)d[1] |
                       ((uint32_t)d[2] << 8) |
                       ((uint32_t)d[3] << 16) |
                       ((uint32_t)d[4] << 24);
      if (total > 0 && total <= MAX_JPG_SIZE) {
        bleExpectedLen = total;
        bleRxPos = 0;
        bleReceiving = true;
        bleFrameReady = false;
      } else {
        bleReceiving = false;
      }
    } else if (d[0] == 0x11 && bleReceiving && len > 1) {
      // Goi DATA: [0x11, payload...]
      size_t payloadLen = len - 1;
      if (bleRxPos + payloadLen <= bleExpectedLen) {
        memcpy(jpgBuf + bleRxPos, d + 1, payloadLen);
        bleRxPos += payloadLen;
        if (bleRxPos >= bleExpectedLen) {
          bleReceiving = false;
          bleFrameReady = true;
        }
      } else {
        bleReceiving = false;
      }
    }
    portEXIT_CRITICAL(&bleMux);
  }
};

void setupBLE() {
  NimBLEDevice::init("MotoNav");
  NimBLEDevice::setMTU(512);
  NimBLEDevice::setPower(ESP_PWR_LVL_P9);

  NimBLEServer *pServer = NimBLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());

  NimBLEService *pService = pServer->createService(SERVICE_UUID);
  NimBLECharacteristic *pRxChar = pService->createCharacteristic(
      RX_CHAR_UUID,
      NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR);
  pRxChar->setCallbacks(new RxCallbacks());

  pTxChar = pService->createCharacteristic(
      TX_CHAR_UUID,
      NIMBLE_PROPERTY::NOTIFY);

  pService->start();

  NimBLEAdvertising *pAdv = NimBLEDevice::getAdvertising();
  pAdv->addServiceUUID(SERVICE_UUID);
  pAdv->setScanResponse(true);
  pAdv->start();
  Serial.println("[BLE] MotoNav (Pure BLE, MTU 512) san sang!");
}

void setup() {
  Serial.begin(115200);
  delay(100);

  pinMode(BTN_BOOT_PIN, INPUT_PULLUP);
  pinMode(BTN_EXT_PIN, INPUT_PULLUP);

  tft.init();
  tft.setRotation(1); // Man hinh ngang 320x240 (doi thanh 3 neu muon lat nguoc 180 do)
  tft.fillScreen(TFT_BLACK);

  TJpgDec.setJpgScale(1);
  TJpgDec.setSwapBytes(true);
  TJpgDec.setCallback(tftOutput);

  setupBLE();

  jpgBuf = (uint8_t *)malloc(MAX_JPG_SIZE);
  if (!jpgBuf) {
    Serial.println("LOI: Khong du RAM cap phat jpgBuf!");
    tft.setTextColor(TFT_RED, TFT_BLACK);
    tft.drawCentreString("THIEU RAM!", 160, 110, 4);
    while (true) delay(1000);
  }

  Serial.printf("Free heap (Pure BLE): %u bytes\n", (unsigned)ESP.getFreeHeap());
  drawStatusScreen("Cho ket noi Bluetooth...", "Mo app MotoNav tren dien thoai", TFT_CYAN);
}

void loop() {
  // Kiem tra nut bam vat ly (BOOT GPIO 0 hoac nut ngoai GPIO 32)
  static uint32_t lastBtnMs = 0;
  static bool lastPressed = false;
  bool pressed = (digitalRead(BTN_BOOT_PIN) == LOW) || (digitalRead(BTN_EXT_PIN) == LOW);
  if (pressed && !lastPressed && (millis() - lastBtnMs > 280)) {
    lastBtnMs = millis();
    Serial.println("[BTN] Chuyen che do Ve giua <-> Tong hanh trinh");
    if (bleConnected && pTxChar) {
      uint8_t cmd = CMD_TOGGLE_OVERVIEW;
      pTxChar->setValue(&cmd, 1);
      pTxChar->notify();
    }
  }
  lastPressed = pressed;

  if (bleStateChanged) {
    bleStateChanged = false;
    if (bleConnected) {
      drawStatusScreen("Da ket noi dien thoai!", "Cho ban do tu MotoNav...", TFT_GREEN);
    } else {
      drawStatusScreen("Mat ket noi Bluetooth", "Dang cho ket noi lai...", TFT_ORANGE);
    }
  }

  if (bleFrameReady) {
    uint32_t len = 0;
    portENTER_CRITICAL(&bleMux);
    len = bleExpectedLen;
    bleFrameReady = false;
    portEXIT_CRITICAL(&bleMux);

    uint32_t t0 = millis();
    tft.startWrite();
    JRESULT res = TJpgDec.drawJpg(0, 0, jpgBuf, len);
    tft.endWrite();

    if (bleConnected && pTxChar) {
      uint8_t ack = (res == JDR_OK) ? 0x06 : 0x15;
      pTxChar->setValue(&ack, 1);
      pTxChar->notify();
    }
    Serial.printf("[BLE] Frame %u B | draw: %lu ms | res=%d\n",
                  (unsigned)len, (unsigned long)(millis() - t0), (int)res);
    return;
  }

  delay(2);
}
