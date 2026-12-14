# Kiểm thử

Gộp kịch bản kiểm thử tự động, kiểm thử tay từ A đến Z, test cả nhóm ở hai mạng và checklist nghiệm thu. Bản gốc có kịch bản từng bước rất chi tiết nằm trong [archive](archive/README.md): [HUONG_DAN_TEST_A_DEN_Z.md](archive/HUONG_DAN_TEST_A_DEN_Z.md), [TEST_HAI_MANG.md](archive/TEST_HAI_MANG.md). Báo cáo nghiệm thu đợt 12/2026 do nhóm QA lập: [BAO_CAO_NGHIEM_THU_2026-12.md](BAO_CAO_NGHIEM_THU_2026-12.md).

## 1. Kiểm thử tự động

Chạy từ thư mục gốc:

```powershell
npm --prefix web test                 # frontend: node --test, 50 test
npm --prefix web run build            # tsc --noEmit + vite build
mvn -f backend/pom.xml verify         # backend: 59 test (JUnit / Spring Boot Test)
```

Số test ghi ở trên là kết quả khi viết tài liệu này (frontend 50/50 pass, backend 59 test, 0 lỗi); số có thể thay đổi khi thêm test.

- Backend: nằm ở `backend/src/test/`, gồm test API (Admin, lớp, bài tập, đăng nhập/giới hạn tần suất, health, header bảo mật), vòng đời buổi học và relay WebSocket thật (`MediaWebSocketHandler`).
- Frontend: nằm ở `web/test/*.test.cjs`, dùng harness tự viết (transpile `.tsx` bằng `typescript`, giả lập hook React) cho điều hướng, chat, âm thanh, vòng đời buổi học, form, Admin.
- Test tải relay (mặc định **không** chạy trong `verify`, gắn thẻ `load`):

```powershell
mvn -f backend/pom.xml test -Dgroups=load -DexcludedGroups=none -Dtest=MediaLoadTest
```

  Có thể thêm `-Dload.scenarios=Phòng:Người:KNgườiNói` (ví dụ `1:10:1,4:10:1,3:40:2`) và `-Dload.seconds=10`. Kết quả đo và giới hạn của phép đo: [do-dac/TAI_RELAY_2026-12.md](do-dac/TAI_RELAY_2026-12.md). Số liệu đó đo trên một máy, client và server cùng một JVM (loopback), nên chỉ phản ánh độ trễ relay và hàng đợi, không phải độ trễ mạng thật.

## 2. Chuẩn bị môi trường thử

- Dùng DB riêng, không đụng dữ liệu thật: `$env:PBL4_WEB_DB = "./data/qa-<ten>.db"`.
- Đăng ký các tài khoản thử (ví dụ `qaadmin`, `qateacher`, `qastudent1`, `qastudent2`, thêm `qateacher2` nếu thử đổi chủ lớp), rồi cấp quyền bằng `--grant-admin=qaadmin`, `--grant-teacher=qateacher` (xem [HUONG_DAN_CHAY.md](HUONG_DAN_CHAY.md)). Mật khẩu phải đạt quy tắc: 8 ký tự trở lên, có chữ hoa, chữ thường, số, ký tự đặc biệt.
- Dùng Chrome hoặc Edge; mỗi người một tài khoản riêng, không mở nhiều tab bằng cùng một tài khoản.

## 3. Kịch bản thủ công A đến Z (một máy)

| Nhóm bước | Việc kiểm tra |
|---|---|
| Build, chạy, tạo tài khoản | Ba lệnh kiểm tra xanh; JAR chạy ở 8081; đăng ký ba tài khoản; form báo lỗi tại chỗ khi nhập sai |
| Đăng nhập, quyền Student | Student không thấy nút tạo lớp; API tạo lớp bằng Student trả 403; Teacher gọi API Admin trả 403 |
| Admin: Teacher và lớp | Cấp/thu hồi Teacher; tạo lớp và chọn Teacher phụ trách (không bỏ trống); xem thành viên, đổi chủ lớp, lưu trữ và khôi phục lớp QA; Admin không trở thành thành viên hay có quyền media |
| Admin: tài khoản | Lọc theo trạng thái; khóa/mở khóa; đặt mật khẩu tạm (hiện một lần, người dùng bị đăng xuất); không khóa được tài khoản Admin |
| Teacher, Student | Student nhập mã mời, chờ duyệt, Teacher duyệt; thêm trực tiếp bằng username; tài khoản ngoài lớp không truy cập được API lớp |
| Bài tập | Teacher tạo bài, Student nộp/nộp lại, Teacher chấm 0-10 và phản hồi; Student chỉ thấy bài của mình |
| Buổi học và chat | Bắt đầu/kết thúc buổi; chat theo từng buổi, vào lại cùng buổi vẫn thấy chat, buổi mới trống; lịch sử buổi học |
| Trạng thái tải/lỗi | Loading, lỗi, rỗng; giao diện nhỏ/mobile; timeout API 15 giây hiện thông báo |
| Ghi kết quả | Ghi commit, vai trò, trình duyệt, kích thước màn, bước tái hiện, mong đợi, thực tế; che username thật, mật khẩu, token trong ảnh chụp |

## 4. Test cả nhóm ở hai mạng

Máy A chạy Java và Cloudflare Tunnel ([HUONG_DAN_CHAY.md](HUONG_DAN_CHAY.md), mục 7); máy B, C chỉ cần trình duyệt, tai nghe và URL HTTPS. Nhớ đặt `PBL4_ALLOWED_ORIGINS` đúng URL tunnel.

1. Cả nhóm đăng ký trên cùng URL HTTPS; Admin cấp Teacher; Admin hoặc Teacher tạo lớp, Student nhập mã mời, Teacher duyệt, bắt đầu buổi và cả nhóm vào phòng.
2. **Âm thanh**: cả nhóm bật loa; Teacher nói, Student xác nhận nghe; đổi chiều; hai người nói đồng thời ngắn; giữ buổi khoảng 15 phút đổi người nói, ghi mất tiếng một chiều, trễ, đứt tiếng.
3. **Chia sẻ màn hình**: Teacher chia sẻ tài liệu riêng (tránh chia sẻ cả desktop chứa chính cửa sổ lớp), dừng, thử lại, dừng từ thanh trình duyệt; hủy hộp chọn không được làm ngắt mic/loa; Student xin chia sẻ, Teacher duyệt; Teacher thu hồi; người vào muộn nhận được ảnh.
4. **Điều hành mic**: khóa mic cả lớp, Student xin phát biểu và được duyệt, thu hồi, chặn riêng một Student.
5. **Vòng đời**: rời rồi vào lại; ngắt mạng 10 giây rồi bật lại (thanh kết nối báo trạng thái, tự kết nối lại); Teacher kết thúc buổi (mọi người bị ngắt, lịch sử còn); buổi mới có chat trống; xóa thành viên thì bị ngắt ngay; lưu trữ lớp (chỉ thử trên lớp QA dùng một lần).
6. **Giao diện phòng học**: tên hiển thị, chỉ báo đang nói, huy hiệu tin chưa đọc, thanh trạng thái kết nối, thước đo mic.

Xử lý lỗi nhanh:

| Hiện tượng | Kiểm tra |
|---|---|
| Không mở link / 502 | Java chạy? `/api/health` ở localhost OK? Tunnel còn chạy? Đúng URL mới? |
| UI mở nhưng media ngắt | Origin trong lệnh Java đúng? Đã được duyệt vào lớp? Buổi đang mở? F12, Network, WS: 101 là thành công, 403 là sai origin/quyền |
| Không bật mic | HTTPS, quyền mic của site và hệ điều hành, đúng thiết bị, có bị chủ lớp khóa |
| Voice một chiều | Ghi số liệu thông tin âm thanh hai lần cách 5 giây ở cả hai máy; xem mic gửi, dữ liệu nhận, trạng thái loa, âm lượng |
| Mất dữ liệu sau restart | Đúng thư mục chạy và đúng `PBL4_WEB_DB` |

Mỗi ca ghi giờ, người thao tác, số người, trình duyệt, mạng (Wi-Fi/4G), bước, kỳ vọng, thực tế, lỗi Java/cloudflared. Không gửi password, cookie, bearer token. Kiểm thử tự động hoặc media giả không chứng minh chất lượng voice/screen thật; cần thiết bị và mạng thật.

## 5. Checklist nghiệm thu

- [ ] `npm --prefix web test`, `npm --prefix web run build`, `mvn -f backend/pom.xml verify` xanh trên đúng commit.
- [ ] Student không thấy tạo lớp; API Student trả 403; Teacher gọi API Admin trả 403.
- [ ] Admin cấp Teacher, tạo lớp, gán owner; khóa/mở khóa và đặt lại mật khẩu hoạt động, phiên bị thu hồi.
- [ ] Student xin vào, được duyệt, tham gia buổi, làm và nộp bài.
- [ ] Đang trong buổi học lớp A mở lớp B và nộp bài: buổi học A vẫn kết nối (người khác không thấy rời lớp), thanh buổi học hiện ở đáy, Back chỉ thu nhỏ, vào buổi lớp B phải xác nhận, buổi A kết thúc thì có thông báo và vẫn ở trang lớp B.
- [ ] Chat theo buổi; lịch sử kết nối giữ qua reload/restart và không bị hiểu nhầm là điểm danh.
- [ ] Phòng đầy (`room-full`) và `GET /api/admin/media/stats` hoạt động như mô tả trong [GIAO_THUC.md](GIAO_THUC.md).
- [ ] Desktop và mobile; hai trình duyệt; media trên thiết bị thật.
- [ ] Hai máy qua HTTPS, hai mạng: login, duyệt lớp, restart, kết nối lại.
- [ ] Mic/loa hai chiều, hai người nói, mic tắt; chia sẻ màn hình, vào muộn, dừng, track kết thúc.
- [ ] Sao lưu/khôi phục thử trên bản sao DB (đủ ba file `.db`, `-wal`, `-shm`).
- [ ] Ghi commit SHA, môi trường, kịch bản, kết quả; không ghi thông tin đăng nhập thật.

Các mục còn mở sau nghiệm thu: [TODO_SAU_NGHIEM_THU.md](TODO_SAU_NGHIEM_THU.md).
