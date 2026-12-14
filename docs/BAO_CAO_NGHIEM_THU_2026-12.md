# Báo cáo nghiệm thu T8 (2026-12-14)

## 1. Môi trường
- Windows 11, Node 24 (fetch/WebSocket toàn cục), JDK + Maven, trình duyệt Chromium qua `agent-browser` (cờ `--use-fake-device-for-media-stream --use-fake-ui-for-media-stream`).
- Nhánh `feat/t8-qa`; commit được kiểm thử: `b7f149a` (T1-T7 đã gộp) + `6ce3b58` (sửa lỗi CSS bên dưới). Cổng 18088, DB QA riêng `qa-data/qa.db` (đã xóa sau khi kiểm thử).
- Kịch bản E2E tự động (4 vai: Admin, Teacher, 2 Student, gọi REST + WebSocket thật) nằm ngoài repo; kết quả dưới đây là 41/41 bước PASS trên bản JAR đã sửa.

## 2. Lệnh kiểm tra
| Lệnh | Kết quả |
|---|---|
| `npx --prefix web tsc --noEmit -p web` | PASS (exit 0) |
| `npm --prefix web test` | PASS, 50/50 |
| `npm --prefix web run build` | PASS (exit 0) |
| `mvn -f backend/pom.xml verify` | PASS, 59 test, 0 lỗi (chạy lại sau bản sửa) |

## 3. E2E (REST + WebSocket) - 41 PASS / 0 FAIL
| Bước | Kết quả | Bằng chứng |
|---|---|---|
| Đăng ký tài khoản mới | PASS | 201, role STUDENT |
| Admin đăng nhập; cấp Teacher | PASS | `POST /api/admin/users/{id}/teacher` 200, đăng nhập lại role TEACHER |
| Teacher tạo lớp, có mã mời | PASS | id=1, mã 12 ký tự |
| 2 học viên xin vào bằng mã; Teacher thấy 2 yêu cầu; duyệt cả 2 | PASS | 200 |
| Bắt đầu buổi; 3 peer vào phòng | PASS | `joined` x3 |
| Presence có displayName; `controls` có 3 người kèm displayName | PASS | |
| Chat trực tiếp tới mọi người; lịch sử REST có displayName | PASS | |
| Khóa mic cả lớp; gói audio học viên bị chặn khi khóa | PASS | |
| Xin nói -> Teacher thấy -> duyệt -> audio S1 tới Teacher và S2 (653 byte, loại 2) | PASS | mỗi phía +5 gói |
| Audio chiều Teacher -> học viên | PASS | |
| Khóa mic cả lớp lần nữa thu hồi quyền đã cấp | PASS | `micAllowed=false` |
| Mời trình bày -> học viên bắt đầu -> khung hình tới người khác (loại 1, nguyên văn) | PASS | A+3, Teacher nhận |
| Đóng socket -> kết nối lại + join lại + chat-history còn tin cũ | PASS | |
| Bài tập: tạo, nộp, Teacher thấy bài, chấm 9/10, học viên thấy điểm + nhận xét | PASS | |
| Admin khóa học viên đang ở phòng -> socket đóng | PASS | 1008 `account-session-revoked` |
| Đăng nhập tài khoản bị khóa bị từ chối | PASS | 401 |
| Mở khóa; reset mật khẩu trả mật khẩu tạm 1 lần; đăng nhập bằng mật khẩu tạm; mật khẩu cũ bị từ chối | PASS | 200 / 401 |
| Teacher kết thúc buổi -> mọi socket còn lại nhận đóng 4000 `meeting-ended` | PASS | UI hiển thị thông báo kết thúc từ mã đóng này |
| Lịch sử buổi có buổi đã kết thúc (`endReason=OWNER`); chat còn sau khi kết thúc | PASS | |

## 4. Kiểm tra giao diện (trình duyệt)
| Mục | Kết quả | Ghi chú |
|---|---|---|
| Trang đăng nhập: console/lỗi trang | PASS | 0 lỗi |
| Trang danh sách lớp, trang lớp, phòng học (Student, có peer Teacher dạng script trong phòng) | PASS | chat Teacher hiển thị, 2 người trong phòng |
| F5 trong phòng học | PASS | quay lại đúng `#/classes/1/meeting` và vào lại phòng |
| Phòng học ở 390 px | PASS | `scrollWidth=390`, không tràn ngang |
| Trang Admin (lớp + tài khoản) | PASS | 0 lỗi console |
| Tab-order form đăng nhập | PASS | logo -> Đăng nhập -> Tạo tài khoản -> tên đăng nhập -> mật khẩu; viền focus mặc định; mọi input có label |
| Rớt mạng qua DevTools trong UI | NOT VERIFIED trên UI | đã kiểm bằng socket script (kết nối lại + join lại PASS); logic tự kết nối lại trong UI chưa tự động hóa |
| Micro thật / chia sẻ tab trong UI, ô chẩn đoán audio | NOT VERIFIED | chỉ kiểm bằng gói nhị phân qua script; không bật mic/screen trong trình duyệt |
| Đi hết luồng Student chỉ bằng bàn phím | NOT VERIFIED | chỉ kiểm Tab-order trang đăng nhập |
| Lighthouse Accessibility >= 90 | NOT VERIFIED | Lighthouse chưa cài, không tải được |

Ảnh chụp: `docs/images/qa/login-1440.png`, `classes-1440.png`, `class-1440.png`, `classroom-1440.png`, `classroom-390.png`, `admin-1440.png`.

## 5. Lỗi tìm thấy
| # | Mức | Mô tả | Xử lý |
|---|---|---|---|
| 1 | Cao | `SecurityConfig` không cho phép `/styles/**`: `styles.css` `@import` `styles/*.css` nhận 401, toàn bộ giao diện hiện không CSS (JAR đóng gói). | Đã sửa, commit `6ce3b58` (`fix:`); xác nhận bằng ảnh chụp, `mvn verify` 59/59, E2E 41/41. Nên thêm test chặn tái diễn. |
| 2 | Thấp (tài liệu) | `docs/GIAO_THUC.md` ghi `POST /api/auth/login` trả `{session:{token,user}}`, thực tế trả `{token,user,ok}`; `meeting/start` chỉ trả `{ok:true}` (meetingId lấy từ `GET /api/rooms/{id}`). | Chưa sửa; đề xuất cập nhật tài liệu. |
| 3 | Thông tin | Đăng ký giới hạn tần suất (429) sau vài lần liên tiếp từ một IP: đúng thiết kế. | - |

## 6. Việc đề xuất tiếp theo
1. Thêm test tích hợp: các tệp `/styles/*.css` (và mọi tệp tĩnh trong `web/dist`) phải trả 200 không cần đăng nhập.
2. Đồng bộ `docs/GIAO_THUC.md` với phản hồi thực của `login` và `meeting/start`.
3. Chạy tay (hoặc tự động hóa) các mục NOT VERIFIED: mic/screen thật trong Chrome, rớt mạng trong UI, luồng chỉ bàn phím, Lighthouse.
