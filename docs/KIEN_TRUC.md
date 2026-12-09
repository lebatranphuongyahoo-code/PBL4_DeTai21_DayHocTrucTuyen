# Kiến trúc — PBL4 Đề tài 21

Hệ thống dạy học trực tuyến dạng web: React/TypeScript ở trình duyệt, Spring Boot (Tomcat nhúng) ở máy chủ, SQLite lưu dữ liệu, WebSocket (qua TCP) chuyển tiếp chat, âm thanh và ảnh màn hình theo phòng. Tài liệu này mô tả đúng mã hiện tại; giao thức chi tiết ở [GIAO_THUC.md](GIAO_THUC.md), lược đồ CSDL ở [CSDL.md](CSDL.md).

## 1. Thành phần

```mermaid
flowchart LR
  subgraph Browser["Trình duyệt (React 19 + TS + Vite)"]
    UI["Giao diện: lớp, quản trị, phòng học"]
    API["api.ts: fetch + Bearer, timeout 15 s"]
    MS["useMediaSocket: WebSocket"]
    MIC["AudioWorklet audio-capture.js"]
    SCR["getDisplayMedia -> JPEG"]
  end
  subgraph Server["Spring Boot 3.5 (Tomcat nhúng, cổng 8081)"]
    SEC["SecurityConfig: BearerTokenFilter, CSP, header bảo mật"]
    REST["ApiController / ClassroomController / AdminController / MediaStatsController"]
    SVC["AuthService, ClassroomService, MeetingService, ActivityService, AdminService"]
    WS["MediaWebSocketHandler /ws/classroom"]
    TK["MediaTicketService (vé 30 s, dùng 1 lần)"]
    DB["Database: 1 connection SQLite, synchronized"]
  end
  FILE[("SQLite .db + -wal/-shm")]
  UI --> API --> SEC --> REST --> SVC --> DB --> FILE
  REST --> TK
  MS -- "ticket" --> WS
  MIC --> MS
  SCR --> MS
  WS --> SVC
  WS --> TK
```

Mã nguồn: backend `backend/src/main/java/com/pbl4/web/`, frontend `web/src/` (CSS `web/public/styles.css` và `web/public/styles/*.css`). JAR chứa sẵn giao diện đã build, không cần web server riêng.

## 2. Vai trò và quyền

- Tài khoản đăng ký công khai luôn là `STUDENT`. `TEACHER` cấp bằng Admin (`POST /api/admin/users/{account}/teacher`) hoặc lệnh cục bộ `--grant-teacher=<user>`; `ADMIN` chỉ cấp bằng lệnh cục bộ `--grant-admin=<user>` (`OperatorCommand`).
- Chỉ `TEACHER` tạo được lớp (`ClassroomService.create`); Admin tạo lớp cho một Teacher qua `POST /api/admin/rooms`.
- Trong lớp: **chủ lớp (owner)** điều hành, **thành viên** tham gia. `ClassroomAccess.requireAccess` chỉ cho owner hoặc member của lớp đang `ACTIVE`; Admin cố ý không nằm trong nhóm này nên không vào buổi học.
- Mọi kiểm tra quyền thực hiện ở server (service/handler); giao diện chỉ ẩn nút.

## 3. Luồng đăng nhập, vé và WebSocket

```mermaid
sequenceDiagram
  participant C as Trình duyệt
  participant R as REST (Tomcat)
  participant T as MediaTicketService
  participant W as MediaWebSocketHandler
  C->>R: POST /api/auth/login {username,password}
  R-->>C: session.token + user, cookie pbl4_restore (HttpOnly, SameSite=Strict, path /api/auth)
  C->>R: POST /api/media/ticket (Authorization Bearer)
  R->>T: issue(sessionHash)
  T-->>C: ticket (32 byte ngẫu nhiên, hiệu lực 30 s)
  C->>W: WebSocket /ws/classroom?ticket=...
  W->>T: consumeGrant(ticket) (xóa ngay, dùng 1 lần)
  W-->>C: type ready
  C->>W: type join (roomId, meetingId)
  W->>W: kiểm tra membership và buổi học một lần, cache trên Peer
  W-->>C: joined, chat-history, presence, controls
  C->>W: binary SCREEN/AUDIO, text chat/điều khiển
```

- Phiên (bearer) lưu băm SHA-256 trong bảng `sessions`, hiệu lực 8 giờ; `BearerTokenFilter` tra DB ở mỗi request nên đăng xuất/khóa tài khoản có hiệu lực ngay. Cookie `pbl4_restore` chỉ dùng cho `GET /api/auth/session` để khôi phục bearer vào bộ nhớ, không xác thực các API ghi.
- Mật khẩu băm BCrypt (cost 12). Đăng nhập/đăng ký có giới hạn tần suất theo tài khoản và theo IP (`LoginAttempts`); `X-Forwarded-For` chỉ được tin khi `app.trust-proxy=true` (biến môi trường `PBL4_TRUST_PROXY`).
- Trình duyệt không gắn được header cho WebSocket, nên dùng vé ngắn hạn trong query thay vì bearer dài hạn.
- Origin của WebSocket kiểm theo `app.allowed-origins` (biến `PBL4_ALLOWED_ORIGINS`; mặc định chỉ loopback).
- Thu hồi quyền: khi xóa thành viên, lưu trữ lớp, khóa tài khoản, đặt lại mật khẩu, đăng xuất hoặc kết thúc buổi học, tầng REST gọi `disconnectMember/disconnectAccount/disconnectSession/endMeeting` để đóng socket ngay. `sweep()` mỗi 20 giây (`app.media.sweep-ms`) là lưới an toàn: kiểm lại mọi kết nối bằng truy vấn gộp.
- Client gửi `ping` mỗi 5 giây; chủ lớp im lặng quá 10 phút (`MeetingService.OWNER_TIMEOUT_MILLIS`, quét mỗi 5 giây) thì buổi học tự đóng. Restart server cũng đóng các buổi đang mở.

## 4. Mô hình luồng và đồng bộ (đa luồng)

```mermaid
flowchart TB
  subgraph Recv["Luồng nhận: thread Tomcat của từng kết nối"]
    T1["handleTextMessage / handleBinaryMessage"]
  end
  subgraph Room["RoomState (mỗi phòng một bộ)"]
    CL["chatLock"]
    CT["controls = khóa phòng"]
  end
  subgraph Send["Hàng đợi gửi theo peer"]
    Q1["Peer A: executor 1 luồng ảo, queue 64"]
    Q2["Peer B: executor 1 luồng ảo, queue 64"]
  end
  DBL[("Database monitor - khóa lá")]
  T1 --> CT
  CT --> Q1
  CT --> Q2
  T1 --> CL --> DBL
```

1. **Nhận**: luồng Tomcat của người gửi xử lý gói của chính kết nối đó. Lệnh text của một kết nối chạy tuần tự dưới monitor của `Peer`; gói binary (âm thanh 20 ms) chỉ giữ khóa phòng rất ngắn và khóa tốc độ của người gửi, không chạm SQLite.
2. **Gửi**: mỗi `Peer` có một `ThreadPoolExecutor(1,1)` dùng luồng ảo (virtual thread, tên `media-send-N`) với hàng đợi 64 phần tử, bọc ngoài `ConcurrentWebSocketSessionDecorator` (giới hạn gửi 2000 ms, bộ đệm 2 MiB). Gửi chỉ enqueue, không chặn luồng nhận. Ảnh/âm thanh là best-effort: bỏ gói khi hàng đợi từ 48 phần tử hoặc từ 1 MiB đang chờ. Tin điều khiển/chat không được mất: người nhận quá chậm (quá 2 MiB hoặc hàng đợi đầy) bị đóng bằng mã 1013 `slow-recipient`, thực hiện ở luồng ảo riêng (`closeSoon`) để không đóng dưới khóa phòng.
3. **Khóa theo phòng**: mỗi phòng có `RoomState` riêng; `controls` (`MediaControls`) vừa là dữ liệu quyền (presenter, mic bị khóa/cấp, yêu cầu) vừa là khóa phòng. Phòng độc lập nhau nên một phòng bận không làm nghẽn phòng khác; luồng relay không có monitor toàn cục.
4. **Giới hạn**: tối đa `app.media.max-connections` (mặc định 128) kết nối và `app.media.max-per-room` (mặc định 40) người mỗi phòng (chủ lớp luôn được vào); vượt thì đóng 1013 `server-full` / `room-full`. Số liệu tức thời: `GET /api/admin/media/stats`.
5. **Cơ sở dữ liệu**: `Database` giữ **một** connection SQLite; mọi phương thức chạm connection đều `synchronized` trên đối tượng `Database`, và `transaction(...)` giữ khóa đó cho cả giao dịch. Không có I/O mạng hay băm mật khẩu dưới khóa này. SQLite chạy `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`, `foreign_keys=ON`.
6. **Thứ tự khóa** (luôn lấy từ trái sang phải, không bao giờ ngược lại; theo Javadoc của `MediaWebSocketHandler`):

```text
Peer monitor -> RoomState.chatLock -> RoomState.controls (khóa phòng) -> Peer.rateLock
Database monitor là khóa lá: có thể lấy dưới Peer monitor hoặc chatLock,
KHÔNG BAO GIỜ lấy khi đang giữ khóa phòng.
```

Quy tắc đi kèm: một luồng giữ tối đa một khóa phòng tại một thời điểm (rời phòng cũ rồi mới vào phòng mới); việc SQLite (lịch sử vào phòng, ghi chat, chặn mic, heartbeat) làm ngoài khóa phòng; chat dùng `chatLock` để id trong DB và thứ tự phát khớp nhau. `LoginAttempts` và `MediaTicketService.issue` cũng `synchronized` vì nhận request từ nhiều luồng. Các bộ đếm `audioRelayed`, `audioDropped`, `screenRelayed`, `screenDropped` là `LongAdder` (không khóa), `maxQueue` là `LongAccumulator`.

## 5. Thuật toán relay

```text
onBinary(sender, packet):
    kind = packet[0]; kiểm tra kích thước (SCREEN 1..256000 byte, AUDIO đúng 644 byte sau kind)
    lock(phòng): SCREEN chỉ nhận từ presenter; AUDIO chỉ nhận nếu microphoneAllowed(sender)
    lock(sender.rateLock): SCREEN cách nhau >= 90 ms; AUDIO tối đa 65 gói mỗi giây
    dựng gói ra (AUDIO chèn sourceId 8 byte sau kind), giữ nguyên nội dung
    với mỗi peer cùng phòng trừ sender: sendMedia(peer, gói)   // enqueue hoặc bỏ gói
```

Với n người trong phòng, mỗi gói tốn tối đa n-1 lần enqueue (fan-out O(n)). Đây là relay qua TCP/WebSocket nên âm thanh và ảnh chịu head-of-line blocking; không phải WebRTC/SFU. Số đo tải ở [do-dac/TAI_RELAY_2026-12.md](do-dac/TAI_RELAY_2026-12.md).

## 6. Bảo mật HTTP

`SecurityConfig` đặt `Content-Security-Policy` (script chỉ từ `'self'`, `frame-ancestors 'none'`), `Referrer-Policy: same-origin`, `Permissions-Policy: microphone=(self), display-capture=(self)`. Lỗi trả JSON `{ok:false,message}` (`ApiErrors`; lỗi SQLite trả 503, không lộ chi tiết; `server.error.include-message=never`). `GET /api/health` công khai, trả `{ok, service, version}`.

## 7. Frontend

Router băm tự viết (`web/src/router.ts`): `#/classes`, `#/classes/:id`, `#/classes/:id/meeting`, `#/admin`. Các hook media nằm ở `web/src/classroom/` (`useMediaSocket`, `useMicrophone`, `useAudioPlayback`, `useScreenShare`, `useMeetingChat`); lời gọi API qua `web/src/api.ts` (timeout 15 giây). Không dùng thư viện UI/state/router ngoài React.

## 8. Giới hạn đã biết

- Một connection SQLite là điểm tuần tự cho mọi truy vấn; phù hợp lớp học nhỏ, không phải hệ thống tải lớn.
- Chưa nghiệm thu hai máy thật/hai mạng với số đo chất lượng media; xem [KIEM_THU.md](KIEM_THU.md) và [TODO_SAU_NGHIEM_THU.md](TODO_SAU_NGHIEM_THU.md).
