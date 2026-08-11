# Chỉ Dẫn Cho Claude Code

Local print agent chạy trên máy POS (Java thuần, KHÔNG dependency ngoài) —
nhận lệnh in từ frontend `fafoshop` qua HTTP nội bộ (`127.0.0.1:9199`), in
thẳng bằng `javax.print`, không qua popup trình duyệt, không phụ thuộc phần
mềm in ấn thứ 3 (kiểu QZ Tray — người dùng chủ động chọn KHÔNG dùng).

Đây là project ĐỘC LẬP thứ 3 trong workspace `fafoshop-workspace` (ngang
hàng `fafoshop`/`fafoshop-api`, xem `../CLAUDE.md`) — repo git riêng, JDK
riêng (17+, KHÔNG bị ràng buộc JDK 8 của `fafoshop-api`).

**Đọc trước khi sửa gì**: `../docs/pos-in-hoa-don.md` (thiết kế đầy đủ toàn
bộ tính năng in hóa đơn POS, không chỉ riêng agent này) + `README.md` (lệnh
build/chạy/đóng gói cụ thể của project này).

## Luật Không Được Phá Vỡ

- **[ƯU TIÊN CAO NHẤT] Bảo mật.** Agent bind CHỈ `127.0.0.1` (tuyệt đối
  không đổi thành `0.0.0.0` hay địa chỉ mạng ngoài — sẽ cho phép máy khác
  trong mạng LAN gửi lệnh in vào máy POS). CORS chỉ allow-list origin đã cấu hình
  cụ thể trong `agent.properties`/mặc định trong code — KHÔNG bao giờ dùng
  `Access-Control-Allow-Origin: *`. Phát hiện lỗ hổng bảo mật ở bất kỳ đâu
  (kể cả code cũ ngoài phạm vi đang sửa) phải báo ngay cho người dùng.
- **KHÔNG thêm dependency Maven** (kể cả thư viện JSON, logging...) trừ khi
  người dùng yêu cầu rõ ràng — xem lý do trong `pom.xml`. Đây là quyết định
  có chủ đích để agent nhỏ gọn, dễ đóng gói bằng `jpackage`/`jlink`.
- **KHÔNG thêm phần mềm in ấn thứ 3** (QZ Tray hay tương đương) — đây chính
  là lý do project này tồn tại, người dùng đã từ chối hướng đó.
- Toàn bộ nội dung mới (comment, Javadoc, message lỗi, tài liệu) dùng tiếng
  Việt — tên class/package/method vẫn theo quy ước Java bình thường (tiếng
  Anh).
- Không phát minh thêm nghiệp vụ ngoài phạm vi `docs/pos-in-hoa-don.md` (vd
  hàng đợi in, retry tự động, quản lý nhiều máy in đồng thời...) khi chưa có
  yêu cầu cụ thể.

## Kiến Trúc (tóm tắt — chi tiết xem `docs/pos-in-hoa-don.md`)

```
PrintAgentMain      — entry point, dựng HttpServer (com.sun.net.httpserver),
                       đăng ký /health, /printers, /print, đọc AgentConfig.
CorsSupport         — áp header CORS + xử lý preflight OPTIONS.
PrinterService      — liệt kê máy in (javax.print) + 2 đường in: print()
                       (javax.print, text thuần, dùng test/debug) và
                       printImage() (java.awt.print.PrinterJob, ẢNH PNG —
                       đường chính dùng in bill thật, xem README.md).
Json                — JSON tối giản tự viết (KHÔNG phải parser tổng quát).
```

## Verify

```bash
mvn -o compile     # nhanh, không cần dependency mới (project không có dependency)
mvn -o package     # đóng gói jar đầy đủ (target/fafoshop-print-agent.jar)
java -jar target/fafoshop-print-agent.jar   # chạy thử, xem README.md để test bằng curl
```

Máy dev hiện tại có sẵn JDK 17/21 (`C:\Program Files\Java\jdk-17`,
`jdk-21.0.10`) — dùng bản nào cũng được miễn ≥17, KHÔNG cần đúng JDK 8 như
`fafoshop-api`.
