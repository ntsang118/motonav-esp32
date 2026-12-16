#include <Arduino.h>
#include <WiFi.h>
#include <NimBLEDevice.h>
#include <TFT_eSPI.h>
#include <TJpg_Decoder.h>
#include "wifi_config.h"

#define MAX_JPG_SIZE (32 * 1024)  // 32 KB du cho anh JPEG 240x320

// BLE UUIDs (dong bo voi App Android & Web Bluetooth)
#define SERVICE_UUID "7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50"
#define RX_CHAR_UUID "7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50"
#define TX_CHAR_UUID "7a1f0003-5d3c-4b6e-9a2e-3f0c1d2b4a50"

TFT_eSPI tft = TFT_eSPI();
WiFiServer server(STREAM_PORT);
WiFiClient client;

uint8_t *jpgBuf = nullptr;
bool isApMode = false;
String currentIp = "";

// Trang thai nhan khung hinh qua BLE
NimBLECharacteristic *pTxChar = nullptr;
volatile bool bleConnected = false;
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

void drawWaitingScreen(const char *statusLine) {
  tft.fillScreen(TFT_BLACK);

  // Thanh tieu de xanh la kieu Google Maps
  tft.fillRect(0, 0, 240, 52, 0x0407);
  tft.setTextColor(TFT_WHITE, 0x0407);
  tft.drawCentreString("MotoNav Map", 120, 14, 4);

  // Thong tin BLE
  tft.setTextColor(TFT_GREEN, TFT_BLACK);
  tft.drawString("BLE: MotoNav (San sang)", 14, 68, 2);

  // Thong tin WiFi
  tft.setTextColor(TFT_CYAN, TFT_BLACK);
  tft.drawString(isApMode ? "WiFi AP: " AP_SSID : "WiFi STA: " WIFI_SSID, 14, 96, 2);

  tft.setTextColor(TFT_YELLOW, TFT_BLACK);
  String addr = "IP: " + currentIp + ":" + String(STREAM_PORT);
  tft.drawString(addr, 14, 122, 2);

  tft.drawFastHLine(14, 156, 212, TFT_DARKGREY);

  tft.setTextColor(TFT_LIGHTGREY, TFT_BLACK);
  tft.drawString(statusLine, 14, 174, 2);
  tft.drawString("Ho tro: BLE + WiFi TCP", 14, 198, 2);

  char ramBuf[32];
  snprintf(ramBuf, sizeof(ramBuf), "Free RAM: %u KB", (unsigned)(ESP.getFreeHeap() / 1024));
  tft.setTextColor(TFT_DARKGREY, TFT_BLACK);
  tft.drawString(ramBuf, 14, 294, 2);
}

// ---------- BLE Callbacks ----------
class ServerCallbacks : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *pServer, ble_gap_conn_desc *desc) override {
    bleConnected = true;
    // Yeu cau khoang ket noi nhanh (7.5ms - 15ms) de stream JPEG muot
    pServer->updateConnParams(desc->conn_handle, 6, 12, 0, 100);
    Serial.println("[BLE] Dien thoai da ket noi!");
  }

  void onDisconnect(NimBLEServer *pServer) override {
    portENTER_CRITICAL(&bleMux);
    bleConnected = false;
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
      // Goi bat dau khung hinh moi: [0x10, uint32_t totalLen (LE)]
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
      // Goi du lieu JPEG: [0x11, data...]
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
  Serial.println("[BLE] MotoNav da san sang (MTU 512)");
}

void setupWiFi() {
  if (strlen(WIFI_SSID) > 0) {
    WiFi.mode(WIFI_STA);
    WiFi.setSleep(true); // Bat buoc khi chay song song WiFi + BLE tren ESP32
    WiFi.begin(WIFI_SSID, WIFI_PASS);

    tft.fillScreen(TFT_BLACK);
    tft.setTextColor(TFT_WHITE, TFT_BLACK);
    tft.drawCentreString("Dang ket noi WiFi...", 120, 130, 2);
    tft.drawCentreString(WIFI_SSID, 120, 154, 2);

    uint32_t t0 = millis();
    while (WiFi.status() != WL_CONNECTED && millis() - t0 < 10000) {
      delay(250);
      Serial.print(".");
    }
    Serial.println();

    if (WiFi.status() == WL_CONNECTED) {
      isApMode = false;
      currentIp = WiFi.localIP().toString();
      Serial.printf("[WiFi] Da ket noi! IP: %s:%d\n", currentIp.c_str(), STREAM_PORT);
      return;
    }
    Serial.println("[WiFi] Ket noi STA that bai, chuyen sang AP...");
  }

  WiFi.mode(WIFI_AP);
  WiFi.softAP(AP_SSID, AP_PASS);
  isApMode = true;
  currentIp = WiFi.softAPIP().toString();
  Serial.printf("[WiFi] AP: %s / %s | IP: %s:%d\n",
                AP_SSID, AP_PASS, currentIp.c_str(), STREAM_PORT);
}

bool readExact(WiFiClient &c, uint8_t *buf, size_t len, uint32_t timeoutMs = 2000) {
  size_t got = 0;
  uint32_t lastActivity = millis();
  while (got < len) {
    if (!c.connected()) return false;
    int avail = c.available();
    if (avail > 0) {
      int toRead = min((size_t)avail, len - got);
      int n = c.read(buf + got, toRead);
      if (n > 0) {
        got += n;
        lastActivity = millis();
      }
    } else {
      if (millis() - lastActivity > timeoutMs) return false;
      delay(1);
    }
  }
  return true;
}

void setup() {
  Serial.begin(115200);
  delay(200);

  tft.init();
  tft.setRotation(0);
  tft.fillScreen(TFT_BLACK);

  TJpgDec.setJpgScale(1);
  TJpgDec.setSwapBytes(true);
  TJpgDec.setCallback(tftOutput);

  setupBLE();
  setupWiFi();

  jpgBuf = (uint8_t *)malloc(MAX_JPG_SIZE);
  if (!jpgBuf) {
    Serial.println("LOI: Khong du RAM cap phat jpgBuf!");
    tft.setTextColor(TFT_RED, TFT_BLACK);
    tft.drawCentreString("THIEU RAM!", 120, 150, 4);
    while (true) delay(1000);
  }

  server.begin();
  server.setNoDelay(true);

  Serial.printf("Free heap sau khoi tao: %u bytes\n", (unsigned)ESP.getFreeHeap());
  drawWaitingScreen("Cho anh tu BLE hoac WiFi");
}

void loop() {
  // 1) Uu tien xu ly khung hinh tu BLE neu da nhan du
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

  // Neu BLE dang nhan do du lieu, khong ghi de jpgBuf bang WiFi
  if (bleReceiving) {
    delay(1);
    return;
  }

  // 2) Xu ly khung hinh tu WiFi TCP
  if (server.hasClient()) {
    if (client && client.connected()) {
      client.stop();
    }
    client = server.available();
    client.setNoDelay(true);
    Serial.println("[WiFi] Client da ket noi!");
  }

  if (!client || !client.connected()) {
    delay(5);
    return;
  }

  if (client.available() < 6) {
    delay(1);
    return;
  }

  uint8_t hdr[6];
  if (!readExact(client, hdr, 6, 1500)) return;

  if (hdr[0] != 'M' || hdr[1] != 'N') {
    while (client.available()) client.read();
    return;
  }

  uint32_t jpgLen = (uint32_t)hdr[2] |
                    ((uint32_t)hdr[3] << 8) |
                    ((uint32_t)hdr[4] << 16) |
                    ((uint32_t)hdr[5] << 24);

  if (jpgLen == 0 || jpgLen > MAX_JPG_SIZE) {
    Serial.printf("[WiFi] Kich thuoc JPEG khong hop le: %u\n", (unsigned)jpgLen);
    client.stop();
    drawWaitingScreen("Loi goi tin WiFi");
    return;
  }

  uint32_t t0 = millis();
  if (!readExact(client, jpgBuf, jpgLen, 3000)) {
    client.stop();
    drawWaitingScreen("Mat ket noi WiFi");
    return;
  }

  tft.startWrite();
  JRESULT res = TJpgDec.drawJpg(0, 0, jpgBuf, jpgLen);
  tft.endWrite();

  uint8_t ack = (res == JDR_OK) ? 0x06 : 0x15;
  client.write(&ack, 1);

  Serial.printf("[WiFi] Frame %u B | draw: %lu ms | res=%d\n",
                (unsigned)jpgLen, (unsigned long)(millis() - t0), (int)res);
}
