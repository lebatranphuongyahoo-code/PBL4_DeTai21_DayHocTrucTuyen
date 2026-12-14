# TODO sau nghiệm thu PBL4

Cập nhật 12/2026 sau đợt hoàn thiện T1-T7. Mục đã xong ghi kèm commit; mục chưa xong giữ lại cho nhóm nghiệm thu (chủ yếu cần máy, mạng và thiết bị thật).

## P1 — chốt trước khi nghiệm thu cuối

- [x] **Chốt nghiệp vụ mở lớp:** regular create chỉ cho Teacher; Admin tạo qua endpoint riêng và gán Teacher làm owner; Student bị 403.
- [x] **Xác minh Admin trên đúng branch:** bản thay đổi nằm trên `codex/trung-tuong-2026-11-22`; ghi SHA của commit được publish vào biên bản test.
- [x] **Đo tải relay:** relay dùng khóa theo phòng, có giới hạn `app.media.max-connections`/`app.media.max-per-room` và test tải opt-in; kết quả 1x10, 4x10, 3x40 (p50/p95/p99, drop, maxQueue, CPU/RAM) trong [do-dac/TAI_RELAY_2026-12.md](do-dac/TAI_RELAY_2026-12.md). Commit `61f975e`, `0883357`, `46bb7b5`, `74615ca`. Lưu ý: đo trên một máy qua loopback, chưa phản ánh mạng thật.
- [ ] **Nghiệm thu hai máy thật qua HTTPS:** login/role, duyệt lớp, restart, reconnect; không dùng HTTP qua Internet.
- [ ] **Nghiệm thu mic/loa và screen thật:** 2 chiều, hai người nói, mic tắt, tai nghe/echo; share window/tab, late join, stop, track ended. Ghi giới hạn thiết bị/browser; không dùng fake audio/canvas làm bằng chứng chất lượng media.

## P2 — bảo mật, kiểm thử và UX

- [ ] **Hỏi giảng viên về lịch sử kết nối:** UI hiện tên và timestamp vào/rời cho owner; xác nhận đây là lịch sử debug được phép giữ, tránh bị hiểu là điểm danh.
- [x] **Mở rộng kiểm thử Admin API:** `AdminApiTest` gửi HTTP từ Teacher và mong đợi 403 cho các route Admin.
- [x] **Tách trạng thái Admin loading/error/empty:** API lỗi/tải không còn hiển thị danh sách rỗng giả.
- [x] **Hiện loading bài tập:** Activities báo trạng thái bận và đặt `aria-busy`.
- [x] **Rate limiting:** đăng nhập giới hạn theo tài khoản (10/phút) và theo IP (30/phút), đăng ký theo IP (5/10 phút); `X-Forwarded-For` chỉ tin khi `app.trust-proxy=true`. Commit `087768c`. Vẫn là bộ nhớ của một tiến trình (khởi động lại thì đặt lại).
- [x] **Thu hẹp `app.allowed-origins`:** wildcard `*.trycloudflare.com` đã bỏ khỏi mặc định, mặc định chỉ loopback; khi triển khai đặt `PBL4_ALLOWED_ORIGINS` đúng origin (xem [HUONG_DAN_CHAY.md](HUONG_DAN_CHAY.md)). Commit `61f975e`.
- [x] **Sửa hướng dẫn/pipeline:** `scripts/build-web.ps1` đã chạy `npm test` (commit `4517a42`); các hướng dẫn demo lỗi thời được gộp vào [HUONG_DAN_CHAY.md](HUONG_DAN_CHAY.md) và [KIEM_THU.md](KIEM_THU.md), bản cũ vào `docs/archive/` (commit `bb0b46e`).
- [ ] **Chạy kiểm tra backup/restore trên DB copy:** xác nhận file DB chứa lớp/tài khoản mong muốn (nhớ sao chép cả `.db`, `-wal`, `-shm`, xem [CSDL.md](CSDL.md)); không thử migration trên DB duy nhất.

## P3 — hoàn thiện sau khi chức năng đã chốt

- [ ] Kiểm tra keyboard-only, focus vào/ra dialog, screen reader, phóng đại 200%, tab semantics trong phòng học và contrast incomplete trên icon mũi tên.
- [ ] Thêm UI test cho loading/error và mobile flow ở lớp/phòng/Admin, không chỉ login/Admin list.
- [x] **`/api/health`:** không còn trả `phase: foundation`; trả `{ok, service, version}`. Commit `087768c`.
- [ ] Cân nhắc admin audit trail chỉ nếu yêu cầu nghiệp vụ đòi ai archive/transfer/assign owner và khi nào.

## Checklist chạy lại sau khi nhóm xử lý

- [x] `npm --prefix web test` (50 test pass)
- [x] `npm --prefix web run build`
- [x] `mvn -f backend/pom.xml verify` (59 test pass)
- [x] API-negative tests Admin/Teacher/Student
- [x] Chromium desktop + mobile visual check; Admin loading/error states có test tự động. Keyboard/screen-reader audit vẫn mở.
- [ ] WebSocket text, mic thật, screen thật, disconnect/reconnect trên thiết bị thật
- [ ] Hai máy HTTPS và tải theo mục tiêu đã thống nhất
- [ ] Chụp/export logs, commit SHA, môi trường, kịch bản và kết quả; không ghi thông tin đăng nhập thật vào báo cáo

Báo cáo nghiệm thu đợt 12/2026: [BAO_CAO_NGHIEM_THU_2026-12.md](BAO_CAO_NGHIEM_THU_2026-12.md).
