# fafoshop-print-agent

Local print agent chạy trên máy POS — nhận lệnh in từ frontend `fafoshop`
(Angular) qua HTTP nội bộ (`http://127.0.0.1:9199`) và in thẳng ra máy in
bằng `javax.print` (chuẩn JDK), KHÔNG qua popup in của trình duyệt, KHÔNG
phụ thuộc phần mềm in ấn thứ 3 (kiểu QZ Tray).

Thiết kế đầy đủ (lý do các quyết định, luồng in, user case đổi phương thức
thanh toán...): xem `../docs/pos-in-hoa-don.md` ở gốc workspace.

## Build & chạy lúc dev (mọi hệ điều hành có JDK 17+)

```bash
mvn -o package
java -jar target/fafoshop-print-agent.jar
```

Mặc định lắng nghe `127.0.0.1:9199`, cho phép origin `http://localhost:4200`.
Muốn đổi port/origin mà không build lại: tạo file `agent.properties` CÙNG
thư mục với file `.jar`:

```properties
port=9199
allowedOrigins=http://localhost:4200,https://pos.fafoshop.vn
# CHỈ bật lúc debug — lưu đè ảnh vừa in vào agent-last-print.png để kiểm tra
# đúng nội dung agent nhận được (tách bạch lỗi render FE khỏi lỗi in vật lý).
# KHÔNG bật ở môi trường thật vì sẽ lưu lại nội dung hoá đơn khách trên đĩa.
debugSaveLastPrint=false
```

## Kiểm tra nhanh (không cần frontend)

```bash
curl http://127.0.0.1:9199/health
curl http://127.0.0.1:9199/printers
curl -X POST http://127.0.0.1:9199/print \
  -H "Content-Type: application/json" \
  -d '{"printerName":"TEN_MAY_IN","content":"Xin chao\nTest in thu\n"}'
```

## In bill thật (đường `imageBase64`) vs test nhanh (đường `content`)

- `POST /print` với `{"printerName":"...","imageBase64":"<PNG base64>"}` —
  đường CHÍNH dùng để in bill thật: frontend vẽ toàn bộ bill (chữ + QR) lên
  `<canvas>`, agent in lại y hệt ảnh đó qua `javax.print`
  (`DocFlavor.BYTE_ARRAY.PNG` + `MediaPrintableArea`, đi qua driver chuẩn OS,
  không gửi lệnh ESC/POS thô) — tránh mọi vấn đề bảng mã tiếng Việt trên máy
  in nhiệt vì chữ đã được trình duyệt rasterize sẵn. **KHÔNG dùng
  `java.awt.print.PrinterJob`** — đã thử và bỏ (driver Seagull xử lý API đó
  không đáng tin, xem `../docs/pos-in-hoa-don.md` mục 10 và
  `../docs/pos-in-nhan-san-pham.md` mục 6). Vì đi qua driver chuẩn nên KHÔNG
  cần đặt printer queue ở chế độ Raw/Generic — chỉ cần cấu hình đúng khổ
  giấy tuỳ chỉnh cho máy in đó trong driver, giống hướng dẫn thông thường
  của máy in nhiệt.
- `POST /print` với `{"printerName":"...","content":"text thuần"}` — chỉ
  dùng để test nhanh bằng `curl`, KHÔNG dùng cho bill thật (không kiểm soát
  được layout/font qua các máy in khác nhau).
- Thêm field tuỳ chọn `"printProfile":"label"` đi kèm `imageBase64` +
  BẮT BUỘC `"printableAreaWidthMm":<số>` (tuỳ chọn thêm
  `printableAreaXMm`/`printableAreaTopMm`, mặc định 0, CHỈ nhận số ≥0) —
  chuyển sang đường `PrinterService.printImageWithWidthMm()`: vùng in
  = ĐÚNG số FE truyền vào, KHÔNG tự đọc khổ giấy mặc định driver báo cáo
  (đã xác nhận `javax.print` đọc SAI khổ giấy Stock die-cut custom — xem
  `../docs/pos-in-nhan-san-pham.md` mục 6 để biết đầy đủ chẩn đoán root
  cause + cách sửa đúng ở driver Position Adjustment). Dùng cho in nhãn
  sản phẩm. Thiếu field `printProfile` = mặc định đường bill như cũ
  (`PrinterService.printImage()`, số đo hardcode riêng khổ hoá đơn 56mm).

## Đóng gói cho macOS (Apple Silicon) — KHÔNG cần cài Java trên máy khách

`jpackage` (có sẵn trong JDK 17+) đóng thành 1 file `.app` tự chứa sẵn Java
runtime rút gọn — máy khách chỉ cần kéo vào Applications, không cài Java.
PHẢI chạy `jpackage` TRÊN macOS arm64 (không build chéo từ Windows được) —
xem `.github/workflows/build-macos.yml` (chạy trên GitHub Actions macOS
runner arm64, không cần máy Mac vật lý):

```bash
# chạy trên macOS arm64 (CI hoặc máy Mac thật)
mvn -o package
jpackage --type app-image \
  --name FafoshopPrintAgent \
  --input target \
  --main-jar fafoshop-print-agent.jar \
  --main-class fafoshop.printagent.PrintAgentMain \
  --dest dist
```

Kết quả: `dist/FafoshopPrintAgent.app` — copy nguyên file này sang máy khách
(AirDrop/USB — tránh tải qua trình duyệt để không bị gắn cờ quarantine gây
cảnh báo Gatekeeper).

## Tự khởi động cùng lúc đăng nhập máy (macOS — LaunchAgent)

Sau khi đã copy `FafoshopPrintAgent.app` vào `/Applications`, chạy 1 lần:

```bash
bash scripts/install-macos-launchagent.sh
```

Script tự tạo `~/Library/LaunchAgents/vn.fafoshop.printagent.plist` trỏ tới
đúng đường dẫn `.app` vừa cài, `launchctl load` ngay để chạy thử không cần
khởi động lại máy.

## Windows (khi có khách hàng dùng Windows)

Code lõi (`javax.print`) đã cross-platform sẵn — chỉ cần thêm 1 bước đóng
gói/tự khởi động kiểu Windows lúc đó (jpackage `--type app-image` build trên
Windows runner + shortcut trong thư mục Startup, hoặc Windows Service) —
chưa làm vì khách hàng đầu tiên dùng macOS.
