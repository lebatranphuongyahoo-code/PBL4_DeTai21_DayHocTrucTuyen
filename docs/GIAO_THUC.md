# Giao thức — REST và WebSocket

Mọi nội dung dưới đây đối chiếu với mã trong `backend/src/main/java/com/pbl4/web/` (controller, `MediaWebSocketHandler`). Đổi giao thức chỉ được **mở rộng tương thích**: thêm trường mới, không đổi/xóa trường cũ, không đổi bố cục gói binary. Giao thức desktop cũ (TCP/UDP) đã gỡ, chỉ còn trong [archive](archive/README.md).

## 1. Quy ước REST

- Gốc `/api`, JSON UTF-8. Request body có trường lạ bị từ chối (`fail-on-unknown-properties=true`).
- Xác thực: header `Authorization: Bearer <token>` (token từ `POST /api/auth/login`, hiệu lực 8 giờ). Cookie không phải thông tin xác thực.
- Thành công: `{"ok":true, ...}`. Lỗi: `{"ok":false,"message":"..."}`; lỗi kiểm tra form có thêm `"errors":{"trường":"thông báo"}`.
- Mã lỗi dùng trong mã nguồn:

| Mã | Ý nghĩa |
|---|---|
| 400 | Dữ liệu không hợp lệ (form sai, JSON hỏng, tham số sai kiểu, lớp đã lưu trữ) |
| 401 | Chưa đăng nhập/token hết hạn, hoặc sai tên/mật khẩu |
| 403 | Không đủ quyền (sai vai trò hoặc không phải owner/member) |
| 404 | Không tìm thấy lớp/tài khoản |
| 409 | Xung đột trạng thái (ví dụ khóa/đặt lại mật khẩu Admin, buổi học đã kết thúc) |
| 429 | Vượt giới hạn tần suất đăng nhập/đăng ký, hoặc quá nhiều vé WebSocket chờ |
| 503 | Lỗi cơ sở dữ liệu tạm thời: "Hệ thống đang bận, hãy thử lại." |

- Giới hạn tần suất (trong bộ nhớ): đăng nhập 10 lần/phút theo tài khoản và 30 lần/phút theo IP; đăng ký 5 lần/10 phút theo IP. IP lấy từ `X-Forwarded-For` chỉ khi `app.trust-proxy=true`.
- Quy tắc tài khoản: tên 3-32 ký tự, bắt đầu bằng chữ, chỉ chữ không dấu/số/`_`; họ tên 2-80 ký tự; mật khẩu 8 ký tự trở lên, tối đa 72 byte UTF-8, có chữ hoa, chữ thường, số và ký tự đặc biệt.

## 2. Bảng endpoint REST

Cột "Quyền": **Công khai** = không cần token; **Đăng nhập** = mọi tài khoản hợp lệ; **Owner** = chủ lớp (lớp phải `ACTIVE`); **Member** = owner hoặc thành viên của lớp `ACTIVE` (Admin không tính); **Admin** = vai trò `ADMIN`.

### Xác thực và hệ thống

| Phương thức, đường dẫn | Quyền | Body / kết quả |
|---|---|---|
| `GET /api/health` | Công khai | `{ok, service, version}` |
| `POST /api/auth/register` | Công khai | `{username, displayName, password}` -> 201 `{user}`; luôn tạo `STUDENT` |
| `POST /api/auth/login` | Công khai | `{username, password}` -> `{ok, token, user}`, đặt cookie `pbl4_restore` (HttpOnly, SameSite=Strict, path `/api/auth`) |
| `GET /api/auth/session` | Công khai | Dùng cookie `pbl4_restore` để lấy lại bearer; 401 nếu không có |
| `POST /api/auth/logout` | Đăng nhập | Thu hồi phiên, xóa cookie |
| `POST /api/auth/password` | Đăng nhập | `{currentPassword, newPassword}`; ngắt WebSocket của tài khoản |
| `GET /api/me` | Đăng nhập | `{ok, user}` |
| `POST /api/media/ticket` | Đăng nhập | `{ok, ticket}` dùng cho WebSocket (30 giây, 1 lần) |
| `GET /api/rooms` | Đăng nhập | Danh sách lớp của tôi |

### Lớp học (`/api/rooms`)

| Phương thức, đường dẫn | Quyền | Mô tả |
|---|---|---|
| `POST /api/rooms` | Teacher | `{name}` tạo lớp (owner là người tạo; 409 nếu trùng tên lớp `ACTIVE`) |
| `GET /api/rooms/{id}` | Member | Chi tiết lớp, trạng thái buổi học |
| `GET /api/rooms/{id}/meetings?before=` | Member | Lịch sử các buổi học |
| `GET /api/rooms/{id}/messages?meeting=&before=` | Member | Tin nhắn của một buổi |
| `POST /api/rooms/{id}/members` | Owner | `{username}` thêm trực tiếp thành viên |
| `DELETE /api/rooms/{id}/members/{account}` | Owner | Xóa thành viên, ngắt WebSocket của họ |
| `POST /api/rooms/{id}/leave` | Member | Rời lớp, ngắt WebSocket |
| `POST /api/rooms/{id}/meeting/start` | Owner | Bắt đầu buổi học; trả `{ok:true}`, lấy `meetingId` qua `GET /api/rooms/{id}` |
| `POST /api/rooms/{id}/meeting/end` | Owner | Kết thúc buổi học, đóng mọi WebSocket của phòng |
| `POST /api/rooms/{id}/archive` | Owner hoặc Admin | Lưu trữ lớp, đóng buổi học |
| `POST /api/rooms/join-requests` | Đăng nhập | `{code}` xin vào lớp bằng mã mời |
| `GET /api/rooms/join-requests` | Đăng nhập | Trạng thái các yêu cầu của tôi |
| `GET /api/rooms/{id}/requests` | Owner | Yêu cầu tham gia đang chờ |
| `POST /api/rooms/{id}/requests/{account}` | Owner | `{approve}` duyệt hoặc từ chối |
| `GET /api/rooms/{id}/activities` | Member | Danh sách bài tập |
| `POST /api/rooms/{id}/activities` | Owner | `{title, prompt, dueAt?}` tạo bài tập chữ (tùy chọn hạn nộp `dueAt`) |
| `POST /api/rooms/{id}/activities/{activity}/submissions` | Member | `{answer}` nộp/nộp lại trước hạn (409 nếu quá hạn; bản cũ lưu vào lịch sử) |
| `GET /api/rooms/{id}/activities/{activity}/submissions` | Owner | Các bài đã nộp kèm lịch sử nộp và lịch sử chấm |
| `POST /api/rooms/{id}/activities/{activity}/submissions/{account}/review` | Owner | `{score, feedback}` chấm 0-10 (lưu lịch sử các lần chấm trước nếu sửa) |

### Quản trị (`/api/admin`, mọi endpoint yêu cầu Admin; sai vai trò trả 403)

| Phương thức, đường dẫn | Mô tả |
|---|---|
| `GET /api/admin/rooms` | Mọi lớp |
| `POST /api/admin/rooms` | `{name, teacherUsername}` tạo lớp cho một Teacher đang hoạt động (409 nếu trùng tên lớp `ACTIVE`) |
| `GET /api/admin/rooms/{id}` | Chi tiết lớp và thành viên |
| `POST /api/admin/rooms/{id}/archive` | Lưu trữ lớp, đóng buổi học |
| `POST /api/admin/rooms/{id}/restore` | Khôi phục lớp (tùy chọn `{name}` để đổi tên khi khôi phục; 409 nếu trùng tên lớp `ACTIVE`) |
| `POST /api/admin/rooms/{id}/owner` | `{username}` đổi chủ lớp (phải là Teacher); đóng buổi học đang mở |
| `POST /api/admin/rooms/{source}/members/{account}/transfer` | `{targetRoomId}` chuyển thành viên sang lớp khác |
| `GET /api/admin/users?status=` | Danh sách tài khoản; `status` là `ALL` (mặc định), `ACTIVE` hoặc `DISABLED`, khác thì 400 |
| `POST /api/admin/users/{account}/disable` | Khóa tài khoản, thu hồi phiên, ngắt WebSocket |
| `POST /api/admin/users/{account}/enable` | Mở khóa |
| `POST /api/admin/users/{account}/reset-password` | Đặt mật khẩu tạm ngẫu nhiên, trả `{temporaryPassword}` **một lần duy nhất**, thu hồi mọi phiên |
| `POST /api/admin/users/{account}/teacher` | Cấp Teacher cho học viên đang hoạt động (409 nếu không hợp lệ) |
| `DELETE /api/admin/users/{account}/teacher` | Thu hồi Teacher chưa đứng tên lớp nào (409 kèm danh sách lớp nếu còn làm chủ, kể cả lớp đã lưu trữ) |
| `GET /api/admin/media/stats` | `{ok, stats:{connections, rooms, audioRelayed, audioDropped, screenRelayed, screenDropped, maxQueueLength, maxConnections, maxPerRoom}}` |

Khóa/mở khóa/đặt lại mật khẩu không áp dụng cho chính mình hoặc tài khoản `ADMIN` khác (409).

### Header bảo mật

Mọi phản hồi mang `Content-Security-Policy`, `Referrer-Policy: same-origin`, `Permissions-Policy: microphone=(self), display-capture=(self)`.

## 3. WebSocket `/ws/classroom`

Kết nối: `ws(s)://<host>/ws/classroom?ticket=<ticket>`. Vé lấy từ `POST /api/media/ticket`; vé hết hạn sau 30 giây, chỉ dùng được một lần. Vé sai/hết hạn: server đóng `POLICY_VIOLATION`. Header `Origin` phải khớp `app.allowed-origins`.

Giới hạn: text tối đa 4096 byte; binary tối đa 256 001 byte (1 byte loại + 256 000 byte ảnh); chat tối đa 500 ký tự, cách nhau tối thiểu 200 ms; tối đa `app.media.max-connections` (128) kết nối và `app.media.max-per-room` (40) người mỗi phòng (chủ lớp được miễn giới hạn phòng).

### 3.1 Text, client gửi lên server

| `type` | Trường | Ai gửi được | Tác dụng |
|---|---|---|---|
| `join` | `roomId`, `meetingId` (tùy chọn) | Member | Vào phòng; `meetingId` khác buổi hiện tại thì lỗi 409 và đóng kết nối |
| `leave` | | Member | Rời phòng |
| `ping` | | Member | Giữ kết nối; nếu là chủ lớp thì làm mới heartbeat 10 phút |
| `chat` | `text` | Member | Gửi tin; bị bỏ qua nếu rỗng, quá 500 ký tự hoặc gửi quá nhanh |
| `screen-request` | | Member (không phải owner) | Xin quyền trình bày |
| `screen-cancel` | | Member | Hủy yêu cầu trình bày |
| `screen-start` | | Owner, hoặc người đang là presenter | Bắt đầu trình bày (owner tự thành presenter) |
| `screen-stop` | | Presenter | Dừng trình bày |
| `mic-request` | | Member | Xin quyền nói (khi mic bị khóa/chặn) |
| `screen-review` | `peerId`, `approve` | Owner | Duyệt/từ chối yêu cầu trình bày |
| `screen-grant` | `peerId` | Owner | Mời một người trình bày |
| `screen-revoke` | | Owner | Thu hồi presenter hiện tại |
| `mic-lock` | `locked` | Owner | Khóa/mở mic cả lớp (xóa cấp quyền và yêu cầu cũ) |
| `mic-review` | `peerId`, `approve` | Owner | Duyệt/từ chối yêu cầu nói |
| `mic-block` | `peerId`, `blocked` | Owner | Chặn/bỏ chặn mic của một tài khoản (lưu theo buổi học) |

Lệnh quản lý quyền gửi bởi người không phải owner nhận `{"type":"error","message":"Chỉ người dạy được quản lý quyền media."}`. Lệnh sai định dạng nhận `{"type":"error","message":"Dữ liệu không hợp lệ."}`. Text quá 4096 byte làm server đóng kết nối.

### 3.2 Text, server gửi xuống client

| `type` | Trường | Khi nào |
|---|---|---|
| `ready` | | Ngay sau khi vé được chấp nhận |
| `joined` | `roomId`, `meetingId` | Sau `join` thành công |
| `chat-history` | `meetingId`, `messages[]` (`id`, `username`, `displayName`, `text`, `sentAt`, `meetingId`) | Sau `joined` |
| `presence` | `username`, `displayName`, `state` (`joined`/`left`) | Có người vào/ra phòng |
| `chat` | `id`, `username`, `displayName`, `text`, `sentAt`, `meetingId` | Có tin nhắn mới (gửi cả cho người gửi) |
| `controls` | `peerId` (của người nhận), `presenter`, `microphonesLocked`, `participants[]` (`peerId`, `sourceId`, `username`, `displayName`, `owner`, `micAllowed`, `screenRequested`, `micRequested`, `micBlocked`) | Mọi thay đổi quyền/danh sách |
| `screen-stop` | | Người trình bày bị đổi hoặc dừng; client xóa khung hình |
| `notice` | `message` | Thông báo riêng (ví dụ được mời trình bày) |
| `pong` | | Trả lời `ping` |
| `error` | `message`, `code` (tùy chọn, ví dụ `room-full`) | Lỗi lệnh |

`participants[].sourceId` là số 64-bit dạng chuỗi, trùng với 8 byte `sourceId` trong gói AUDIO nhận về (xem dưới) để client biết ai đang nói.

### 3.3 Mã đóng kết nối

| Mã, lý do | Ý nghĩa |
|---|---|
| 1008 (policy violation) | Vé không hợp lệ |
| 1008 `membership-changed`, `session-revoked`, `account-session-revoked`, `session-or-membership-revoked` | Quyền bị thu hồi |
| 1011 `send-failed`, `transport-error` | Lỗi gửi/truyền |
| 1013 `server-full`, `room-full` | Đạt giới hạn kết nối/phòng |
| 1013 `slow-recipient` | Người nhận không theo kịp (hàng đợi đầy hoặc quá 2 MiB) |
| 4000 `meeting-ended` | Buổi học đã kết thúc |

### 3.4 Binary: byte 0 là loại gói

Server chỉ nhận binary sau khi peer đã `join` một phòng; gói không hợp lệ bị bỏ lặng lẽ.

**SCREEN (loại `1`)**

```text
Client -> Server:  [0]      = 0x01
                   [1..N]   = ảnh JPEG, 1 <= N <= 256 000 byte
Server -> Client:  nguyên văn gói nhận được (cùng bố cục), gửi cho mọi peer khác trong phòng
```

Điều kiện server nhận: người gửi đang là presenter; cách nhau tối thiểu 90 ms giữa hai khung của cùng một người (khoảng 11 khung/giây); kích thước vượt 256 000 byte bị bỏ.

**AUDIO (loại `2`)**

```text
Client -> Server (645 byte):
  [0]       = 0x02
  [1..4]    = số thứ tự gói, uint32 big-endian
  [5..644]  = 320 mẫu PCM 16-bit little-endian, mono, 16 kHz (20 ms) = 640 byte

Server -> Client (653 byte):
  [0]       = 0x02
  [1..8]    = sourceId của người gửi, uint64 big-endian (do server gán)
  [9..652]  = nguyên phần sau byte loại của gói gửi lên (4 byte số thứ tự + 640 byte PCM)
```

Điều kiện server nhận: phần sau byte loại phải dài đúng 644 byte; người gửi được phép nói (owner luôn được; member không bị chặn và, nếu mic bị khóa, đã được cấp quyền); tối đa 65 gói mỗi giây cho mỗi người. Server không gửi lại gói cho chính người gửi.

### 3.5 Hàng đợi và mất gói

Ảnh và âm thanh là best-effort: nếu hàng đợi gửi của người nhận có từ 48 phần tử hoặc từ 1 MiB đang chờ thì gói bị bỏ (đếm vào `audioDropped`/`screenDropped` của `GET /api/admin/media/stats`). Tin text không bị bỏ; người nhận chậm quá giới hạn bị đóng với mã 1013 `slow-recipient`.
