# MotoNav – Thiết bị dẫn đường xe máy dùng ESP32 + màn hình TFT

Một "màn hình phụ" gắn trên ghi đông: điện thoại lo GPS, tính đường, ESP32 chỉ nhận dữ liệu qua Bluetooth (BLE) rồi **vẽ mini-map đường đi + mũi tên rẽ + khoảng cách**. Điện thoại có thể tắt màn hình trong lúc chạy.

> **Trạng thái tài liệu:** Code trong file này được viết theo API của thư viện nhưng **chưa được kiểm thử trên phần cứng thật**. Hãy coi nó là bộ khung xuất phát, đi từng giai đoạn ở mục 3 và sửa theo thực tế. Các điểm chưa chắc chắn được liệt kê ở mục 16.

---

## Mục lục

1. [Mục tiêu và ý tưởng](#1-mục-tiêu-và-ý-tưởng)
2. [Kiến trúc hệ thống](#2-kiến-trúc-hệ-thống)
3. [Lộ trình làm theo giai đoạn](#3-lộ-trình-làm-theo-giai-đoạn)
4. [Danh sách phần cứng](#4-danh-sách-phần-cứng)
5. [Màn hình đã chọn: ILI9341 2.4" 240x320](#5-màn-hình-đã-chọn-ili9341-24-240x320)
6. [Sơ đồ đấu dây ESP32 – màn hình](#6-sơ-đồ-đấu-dây-esp32--màn-hình)
7. [Nguồn điện trên xe máy](#7-nguồn-điện-trên-xe-máy)
8. [Cài đặt môi trường lập trình](#8-cài-đặt-môi-trường-lập-trình)
9. [Giai đoạn 1: Test màn hình](#9-giai-đoạn-1-test-màn-hình)
10. [Giao thức BLE giữa điện thoại và ESP32](#10-giao-thức-ble-giữa-điện-thoại-và-esp32)
11. [Giai đoạn 2: Firmware ESP32 hoàn chỉnh](#11-giai-đoạn-2-firmware-esp32-hoàn-chỉnh)
12. [Giai đoạn 3: Thử bằng nRF Connect (chưa cần app)](#12-giai-đoạn-3-thử-bằng-nrf-connect-chưa-cần-app)
13. [Giai đoạn 4: App điện thoại](#13-giai-đoạn-4-app-điện-thoại)
14. [Lắp lên xe máy](#14-lắp-lên-xe-máy)
15. [Xử lý sự cố](#15-xử-lý-sự-cố)
16. [Những điểm chưa chắc chắn cần tự xác minh](#16-những-điểm-chưa-chắc-chắn-cần-tự-xác-minh)
17. [An toàn khi sử dụng](#17-an-toàn-khi-sử-dụng)
18. [Hướng phát triển thêm](#18-hướng-phát-triển-thêm)
19. [Tài nguyên tham khảo](#19-tài-nguyên-tham-khảo)

---

## 1. Mục tiêu và ý tưởng

**Vấn đề:** ở các ngã rẽ nhiều ngách (rất phổ biến ở đô thị Việt Nam), dòng chữ "rẽ phải sau 50 m" dễ gây nhầm. Hình đường đi đơn giản thì nhìn một cái là hiểu.

**Giải pháp:** hiển thị **mini-map vector** (heading-up, xe luôn ở dưới giữa màn hình, hướng chạy luôn hướng lên trên) gồm:

- Đường đi phía trước khoảng 200–300 m, vẽ nét dày.
- Mũi tên kiểu rẽ + khoảng cách đến ngã rẽ ở thanh trên cùng.
- Tên đường và tốc độ.

**Vì sao không dùng thẳng Google Maps?** Google Maps không cung cấp dữ liệu tuyến đường cho thiết bị ngoài. Có thể đọc thông báo của Google Maps (Android) nhưng chỉ lấy được mũi tên và khoảng cách, **không có hình đường đi**. Vì vậy dự án này dùng **app tự viết** (gọi là "Kiểu B"): app tự lấy GPS, tự gọi dịch vụ tìm đường, rồi gửi dữ liệu xuống ESP32. Cách này cũng chạy được trên iPhone, còn Kiểu A (đọc thông báo) thì gần như không làm được trên iOS.

---

## 2. Kiến trúc hệ thống

```
 ┌───────────────────────── ĐIỆN THOẠI ─────────────────────────┐
 │  GPS ─► App MotoNav ─► Dịch vụ tìm đường (OSRM/GraphHopper…)  │
 │            │  (Foreground Service, chạy nền khi tắt màn hình) │
 │            ▼                                                  │
 │   Cắt đường 200–300 m phía trước, xoay heading-up,            │
 │   đổi sang toạ độ pixel (0..239, 0..255)                      │
 └────────────┬──────────────────────────────────────────────────┘
              │  BLE (gói ≤ 20 byte, khoảng 1 lần/giây)
              ▼
 ┌────────────────────────── ESP32 ──────────────────────────────┐
 │  Nhận gói ─► vẽ vào sprite 240x256 ─► đẩy lên màn hình TFT    │
 └───────────────────────────────────────────────────────────────┘
```

Phân công: **điện thoại làm phần nặng** (GPS, bản đồ, tính đường, xoay toạ độ). **ESP32 chỉ vẽ**, nên không cần lưu bản đồ.

---

## 3. Lộ trình làm theo giai đoạn

Làm lần lượt, xong giai đoạn nào kiểm tra ổn rồi mới sang giai đoạn tiếp. Đừng mua hộp, nguồn xe, giá gắn khi chưa chạy ổn trên bàn.

- [ ] **GĐ 0:** Mua ESP32 + màn hình + dây dupont (mục 4).
- [ ] **GĐ 1:** Đấu dây, nạp code test, thấy hình vẽ trên màn (mục 6, 9).
- [ ] **GĐ 2:** Nạp firmware hoàn chỉnh, ESP32 quảng bá BLE (mục 11).
- [ ] **GĐ 3:** Dùng app nRF Connect gửi gói hex thử, màn hình vẽ đúng (mục 12).
- [ ] **GĐ 4:** Viết app điện thoại: GPS + tìm đường + gửi BLE (mục 13).
- [ ] **GĐ 5:** Chạy thử ngoài đường bằng nguồn pin/sạc dự phòng, đi bộ hoặc đi xe đạp trước.
- [ ] **GĐ 6:** Làm nguồn xe máy, hộp chống nước, giá gắn (mục 7, 14).
- [ ] **GĐ 7:** Nâng cấp: chỉnh độ sáng, báo rung, junction view (mục 18).

---

## 4. Danh sách phần cứng

### Bản tối thiểu để chạy thử trên bàn

| Linh kiện | Gợi ý | Ghi chú |
|---|---|---|
| Vi điều khiển | ESP32 DevKit V1 (30 chân) | Có sẵn BLE. Khoảng 80–150k |
| Màn hình | Module LCD 2.4" 240x320 ILI9341 SPI, **không cảm ứng**, 14 chân | Mã Thegioiic IC13838, tham khảo [trang sản phẩm](https://www.thegioiic.com/lcd-2-4inch-240x320-ili9341-cam-ung-dien-tro-giao-tiep-spi), giá lúc kiểm tra khoảng 160.740 đ (có thể đã đổi) |
| Dây nối | Dây dupont cái–cái hoặc breadboard | Để thử trước khi hàn |
| Cáp USB | Micro-USB hoặc Type-C tuỳ board | Nạp code và cấp nguồn khi thử |

### Khi gắn lên xe máy

| Hạng mục | Gợi ý |
|---|---|
| Hạ áp nguồn | Module hạ áp 12V → 5V dòng ≥ 2A (LM2596 / XL4015), hoặc sạc USB gắn xe chống nước |
| Cầu chì | Cầu chì dây 2A đặt ở đầu vào 12V |
| Tụ lọc | Tụ hoá 470 µF (≥ 25V) + tụ gốm 100 nF ở đầu vào hạ áp |
| Hộp | Hộp nhựa kín IP65 có mặt trong suốt cho màn hình |
| Giá gắn | Đế kẹp ghi đông hoặc gương, tự thiết kế phần gắn hộp |
| Chống rung | Đệm cao su/xốp giữa hộp và đế, hàn chắc thay vì chỉ cắm dupont |
| Tuỳ chọn | Motor rung/buzzer báo rẽ, nút bấm, công tắc nguồn |

### Phương án màn hình khác (đã cân nhắc)

| Màn hình | Kích thước hiển thị | Nhận xét |
|---|---|---|
| ILI9341 2.4" 240x320 (**đang chọn**) | 36,72 x 48,96 mm | To nhất trong các lựa chọn rẻ, có chân LED |
| ST7789 2.0" 240x320 (icdayroi, 150k) | khoảng 30 x 41 mm | Chỉ 7 chân, không thấy chân đèn nền nên không chỉnh được độ sáng |
| ST7789 1.54" 240x240 IPS (icdayroi, 110k) | khoảng 28 x 28 mm | Hơi nhỏ cho xe máy, dùng để thử thì được |

---

## 5. Màn hình đã chọn: ILI9341 2.4" 240x320

**Thông số (theo bảng của nhà bán):**

| Thuộc tính | Giá trị |
|---|---|
| Driver | ILI9341 |
| Giao tiếp | SPI |
| Độ phân giải | 240 x 320 pixel, 65.536 màu |
| Cảm ứng | Không |
| Vùng nhìn | 36,72 x 48,96 mm |
| Điện áp cấp (VCC) | **5 V DC** (có mạch hạ áp trên board) |
| Đèn nền | LED |
| Nhiệt độ hoạt động | -10 đến +60 °C |
| Kích thước board | 77,18 x 42,72 mm |
| Lỗ vít | 4 lỗ Ø3,2 mm ở 4 góc |

**Chân hàng J2 (14 chân), từ trái sang phải:**

```
VCC  GND  CS  RESET  D/C  SDI(MOSI)  SCK  LED  SDO(MISO)  T_CLK  T_CS  T_DIN  T_DO  T_IRQ
 1    2    3    4      5      6        7    8      9        10    11     12    13    14
                                                            └──────── CẢM ỨNG ────────┘
```

- 5 chân cuối (T_CLK → T_IRQ) là **chân cảm ứng**. Module này không có cảm ứng, **bỏ trống, không đấu**.
- Hàng J4 (4 chân phía trên, nhãn mờ) có vẻ là khe **thẻ SD** mặt sau. Chưa dùng ở giai đoạn này, sau này có thể lưu bản đồ offline.
- Mức logic tín hiệu là **3,3 V**, nối thẳng với ESP32.

---

## 6. Sơ đồ đấu dây ESP32 – màn hình

Dùng SPI phần cứng VSPI của ESP32. Tránh GPIO 0, 2, 12, 15 vì ảnh hưởng quá trình khởi động và nạp code.

| Chân màn hình | Chân ESP32 | Ghi chú |
|---|---|---|
| VCC | **5V (VIN)** | Theo thông số là 5V |
| GND | GND | Nối chung mass với mọi thứ |
| CS | GPIO 5 | |
| RESET | GPIO 26 | |
| D/C | GPIO 27 | |
| SDI (MOSI) | GPIO 23 | VSPI MOSI |
| SCK | GPIO 18 | VSPI SCK |
| SDO (MISO) | GPIO 19 | Không bắt buộc, nối cho đủ |
| LED | **3,3V** (giai đoạn đầu) | Xem lưu ý bên dưới |
| T_CLK … T_IRQ | Bỏ trống | Cảm ứng |

**Về chân LED (đèn nền):**

- Giai đoạn đầu, nối LED vào **3,3 V** để đèn nền sáng cố định.
- **Không nối thẳng LED vào một chân GPIO** khi chưa biết dòng đèn nền: đèn nền có thể kéo dòng lớn hơn mức một chân ESP32 chịu được.
- Muốn chỉnh độ sáng bằng PWM, cần xem sơ đồ mạch của module (hỏi nhà bán) rồi mới thiết kế mạch điều khiển (ví dụ qua transistor). Để dành cho giai đoạn nâng cấp.

---

## 7. Nguồn điện trên xe máy

Điện xe máy là 12 V (có thể lên 14,4 V khi nổ máy) và nhiễu. ESP32 + màn hình chỉ cần 5 V, tiêu thụ ước tính khoảng 0,3–0,5 A (số ước tính, chưa đo).

```
 Ắc quy 12V ─► [Cầu chì 2A] ─► [Công tắc / sau khoá điện]
                                     │
                         [Tụ 470µF + 100nF]
                                     │
                       Module hạ áp (đặt đầu ra 5,0 V)
                                     │
                     ┌───────────────┴──────────────┐
                 ESP32 VIN (5V)               Màn hình VCC (5V)
                     └─────────── GND chung ────────┘
```

**Quy trình an toàn:**

1. **Chỉnh module hạ áp xuống đúng 5,0 V bằng đồng hồ vạn năng TRƯỚC khi nối vào ESP32 và màn hình.** Module hạ áp giá rẻ thường để đầu ra mặc định rất cao.
2. Lấy nguồn **sau công tắc chìa khoá** để không hao ắc quy khi xe tắt.
3. Chống nhiễu: tụ lọc ở đầu vào, tuỳ chọn thêm diode TVS (ví dụ họ SMBJ cho mạch 12 V) để chống xung điện.
4. Nếu không rành điện xe, **dùng bộ sạc USB gắn xe có sẵn** (loại chống nước) thay vì tự đấu vào ắc quy.
5. Khi thử trên bàn chỉ cần cáp USB từ máy tính.

---

## 8. Cài đặt môi trường lập trình

Có hai cách. **Khuyên dùng PlatformIO (VS Code)** vì cấu hình chân màn hình nằm ngay trong dự án, không phải sửa file bên trong thư viện.

### Cách A: PlatformIO

Tạo dự án mới (board: *Espressif ESP32 Dev Module*, framework: Arduino). File `platformio.ini`:

```ini
[env:esp32dev]
platform = espressif32
board = esp32dev
framework = arduino
monitor_speed = 115200

; Firmware có BLE khá lớn, cần phân vùng lớn hơn mặc định
board_build.partitions = huge_app.csv

lib_deps =
    bodmer/TFT_eSPI

build_flags =
    -D USER_SETUP_LOADED=1
    -D ILI9341_DRIVER=1
    -D TFT_WIDTH=240
    -D TFT_HEIGHT=320
    -D TFT_MOSI=23
    -D TFT_SCLK=18
    -D TFT_MISO=19
    -D TFT_CS=5
    -D TFT_DC=27
    -D TFT_RST=26
    -D LOAD_GLCD=1
    -D LOAD_FONT2=1
    -D LOAD_FONT4=1
    -D SPI_FREQUENCY=40000000
```

Mã nguồn đặt trong `src/main.cpp`.

### Cách B: Arduino IDE

1. Cài board **esp32** (Boards Manager, của Espressif), chọn *ESP32 Dev Module*.
2. Menu **Tools → Partition Scheme → Huge APP (3MB No OTA/1MB SPIFFS)** (nếu không, lỗi "sketch too big" khi biên dịch có BLE).
3. Cài thư viện **TFT_eSPI** (Library Manager).
4. Mở file `User_Setup.h` trong thư mục thư viện TFT_eSPI, bật đúng các dòng sau (và tắt các driver khác):

```cpp
#define ILI9341_DRIVER
#define TFT_WIDTH  240
#define TFT_HEIGHT 320
#define TFT_MOSI 23
#define TFT_SCLK 18
#define TFT_MISO 19
#define TFT_CS    5
#define TFT_DC   27
#define TFT_RST  26
#define LOAD_GLCD
#define LOAD_FONT2
#define LOAD_FONT4
#define SPI_FREQUENCY 40000000
```

**Mẹo:** nếu hình nhiễu hoặc lỗi khi dùng dây dupont dài, giảm `SPI_FREQUENCY` xuống `27000000`. Nếu màu bị ngược (đen thành trắng), thêm `#define TFT_INVERSION_ON` (hoặc đổi thành `TFT_INVERSION_OFF`).

---

## 9. Giai đoạn 1: Test màn hình

Nạp code sau để kiểm tra đấu dây. Màn hình nên hiện chữ, đường gấp khúc màu cyan và mũi tên xe màu vàng.

```cpp
#include <TFT_eSPI.h>

TFT_eSPI tft = TFT_eSPI();

void setup() {
  tft.init();
  tft.setRotation(0);            // màn dọc 240x320
  tft.fillScreen(TFT_BLACK);

  // Đường đi thử (nét dày 3 px)
  for (int i = -1; i <= 1; i++) {
    tft.drawLine(120 + i, 300, 120 + i, 180, TFT_CYAN);
    tft.drawLine(120 + i, 180, 200 + i, 100, TFT_CYAN);
  }

  // Mũi tên xe
  tft.fillTriangle(120, 270, 108, 300, 132, 300, TFT_YELLOW);

  tft.setTextColor(TFT_WHITE);
  tft.drawString("OK 240x320", 50, 10, 4);
}

void loop() {}
```

Nếu không lên hình, xem mục 15.

---

## 10. Giao thức BLE giữa điện thoại và ESP32

ESP32 làm **BLE peripheral** (thiết bị ngoại vi), điện thoại là **central**. Có một service và một characteristic chỉ để **ghi**.

| Thành phần | Giá trị |
|---|---|
| Tên thiết bị | `MotoNav` |
| Service UUID | `7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50` |
| Characteristic UUID | `7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50` |
| Thuộc tính | `WRITE` và `WRITE_WITHOUT_RESPONSE` |

Mỗi gói **tối đa 20 byte** để chạy ổn với MTU mặc định (23 byte). Byte đầu tiên là loại gói. Số nhiều byte là **little-endian**.

### Hệ toạ độ bản đồ

- Vùng bản đồ: **240 x 256 pixel**, nằm dưới thanh thông tin cao 64 px (tổng 240 x 320).
- Toạ độ `x` từ 0 đến 239, `y` từ 0 đến 255, gốc ở góc trên trái của vùng bản đồ.
- **Vị trí xe cố định tại (120, 220)**, hướng chạy luôn hướng lên (heading-up). Điện thoại phải tự xoay toạ độ trước khi gửi.

### Các loại gói

**0x01 – NAV (5 byte): chỉ dẫn rẽ**

| Byte | Nội dung |
|---|---|
| 0 | `0x01` |
| 1 | Kiểu rẽ (bảng bên dưới) |
| 2–3 | Khoảng cách đến điểm rẽ (mét, uint16 LE) |
| 4 | Tốc độ (km/h, uint8) |

Bảng **kiểu rẽ**:

| Mã | Ý nghĩa |
|---|---|
| 0 | Đi thẳng |
| 1 | Rẽ trái |
| 2 | Rẽ phải |
| 3 | Chếch trái |
| 4 | Chếch phải |
| 5 | Ngoặt trái gắt |
| 6 | Ngoặt phải gắt |
| 7 | Quay đầu |
| 8 | Vòng xuyến |
| 9 | Đến nơi |

**0x02 – ROUTE (đến 19 byte): một đoạn đường**

| Byte | Nội dung |
|---|---|
| 0 | `0x02` |
| 1 | Cờ: bit 0 = 1 nếu là gói đầu tiên của một tuyến mới (xoá bộ đệm) |
| 2 | Số điểm trong gói (tối đa 8) |
| 3… | Mỗi điểm 2 byte: `x`, `y` (uint8) |

Một tuyến 40 điểm = 5 gói ROUTE.

**0x03 – STREET (đến 20 byte): tên đường**

`0x03` + chuỗi ASCII (tối đa 19 ký tự, **không dấu** vì font mặc định không có chữ có dấu).

**0x04 – COMMIT (1 byte): áp dụng tuyến**

`0x04` báo đã gửi xong cả tuyến, ESP32 chuyển bộ đệm nhận sang bộ đệm hiển thị và vẽ lại.

**Thứ tự gửi mỗi giây:** STREET (khi đổi), NAV, rồi các gói ROUTE, cuối cùng COMMIT.

---

## 11. Giai đoạn 2: Firmware ESP32 hoàn chỉnh

Lưu thành `src/main.cpp` (PlatformIO) hoặc `.ino` (Arduino IDE).

Một số điểm thiết kế:

- Vẽ vào **sprite 8-bit** (240x256 = khoảng 61 KB) rồi đẩy lên màn hình một lần, tránh nhấp nháy. Không dùng sprite 16-bit (khoảng 123 KB) vì RAM của ESP32 khi chạy BLE khá eo hẹp.
- Callback BLE chỉ **lưu dữ liệu**, việc vẽ làm trong `loop()`. Dùng `portMUX` để tránh đọc/ghi dữ liệu cùng lúc.
- Dùng `getData()`/`getLength()` thay vì `getValue()` để code chạy được trên cả ESP32 Arduino core 2.x và 3.x.

```cpp
#include <Arduino.h>
#include <TFT_eSPI.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>

// ---------- Cấu hình ----------
#define SERVICE_UUID "7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50"
#define CHAR_UUID    "7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50"

#define PIN_BL   -1      // -1 = chân LED nối cố định 3,3V (xem mục 6)
#define MAP_W    240
#define MAP_H    256
#define BAR_H    64      // thanh thông tin phía trên
#define BIKE_X   120
#define BIKE_Y   220
#define MAX_PTS  48

// ---------- Đối tượng đồ hoạ ----------
TFT_eSPI tft = TFT_eSPI();
TFT_eSprite mapSpr = TFT_eSprite(&tft);

// ---------- Dữ liệu dùng chung giữa BLE và loop ----------
struct Pt { uint8_t x, y; };

portMUX_TYPE mux = portMUX_INITIALIZER_UNLOCKED;

Pt      route[MAX_PTS];     // tuyến đang hiển thị
uint8_t routeCount = 0;
Pt      rxRoute[MAX_PTS];   // tuyến đang nhận dở
uint8_t rxCount = 0;

uint8_t  turnType = 0;
uint16_t distM = 0;
uint8_t  speedKmh = 0;
char     street[20] = "";

volatile bool dirty = true;
volatile bool connected = false;
volatile bool connChanged = true;

// Góc xoay mũi tên cho từng kiểu rẽ (độ, 0 = lên trên, dương = sang phải)
const int16_t TURN_ANGLE[8] = {0, -90, 90, -45, 45, -135, 135, 180};

// ---------- Callback BLE ----------
class RxCb : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    uint8_t *d = c->getData();
    size_t len = c->getLength();
    if (d == nullptr || len < 1) return;

    portENTER_CRITICAL(&mux);
    switch (d[0]) {
      case 0x01:  // NAV
        if (len >= 5) {
          turnType = d[1];
          distM = (uint16_t)d[2] | ((uint16_t)d[3] << 8);
          speedKmh = d[4];
          dirty = true;
        }
        break;

      case 0x02:  // ROUTE chunk
        if (len >= 3) {
          if (d[1] & 0x01) rxCount = 0;
          uint8_t cnt = d[2];
          for (uint8_t i = 0; i < cnt && (4 + 2 * i) < len && rxCount < MAX_PTS; i++) {
            rxRoute[rxCount].x = d[3 + 2 * i];
            rxRoute[rxCount].y = d[4 + 2 * i];
            rxCount++;
          }
        }
        break;

      case 0x03: {  // STREET
        size_t n = len - 1;
        if (n > sizeof(street) - 1) n = sizeof(street) - 1;
        memcpy(street, d + 1, n);
        street[n] = 0;
        dirty = true;
        break;
      }

      case 0x04:  // COMMIT
        memcpy(route, rxRoute, sizeof(route));
        routeCount = rxCount;
        dirty = true;
        break;
    }
    portEXIT_CRITICAL(&mux);
  }
};

class SrvCb : public BLEServerCallbacks {
  void onConnect(BLEServer *) override {
    connected = true;
    connChanged = true;
  }
  void onDisconnect(BLEServer *) override {
    connected = false;
    connChanged = true;
    BLEDevice::startAdvertising();   // cho phép kết nối lại
  }
};

// ---------- Hàm vẽ ----------
void thickLine(TFT_eSprite &s, int x0, int y0, int x1, int y1, int w, uint16_t c) {
  int r = w / 2;
  for (int dx = -r; dx <= r; dx++) {
    for (int dy = -r; dy <= r; dy++) {
      if (dx * dx + dy * dy <= r * r) s.drawLine(x0 + dx, y0 + dy, x1 + dx, y1 + dy, c);
    }
  }
}

void drawArrow(int cx, int cy, float angDeg, int len, uint16_t col) {
  float a = angDeg * DEG_TO_RAD;
  float dx = sin(a), dy = -cos(a);   // vector hướng mũi tên
  float px = -dy, py = dx;           // vector vuông góc
  int tx = cx + dx * len / 2, ty = cy + dy * len / 2;   // đầu mũi tên
  int bx = cx - dx * len / 2, by = cy - dy * len / 2;   // đuôi

  for (int o = -2; o <= 2; o++) {    // thân dày 5 px
    tft.drawLine(bx + px * o, by + py * o, tx + px * o, ty + py * o, col);
  }
  int hl = len / 3;
  int h1x = tx - dx * hl + px * hl * 0.8, h1y = ty - dy * hl + py * hl * 0.8;
  int h2x = tx - dx * hl - px * hl * 0.8, h2y = ty - dy * hl - py * hl * 0.8;
  tft.fillTriangle(tx, ty, h1x, h1y, h2x, h2y, col);
}

void drawTurnIcon(uint8_t t) {
  const int cx = 32, cy = 32;
  tft.fillRect(0, 0, 64, BAR_H, TFT_BLACK);
  if (t <= 7) {
    drawArrow(cx, cy, TURN_ANGLE[t], 48, TFT_GREEN);
  } else if (t == 8) {                       // vòng xuyến: vòng tròn + mũi tên lên
    tft.drawCircle(cx, cy + 8, 14, TFT_GREEN);
    tft.drawCircle(cx, cy + 8, 13, TFT_GREEN);
    tft.fillTriangle(cx, 4, cx - 8, 18, cx + 8, 18, TFT_GREEN);
  } else {                                   // đến nơi
    tft.fillCircle(cx, cy, 18, TFT_RED);
    tft.fillCircle(cx, cy, 8, TFT_WHITE);
  }
}

void render() {
  // Lấy bản sao dữ liệu dưới khoá
  Pt snap[MAX_PTS];
  uint8_t n, t, sp;
  uint16_t d;
  char st[20];
  bool conn;

  portENTER_CRITICAL(&mux);
  memcpy(snap, route, sizeof(route));
  n = routeCount; t = turnType; d = distM; sp = speedKmh;
  strncpy(st, street, sizeof(st)); st[sizeof(st) - 1] = 0;
  conn = connected;
  dirty = false;
  connChanged = false;
  portEXIT_CRITICAL(&mux);

  // ----- Thanh thông tin phía trên -----
  tft.fillRect(0, 0, 240, BAR_H, TFT_BLACK);
  if (conn) {
    drawTurnIcon(t);
    char buf[16];
    if (d >= 1000) snprintf(buf, sizeof(buf), "%u.%u km", d / 1000, (d % 1000) / 100);
    else           snprintf(buf, sizeof(buf), "%u m", d);
    tft.setTextColor(TFT_WHITE, TFT_BLACK);
    tft.setTextSize(2);
    tft.drawString(buf, 72, 8, 4);
    tft.setTextSize(1);
  } else {
    tft.setTextColor(TFT_ORANGE, TFT_BLACK);
    tft.drawString("Cho ket noi BLE...", 20, 20, 4);
  }

  // ----- Vùng bản đồ (vẽ vào sprite) -----
  mapSpr.fillSprite(TFT_BLACK);

  if (n >= 2) {
    for (uint8_t i = 0; i + 1 < n; i++) {
      thickLine(mapSpr, snap[i].x, snap[i].y, snap[i + 1].x, snap[i + 1].y, 5, TFT_CYAN);
    }
    // Chấm đầu mút điểm cuối đoạn đường hiển thị
    mapSpr.fillCircle(snap[n - 1].x, snap[n - 1].y, 5, TFT_MAGENTA);
  }

  // Xe (tam giác vàng)
  mapSpr.fillTriangle(BIKE_X, BIKE_Y - 14, BIKE_X - 10, BIKE_Y + 12, BIKE_X + 10, BIKE_Y + 12, TFT_YELLOW);

  // Tốc độ góc trên phải, tên đường góc dưới trái
  mapSpr.setTextColor(TFT_WHITE);
  char sbuf[12];
  snprintf(sbuf, sizeof(sbuf), "%u km/h", sp);
  mapSpr.drawRightString(sbuf, MAP_W - 4, 4, 2);
  mapSpr.drawString(st, 4, MAP_H - 18, 2);

  mapSpr.pushSprite(0, BAR_H);
}

// ---------- setup / loop ----------
void setup() {
  Serial.begin(115200);

  if (PIN_BL >= 0) {
    pinMode(PIN_BL, OUTPUT);
    digitalWrite(PIN_BL, HIGH);
  }

  tft.init();
  tft.setRotation(0);
  tft.fillScreen(TFT_BLACK);

  mapSpr.setColorDepth(8);
  if (!mapSpr.createSprite(MAP_W, MAP_H)) {
    Serial.println("Khong tao duoc sprite (thieu RAM)");
  }

  BLEDevice::init("MotoNav");
  BLEServer *srv = BLEDevice::createServer();
  srv->setCallbacks(new SrvCb());

  BLEService *svc = srv->createService(SERVICE_UUID);
  BLECharacteristic *ch = svc->createCharacteristic(
      CHAR_UUID,
      BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  ch->setCallbacks(new RxCb());
  svc->start();

  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(SERVICE_UUID);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.println("MotoNav san sang, dang quang ba BLE");
}

void loop() {
  static uint32_t last = 0;
  if ((dirty || connChanged) && millis() - last > 150) {   // tối đa khoảng 6 khung/giây
    last = millis();
    render();
  }
  delay(5);
}
```

---

## 12. Giai đoạn 3: Thử bằng nRF Connect (chưa cần app)

Cài ứng dụng **nRF Connect for Mobile** (Nordic) trên điện thoại.

1. Mở nRF Connect, quét, tìm thiết bị **MotoNav**, bấm **Connect**.
2. Mở service `7a1f0001-…`, bấm biểu tượng mũi tên lên ở characteristic `7a1f0002-…` để ghi.
3. Chọn kiểu dữ liệu **BYTE ARRAY (hex)**, nhập từng gói dưới đây rồi **Send**.

**Gói thử (theo thứ tự):**

| Mục đích | Hex |
|---|---|
| Rẽ phải, còn 150 m, 35 km/h | `01 02 96 00 23` |
| Tên đường "Nguyen Hue" | `03 4E 67 75 79 65 6E 20 48 75 65` |
| Tuyến mới 4 điểm: (120,220) → (120,150) → (120,100) → (180,60) | `02 01 04 78 DC 78 96 78 64 B4 3C` |
| Áp dụng tuyến | `04` |

Kết quả mong đợi: thanh trên hiện mũi tên rẽ phải và "150 m", bản đồ hiện đường cyan đi lên rồi chếch sang phải, góc trên phải ghi "35 km/h", góc dưới trái ghi "Nguyen Hue".

Giải thích số hex: `96` = 150, `00` = phần cao của 150 m; `23` = 35 km/h; `78` = 120, `DC` = 220, `64` = 100, `B4` = 180, `3C` = 60.

Chỉ khi bước này chạy đúng mới nên sang viết app.

---

## 13. Giai đoạn 4: App điện thoại

### 13.1 Chọn công cụ

| Công cụ | Phù hợp khi | Ghi chú |
|---|---|---|
| **Flutter** (khuyên dùng) | Muốn một mã nguồn cho Android và iPhone | Có đủ gói BLE, GPS, chạy nền |
| Kotlin (Android native) | Chỉ dùng Android, cần kiểm soát chạy nền | Khó hơn khi người mới học |
| MIT App Inventor | Muốn thử nhanh, ít code | Hạn chế về chạy nền và phần tính toán |

Với Flutter, các gói thường dùng: `flutter_blue_plus` (BLE), `geolocator` (GPS), `flutter_foreground_task` hoặc `flutter_background_service` (chạy nền), `http` (gọi API tìm đường).

### 13.2 Luồng hoạt động của app

1. Người dùng chọn điểm đến (tìm địa chỉ bằng dịch vụ geocoding, ví dụ Nominatim của OpenStreetMap, Mapbox hoặc Google Places; chú ý điều khoản sử dụng của từng dịch vụ).
2. App lấy vị trí hiện tại, gọi API tìm đường để lấy **polyline toàn tuyến** và **danh sách bước rẽ**.
3. Mỗi giây:
   - Lấy GPS (vị trí, hướng chạy, tốc độ).
   - Tìm điểm trên tuyến gần xe nhất, cắt lấy khoảng 200–300 m phía trước.
   - Đổi sang toạ độ pixel, xoay heading-up, giảm xuống tối đa khoảng 40 điểm.
   - Tính khoảng cách đến bước rẽ kế tiếp, xác định kiểu rẽ.
   - Gửi các gói BLE (mục 10).
4. Nếu xe lệch khỏi tuyến quá một ngưỡng (ví dụ 30–50 m), gọi lại API tìm đường (re-route).

### 13.3 Gọi API tìm đường (ví dụ OSRM)

```
https://router.project-osrm.org/route/v1/driving/{lonA},{latA};{lonB},{latB}?overview=full&geometries=geojson&steps=true
```

- Chú ý thứ tự **kinh độ trước, vĩ độ sau**.
- Máy chủ demo của OSRM chỉ để thử nghiệm, không dành cho dùng thường xuyên. Về lâu dài nên tự dựng OSRM/GraphHopper hoặc dùng dịch vụ có API key (Mapbox, GraphHopper Cloud…).
- **Lưu ý riêng cho xe máy ở Việt Nam:** profile `driving` là của ô tô, có thể dẫn qua đường cấm xe máy hoặc bỏ qua các hẻm xe máy đi được. Hãy kiểm tra kết quả thực tế, và cân nhắc dịch vụ có profile xe máy.

**Ánh xạ kiểu rẽ từ OSRM** (`steps[i].maneuver`) sang mã của giao thức:

| `type` / `modifier` của OSRM | Mã |
|---|---|
| `straight` hoặc `continue` | 0 |
| `turn` + `left` | 1 |
| `turn` + `right` | 2 |
| `slight left` | 3 |
| `slight right` | 4 |
| `sharp left` | 5 |
| `sharp right` | 6 |
| `uturn` | 7 |
| `roundabout` / `rotary` | 8 |
| `arrive` | 9 |

### 13.4 Chuyển toạ độ GPS sang pixel (heading-up)

```dart
import 'dart:math';
import 'dart:ui';

/// Đổi (lat, lon) sang toạ độ pixel trên màn hình bản đồ 240x256,
/// xe nằm ở (120, 220) và luôn hướng lên trên.
/// headingDeg: hướng chạy, tính theo chiều kim đồng hồ từ hướng Bắc.
/// pxPerM: số pixel mỗi mét (0.8 = nhìn xa khoảng 275 m phía trước).
Offset toMap(double lat, double lon,
             double lat0, double lon0,
             double headingDeg, double pxPerM) {
  const R = 6371000.0;
  final dLat = (lat - lat0) * pi / 180;
  final dLon = (lon - lon0) * pi / 180;
  final north = dLat * R;
  final east  = dLon * R * cos(lat0 * pi / 180);

  final h = headingDeg * pi / 180;
  final forward = east * sin(h) + north * cos(h);   // mét phía trước xe
  final right   = east * cos(h) - north * sin(h);   // mét sang phải xe

  return Offset(120 + right * pxPerM, 220 - forward * pxPerM);
}
```

**Gợi ý:**

- Hướng chạy lấy từ GPS (`Position.heading`) khi tốc độ trên khoảng 3 km/h; dưới ngưỡng đó giữ hướng cũ vì GPS khi đứng yên báo hướng rất nhiễu.
- **Tự phóng to khi gần ngã rẽ** (ví dụ `pxPerM = 2.0` khi còn dưới 80 m, `0.8` khi còn xa). Đây chính là điểm giúp nhìn rõ các ngã rẽ nhiều ngách.
- Điểm nằm ngoài vùng 0–239 / 0–255 thì kẹp (`clamp`) vào biên để đường không bị đứt.

### 13.5 Đóng gói và gửi gói BLE

```dart
import 'dart:typed_data';
import 'dart:ui';

Uint8List navPacket(int turn, int distM, int speedKmh) => Uint8List.fromList([
      0x01,
      turn,
      distM & 0xFF,
      (distM >> 8) & 0xFF,
      speedKmh.clamp(0, 255).toInt(),
    ]);

Uint8List streetPacket(String asciiName) {
  final bytes = asciiName.codeUnits.take(19).toList();
  return Uint8List.fromList([0x03, ...bytes]);
}

List<Uint8List> routePackets(List<Offset> pts) {
  final out = <Uint8List>[];
  for (int i = 0; i < pts.length; i += 8) {
    final chunk = pts.skip(i).take(8).toList();
    final b = <int>[0x02, i == 0 ? 1 : 0, chunk.length];
    for (final p in chunk) {
      b.add(p.dx.round().clamp(0, 239).toInt());
      b.add(p.dy.round().clamp(0, 255).toInt());
    }
    out.add(Uint8List.fromList(b));
  }
  out.add(Uint8List.fromList([0x04]));   // COMMIT
  return out;
}
```

Khung kết nối với `flutter_blue_plus` (tên hàm có thể khác theo phiên bản, tham khảo tài liệu của gói):

```dart
final serviceUuid = Guid('7a1f0001-5d3c-4b6e-9a2e-3f0c1d2b4a50');
final charUuid    = Guid('7a1f0002-5d3c-4b6e-9a2e-3f0c1d2b4a50');

// 1) Quét tìm "MotoNav"
await FlutterBluePlus.startScan(withServices: [serviceUuid]);
// 2) Kết nối, tìm service, lấy characteristic
await device.connect();
final services = await device.discoverServices();
final ch = services
    .firstWhere((s) => s.uuid == serviceUuid)
    .characteristics
    .firstWhere((c) => c.uuid == charUuid);
// 3) Gửi gói (ghi không cần phản hồi để nhanh)
await ch.write(navPacket(2, 150, 35), withoutResponse: true);
```

Gửi các gói cách nhau một chút (vài chục mili giây) nếu thấy mất gói.

### 13.6 Chạy nền khi tắt màn hình (rất quan trọng)

**Android:**

- Chạy app bằng **Foreground Service** (có thông báo cố định), nếu không hệ điều hành sẽ ngưng app khi tắt màn hình.
- Xin các quyền: vị trí chính xác, **vị trí chạy nền ("Luôn cho phép")**, Bluetooth (`BLUETOOTH_SCAN` và `BLUETOOTH_CONNECT` từ Android 12 trở lên), thông báo. Từ Android 14 phải khai báo đúng loại foreground service (vị trí, thiết bị kết nối).
- **Tắt tối ưu hoá pin** cho app. Nhiều máy Xiaomi, Oppo, Vivo, Samsung tự động tắt app nền rất mạnh, cần cho phép "tự khởi động" và "không hạn chế pin" trong cài đặt máy.

**iPhone:** bật Background Modes (Location updates, Uses Bluetooth LE accessories). Chạy nền với GPS và BLE được, nhưng iOS giới hạn khá nhiều; nên thử sớm.

### 13.7 Phương án tạm khi chưa viết app

Có thể dùng app đọc thông báo Google Maps rồi chuyển tiếp qua BLE (Android), tìm từ khoá *"ESP32 navigation Google Maps notification BLE"* trên GitHub. Cách này chỉ có **mũi tên và khoảng cách, không có hình đường đi**, và nên coi là bước tạm.

---

## 14. Lắp lên xe máy

**Hộp và màn hình**

- Chừa không gian cho board **77,18 x 42,72 mm** (nên làm hộp từ khoảng 85 x 50 mm trở lên, cộng thêm ESP32 và dây). Vùng nhìn 36,72 x 48,96 mm nằm lệch về một phía board, hàng chân ở phía dưới.
- Mặt trước dùng acrylic/kính trong, có thể thêm lớp chống chói. Màn TFT khá khó đọc dưới nắng gắt, nên che nắng bằng một mái nhỏ phía trên màn.
- Hộp cần **kín nước** nhưng cũng cần thoát nhiệt. Màn chỉ chịu tối đa khoảng 60 °C, để dưới nắng trong hộp kín dễ nóng.

**Cơ khí**

- Gắn lên ghi đông hoặc gương bằng đế kẹp có đệm cao su chống rung.
- Hàn chắc các chân, không dùng dây dupont cắm lỏng trên xe. Bọc co nhiệt các mối nối.
- Đi dây gọn, tránh chỗ xoay của tay lái.

**Góc nhìn:** thử trước ở đúng vị trí và góc lắp thật. Nếu panel là loại TN, nhìn xiên có thể bị tối hoặc ngả màu, cần chỉnh góc nghiêng hộp.

---

## 15. Xử lý sự cố

| Triệu chứng | Nguyên nhân thường gặp | Cách xử lý |
|---|---|---|
| Màn hình trắng hoặc tối đen | Sai VCC, sai chân CS/DC/RESET, thiếu mass chung | Kiểm tra lại bảng đấu dây mục 6; VCC phải là **5V** |
| Có hình nhưng màu sai (đen ↔ trắng) | Cần đảo màu | Thêm `-D TFT_INVERSION_ON=1` hoặc đổi sang `TFT_INVERSION_OFF` |
| Hình nhiễu, vỡ, nhấp nháy | Dây dài, SPI quá nhanh | Giảm `SPI_FREQUENCY` còn `27000000`, hoặc dùng dây ngắn hơn |
| Hình bị xoay, lật | Sai hướng | Đổi `tft.setRotation(0..3)` |
| Lỗi *"sketch too big"* khi biên dịch | Phân vùng mặc định nhỏ | Chọn *Huge APP* (Arduino IDE) hoặc `board_build.partitions = huge_app.csv` (PlatformIO) |
| Treo, khởi động lại liên tục, log báo không tạo được sprite | Thiếu RAM | Dùng sprite 8-bit (đã dùng sẵn), giảm `MAP_H`, tắt các tính năng không cần |
| Không thấy thiết bị "MotoNav" khi quét BLE | Chưa nạp firmware BLE hoặc ESP32 treo | Xem log Serial 115200 baud; reset board |
| Kết nối được nhưng màn hình không đổi | Sai UUID, sai kiểu dữ liệu, ghi sai characteristic | Kiểm tra UUID; trong nRF Connect gửi kiểu BYTE ARRAY |
| Đứt BLE khi tắt màn hình điện thoại | Hệ điều hành ngưng app nền | Làm theo mục 13.6, tắt tối ưu hoá pin |
| ESP32 tự reset khi chạy trên xe | Nguồn nhiễu hoặc sụt áp | Kiểm tra module hạ áp có đủ dòng, thêm tụ lọc, chỉnh đúng 5,0 V |
| Mất nhiều gói BLE | Gửi quá nhanh | Giãn cách giữa các gói, dùng `writeWithoutResponse` và gửi khoảng 1 lần/giây |

---

## 16. Những điểm chưa chắc chắn cần tự xác minh

Để tránh bất ngờ, đây là những chỗ thông tin chưa đầy đủ hoặc chưa được kiểm tra:

1. **Code chưa chạy thử trên phần cứng thật.** Cả firmware lẫn code Dart đều có thể cần chỉnh nhỏ (đặc biệt theo phiên bản thư viện `TFT_eSPI`, ESP32 Arduino core, `flutter_blue_plus`).
2. **Điều khiển độ sáng đèn nền:** chưa rõ board có transistor điều khiển chân LED hay không. Cần xem sơ đồ mạch hoặc hỏi nhà bán trước khi dùng PWM.
3. **Loại panel (IPS hay TN):** bảng thông số không ghi. Nhiều khả năng là TN, nhìn xiên dễ ngả màu.
4. **Nhãn 4 chân hàng J4:** trên sơ đồ mờ, suy đoán là SD_CS/MOSI/MISO/SCK.
5. **Dòng tiêu thụ 0,3–0,5 A** chỉ là ước tính, nên đo thực tế khi lắp nguồn.
6. **Giá và tồn kho** ở các shop thay đổi theo thời gian.
7. **Chất lượng tuyến đường cho xe máy:** các dịch vụ tìm đường miễn phí có thể không phản ánh đúng đường xe máy được phép đi.

---

## 17. An toàn khi sử dụng

- Thiết lập điểm đến **trước khi chạy**. Không thao tác điện thoại hay thiết bị khi đang lái.
- Thiết bị chỉ là công cụ hỗ trợ, **vẫn phải quan sát đường và tuân thủ biển báo, luật giao thông** tại nơi bạn chạy.
- Giữ mắt nhìn màn hình thật ngắn (dưới 1–2 giây). Thiết kế hiển thị thật đơn giản, nét dày, độ tương phản cao.
- Nhờ người có chuyên môn kiểm tra nếu đấu nguồn trực tiếp vào hệ thống điện xe. Đặt cầu chì ở đầu vào 12 V.
- Gắn chắc chắn, tránh để thiết bị rơi hoặc che tầm nhìn.

---

## 18. Hướng phát triển thêm

- **Chỉnh độ sáng tự động:** thêm cảm biến ánh sáng (LDR) và điều khiển đèn nền qua mạch driver (sau khi xác định được mạch đèn nền, mục 16).
- **Báo rẽ bằng rung/còi:** motor rung hoặc buzzer, kêu trước ngã rẽ để đỡ phải nhìn màn.
- **Nút bấm:** 2–3 nút để đổi chế độ hiển thị, zoom, độ sáng.
- **Junction view (hiển thị ngã rẽ phóng to):** app lấy các nhánh đường quanh điểm rẽ từ OpenStreetMap (Overpass API) và gửi xuống, ESP32 vẽ dạng hình ngôi sao và tô sáng nhánh cần đi. Giải quyết đúng vấn đề ngã rẽ nhiều ngách, nhưng phần app phức tạp hơn nhiều.
- **Vẽ thêm đường nhánh xung quanh** để dễ định hướng.
- **Chạy độc lập không cần điện thoại:** thêm module GPS (NEO-6M/NEO-M8N) và thẻ SD lưu bản đồ offline (khe SD trên board đã có sẵn). Phần tính đường sẽ phức tạp hơn nhiều.
- **Cập nhật firmware qua BLE/WiFi (OTA)** (cần đổi phân vùng mặc định).
- **Nâng cấp màn hình:** màn lớn hơn (ví dụ 3.2"–3.5" ILI9488) nếu thấy 2.4" còn nhỏ; code đổi chủ yếu ở độ phân giải và cấu hình thư viện.

---

## 19. Tài nguyên tham khảo

- **TFT_eSPI** (thư viện màn hình): https://github.com/Bodmer/TFT_eSPI
- **ESP32 Arduino core** (Espressif): tài liệu và thư viện BLE đi kèm
- **nRF Connect for Mobile** (Nordic Semiconductor): ứng dụng thử BLE
- **OSRM** (tìm đường mã nguồn mở): https://project-osrm.org
- **OpenStreetMap / Overpass API**: dữ liệu bản đồ và truy vấn đường
- **flutter_blue_plus**, **geolocator**, **flutter_foreground_task**: các gói trên https://pub.dev
- **Trang sản phẩm màn hình đã chọn:** https://www.thegioiic.com/lcd-2-4inch-240x320-ili9341-cam-ung-dien-tro-giao-tiep-spi

---

*Phiên bản tài liệu: 1.0 – tổng hợp từ quá trình trao đổi thiết kế. Hãy cập nhật file này khi bạn thay đổi chân, giao thức hoặc phần cứng.*
