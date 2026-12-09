# Hướng dẫn chạy

Gộp các hướng dẫn chạy máy chủ, chạy trên LAN bằng HTTPS, chia sẻ qua Cloudflare Tunnel và cấp quyền Admin/Teacher. Bản gốc có thêm chi tiết từng bước giao diện nằm trong [archive](archive/README.md).

## 1. Yêu cầu

Java 21, Maven, Node.js tương thích Vite 7. Với link Internet tạm thời cần thêm `cloudflared` ([tải](https://developers.cloudflare.com/tunnel/downloads/)).

## 2. Build và chạy

Từ thư mục gốc (PowerShell hoặc bash):

```powershell
npm --prefix web ci          # lần đầu
npm --prefix web test
npm --prefix web run build   # tsc --noEmit + vite build -> web/dist
mvn -f backend/pom.xml verify
java -jar .\backend\target\classroom-web-server-0.1.0.jar
```

Mở http://127.0.0.1:8081. Có thể dùng script `./scripts/build-web.ps1` (chạy `npm test`, `npm run build` rồi `mvn -f backend/pom.xml verify`). Maven không tự build React: luôn build frontend trước khi đóng gói JAR, mỗi lần sửa giao diện phải build lại cả hai. Trên Windows, dừng JAR đang chạy trước khi build lại.

### Chế độ phát triển

Chạy JAR (hoặc `mvn -f backend/pom.xml spring-boot:run`) cùng `npm --prefix web run dev`; Vite chạy cổng 5173 và proxy `/api`, `/ws` sang 8081.

## 3. Biến môi trường và cấu hình

| Biến / thuộc tính | Mặc định | Ý nghĩa |
|---|---|---|
| `PORT` | `8081` | Cổng HTTP |
| `BIND_ADDRESS` | `127.0.0.1` | Địa chỉ lắng nghe |
| `PBL4_WEB_DB` (`app.database`) | `./data/classroom-web.db` | Đường dẫn file SQLite |
| `PBL4_ALLOWED_ORIGINS` (`app.allowed-origins`) | loopback `http(s)://127.0.0.1:*`, `localhost:*` | Origin được mở WebSocket; liệt kê chính xác, tránh wildcard |
| `PBL4_TRUST_PROXY` (`app.trust-proxy`) | `false` | Tin `X-Forwarded-For` cho giới hạn đăng nhập theo IP; chỉ bật sau reverse proxy bạn kiểm soát |
| `app.media.max-connections` | `128` | Tổng số kết nối WebSocket |
| `app.media.max-per-room` | `40` | Số người mỗi phòng |
| `app.media.sweep-ms` | `20000` | Chu kỳ quét thu hồi quyền |

Thuộc tính `app.*` truyền bằng tham số dòng lệnh, ví dụ `java -jar ... --app.media.max-per-room=20`. Khi cập nhật bản đang chạy, giữ nguyên `PORT`, `BIND_ADDRESS`, `PBL4_WEB_DB`; restart đóng các buổi học đang mở, chủ lớp phải bắt đầu buổi mới.

Kiểm tra sống: `GET /api/health` trả `{ok, service, version}`.

## 4. Tạo Admin và Teacher

Tài khoản đăng ký công khai luôn là Student. Đăng ký trên giao diện, rồi chạy JAR kèm tùy chọn vận hành:

```powershell
java -jar .\backend\target\classroom-web-server-0.1.0.jar --grant-admin=ten_quan_tri
java -jar .\backend\target\classroom-web-server-0.1.0.jar --grant-teacher=ten_giao_vien
```

Lần chạy sau bỏ tùy chọn; người dùng đăng nhập lại để cập nhật quyền. Sau khi có Admin, Admin cấp/thu hồi Teacher ngay trên giao diện quản trị; Admin còn khóa/mở khóa tài khoản và cấp mật khẩu tạm (hiển thị một lần).

## 5. Dữ liệu và sao lưu

SQLite chạy chế độ WAL. Khi sao lưu, dừng server rồi sao chép **cả** `.db`, `.db-wal` và `.db-shm`. Xem [CSDL.md](CSDL.md). **Dùng DB riêng khi thử nghiệm**, ví dụ:

```powershell
$env:PBL4_WEB_DB = "./data/qa-thu-nghiem.db"
```

Không đưa file `.db` lên Git hoặc gửi vào nhóm chat (chứa tài khoản và lớp thật).

## 6. HTTPS trong LAN

Microphone và chia sẻ màn hình cần ngữ cảnh an toàn (HTTPS hoặc localhost). Nhiều máy trong LAN dùng profile `lan` với chứng chỉ mà mọi máy đều tin cậy, SAN chứa hostname/IP của server:

```powershell
$env:PBL4_TLS_KEYSTORE = 'file:E:/certificates/classroom.p12'
$env:PBL4_TLS_PASSWORD = 'mat_khau_keystore'
$env:PBL4_ALLOWED_ORIGINS = 'https://ten-may-server:8081'
java -jar .\backend\target\classroom-web-server-0.1.0.jar --spring.profiles.active=lan
```

Profile `lan` (`application-lan.properties`) lắng nghe `0.0.0.0` với keystore PKCS12. `PBL4_ALLOWED_ORIGINS` phải khớp URL thực mà trình duyệt dùng. Không lưu mật khẩu keystore vào Git; firewall và chứng chỉ tùy máy triển khai, cấu hình này chưa được nghiệm thu trên hai máy thật (xem [TODO_SAU_NGHIEM_THU.md](TODO_SAU_NGHIEM_THU.md)).

## 7. Chia sẻ qua Cloudflare Tunnel (demo hai mạng)

Máy chủ chạy Java và `cloudflared`; người khác chỉ cần trình duyệt.

1. Cửa sổ PowerShell 1, chạy server ở localhost:

   ```powershell
   $env:PORT = "8081"
   $env:BIND_ADDRESS = "127.0.0.1"
   $env:PBL4_WEB_DB = "./data/classroom-team.db"
   java -jar .\backend\target\classroom-web-server-0.1.0.jar
   ```

2. Cửa sổ PowerShell 2, mở tunnel và copy URL `https://....trycloudflare.com` được in ra (URL đổi mỗi lần mở tunnel):

   ```powershell
   cloudflared tunnel --url http://127.0.0.1:8081
   ```

3. Dừng server (Ctrl+C) và chạy lại với origin của tunnel, vì mặc định WebSocket chỉ nhận origin loopback:

   ```powershell
   $env:PBL4_ALLOWED_ORIGINS = "https://ten-ngau-nhien.trycloudflare.com"
   java -jar .\backend\target\classroom-web-server-0.1.0.jar
   ```

   Không đặt origin là `*`. Cloudflare đóng vai reverse proxy: chỉ khi muốn giới hạn đăng nhập theo IP thật của người dùng mới cân nhắc `PBL4_TRUST_PROXY=true`, và chỉ khi máy chủ chỉ nhận kết nối qua tunnel.

4. Gửi URL HTTPS cho nhóm. Mọi người dùng đúng URL này, không dùng `127.0.0.1`. Link chỉ sống khi cả Java và `cloudflared` còn chạy. Quick Tunnel chỉ phù hợp demo/test; dùng lâu dài thì tạo named tunnel có tài khoản Cloudflare.

Tài liệu Cloudflare: [Quick Tunnels](https://developers.cloudflare.com/tunnel/get-started/quick-tunnels/), [WebSockets](https://developers.cloudflare.com/network/websockets/).

## 8. Lỗi thường gặp

| Triệu chứng | Kiểm tra |
|---|---|
| Link không mở | Java và `cloudflared` còn chạy; đúng URL `https://` hiện hành |
| Trang mở nhưng API lỗi | Server và tunnel cùng cổng; đã build lại JAR sau khi sửa code |
| Giao diện vào được nhưng media ngắt ngay | `PBL4_ALLOWED_ORIGINS` khớp URL đang dùng; F12, tab Network, WS: mã 101 là bắt tay thành công |
| Không bật được mic/chia sẻ màn hình | Dùng HTTPS hoặc localhost; cấp quyền microphone/màn hình cho site; chủ lớp có khóa mic không |
| `429` khi đăng nhập/đăng ký | Vượt giới hạn tần suất; chờ 1 phút (đăng nhập) hoặc vài phút (đăng ký) |
| Vào phòng báo đầy (`room-full`, `server-full`) | Tăng `app.media.max-per-room` / `app.media.max-connections` nếu máy chủ đủ khỏe; xem [do-dac/TAI_RELAY_2026-12.md](do-dac/TAI_RELAY_2026-12.md) |
