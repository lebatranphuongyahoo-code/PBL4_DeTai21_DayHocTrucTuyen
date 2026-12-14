# PBL4 · Đề tài 21 — Dạy học trực tuyến

Nhóm 4 · Hệ điều hành & Mạng máy tính · Đại học Bách khoa Đà Nẵng.

Ứng dụng web dạy học trực tuyến: tài khoản và phân quyền, lớp học có mã mời, buổi học với chat, âm thanh thời gian thực và chia sẻ màn hình qua **server chuyển tiếp (relay) WebSocket**, quản trị hệ thống. Frontend React 19 + TypeScript + Vite; backend Java 21, Spring Boot 3.5 (Tomcat nhúng), SQLite. Phần đa luồng/đồng bộ của relay (khóa theo phòng, hàng đợi gửi theo từng người nhận, một connection SQLite `synchronized`) được mô tả trong [docs/KIEN_TRUC.md](docs/KIEN_TRUC.md).

![Trang đăng nhập](docs/images/qa/login-1440.png)

## Tính năng

- **Tài khoản:** đăng ký (luôn là học viên), đăng nhập, đổi mật khẩu, giới hạn đăng nhập theo tài khoản và theo IP. `TEACHER` do Admin cấp; `ADMIN` cấp bằng lệnh cục bộ `--grant-admin`.
- **Lớp học:** Teacher tạo lớp và mã mời; học viên nhập mã, chủ lớp duyệt hoặc thêm trực tiếp; bài tập chữ, nộp bài, chấm điểm 0-10.
- **Buổi học:** bắt đầu/kết thúc buổi, chat theo từng buổi, lịch sử các buổi; tự đóng khi chủ lớp vắng 10 phút.
- **Media thời gian thực:** âm thanh PCM 16-bit mono 16 kHz và ảnh JPEG màn hình qua WebSocket `/ws/classroom`; chủ lớp duyệt quyền nói/trình bày; giới hạn mặc định 128 kết nối và 40 người mỗi phòng (cấu hình được); số liệu tại `GET /api/admin/media/stats`.
- **Phòng học:** tên hiển thị, chỉ báo đang nói, huy hiệu tin chưa đọc, thanh trạng thái kết nối, thước đo mic; buổi học chạy nền khi mở lớp khác (thanh buổi học ở đáy màn hình để quay lại hoặc rời).
- **Quản trị:** quản lý lớp (lưu trữ, khôi phục, đổi chủ lớp, chuyển thành viên) và tài khoản (lọc, khóa/mở khóa, đặt mật khẩu tạm, cấp/thu hồi Teacher).
- **Nền tảng:** JSON lỗi thống nhất, `GET /api/health`, header bảo mật (CSP, Referrer-Policy, Permissions-Policy), SQLite WAL, migration 1-8, định tuyến băm `#/classes`, `#/classes/:id`, `#/classes/:id/meeting`, `#/admin`.

## Bắt đầu nhanh

Yêu cầu Java 21, Maven và Node.js tương thích Vite 7. Từ thư mục gốc:

```powershell
npm --prefix web ci
npm --prefix web test
npm --prefix web run build
mvn -f backend/pom.xml verify
java -jar .\backend\target\classroom-web-server-0.1.0.jar
```

Mở http://127.0.0.1:8081, đăng ký tài khoản, rồi cấp quyền (chạy lại JAR kèm `--grant-admin=<user>` hoặc `--grant-teacher=<user>`). Dùng DB riêng khi thử bằng biến `PBL4_WEB_DB`. Chi tiết, biến môi trường, HTTPS trong LAN và Cloudflare Tunnel: [docs/HUONG_DAN_CHAY.md](docs/HUONG_DAN_CHAY.md). Script `./scripts/build-web.ps1` chạy test, build frontend và `mvn verify`.

Kết quả kiểm tra hiện tại: backend 59 test, frontend 50 test, đều đạt.

## Tài liệu

| Tài liệu | Nội dung |
|---|---|
| [docs/KIEN_TRUC.md](docs/KIEN_TRUC.md) | Sơ đồ thành phần, luồng đăng nhập/vé/WebSocket, mô hình luồng và đồng bộ |
| [docs/GIAO_THUC.md](docs/GIAO_THUC.md) | Bảng REST, thông điệp WebSocket, bố cục gói binary, giới hạn |
| [docs/CSDL.md](docs/CSDL.md) | Sơ đồ ER, migration 1-8, sao lưu SQLite WAL |
| [docs/HUONG_DAN_CHAY.md](docs/HUONG_DAN_CHAY.md) | Build, chạy, cấu hình, LAN HTTPS, Cloudflare |
| [docs/KIEM_THU.md](docs/KIEM_THU.md) | Kiểm thử tự động, kịch bản A-Z, test hai mạng, checklist nghiệm thu |
| [docs/do-dac/TAI_RELAY_2026-12.md](docs/do-dac/TAI_RELAY_2026-12.md) | Số đo tải relay |
| [docs/KICH_BAN_DEMO.md](docs/KICH_BAN_DEMO.md) | Kịch bản demo 5 phút |
| [docs/TODO_SAU_NGHIEM_THU.md](docs/TODO_SAU_NGHIEM_THU.md) | Việc còn lại |
| [docs/archive/](docs/archive/README.md) | Tài liệu lịch sử (gồm bản desktop cũ), không dùng để chạy hệ thống hiện tại |

## Cấu trúc thư mục

| Đường dẫn | Nội dung |
|---|---|
| `web/src/` | Giao diện React và media trong trình duyệt |
| `web/public/` | CSS, audio capture worklet và tài nguyên tĩnh |
| `web/test/` | Kiểm thử frontend |
| `backend/src/main/` | API, xác thực, nghiệp vụ lớp/buổi, SQLite và WebSocket relay |
| `backend/src/test/` | Kiểm thử backend và relay WebSocket thật |
| `scripts/build-web.ps1` | Test và build frontend, kiểm thử backend |
| `pom.xml` | Maven tổng hợp, chỉ build module `backend` |
| `data/` | Database cục bộ (không đưa lên Git) |

## Giới hạn đã biết

Relay chạy trên WebSocket/TCP nên âm thanh và ảnh chịu head-of-line blocking; không phải WebRTC. Số đo tải hiện có đo trên một máy qua loopback. Chưa nghiệm thu hai máy thật/hai mạng, xem [docs/TODO_SAU_NGHIEM_THU.md](docs/TODO_SAU_NGHIEM_THU.md).

Buổi học chạy nền chỉ sống trong tab hiện tại: tải lại trang (F5) khi đang ở lớp khác sẽ đóng kết nối buổi học; vào lại từ trang lớp đó. Mỗi lúc chỉ tham gia được một buổi học.
