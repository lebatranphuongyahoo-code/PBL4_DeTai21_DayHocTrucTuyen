# SPEC — Buổi học chạy nền khi xem lớp khác (2026-12)

Nhánh `feature/buoi-hoc-chay-nen`, tách từ `feature/hoan-thien-2026-12` (`0f33bfa`).
Chỉ sửa frontend `web/`. Backend, CSDL và 60 test backend giữ nguyên.

## 1. Hiện trạng (đã đọc code)

- `web/src/Classes.tsx` dùng **một** biến `room` cho cả "lớp đang xem" và "lớp đang họp".
  `joinedMeeting` lưu `meetingId`; `inMeeting` đúng khi `room.meetingOpen` và `room.meetingId === joinedMeeting`.
- `ClassroomMedia` được render bên trong `renderRoom(room)`, bọc `<div hidden={!showingMeeting}>`.
  Vì vậy xem danh sách lớp hoặc trang lớp **của chính lớp đang họp** đã giữ kết nối.
- Ba chỗ ép người dùng rời buổi học:
  1. `open(id)`: đang họp mà mở lớp khác → báo "Rời buổi học hiện tại bằng nút điện thoại đỏ trước khi vào lớp khác." rồi dừng.
  2. `open(id)` với lớp khác còn gọi `setJoinedMeeting(null)` và thay `room` → `ClassroomMedia` bị unmount, WebSocket đóng.
  3. Listener `hashchange` (Back/Forward) rời màn phòng học → gọi `leaveMeeting()`.
- `ClassList` ẩn khung "Tạo/Tham gia lớp" khi `inMeeting`.

## 2. Mục tiêu và tiêu chí nghiệm thu

Đang trong buổi học lớp A, người dùng mở được lớp B (xem tài liệu, nộp hoặc chấm bài tập, xem lịch sử, quản lý lớp).
Trong lúc đó kết nối buổi học A vẫn chạy nền: vẫn nghe âm thanh, mic giữ nguyên trạng thái, trình bày màn hình tiếp tục, chat vẫn nhận tin.

| # | Tiêu chí |
|---|---|
| H1 | Đang ở phòng học A → rail "Lớp học" → bấm lớp B → mở trang lớp B. Không có thông báo chặn. WebSocket A không đóng hay mở lại (người khác không thấy "đã rời lớp"). |
| H2 | Khi màn phòng học không hiển thị mà phiên A còn chạy, hiện **thanh buổi học** cố định ở đáy màn hình gồm: tên lớp A, trạng thái kết nối, trạng thái mic (kèm nút Tắt/Bật mic khi được phép nói), nhãn "Đang trình bày" nếu đang chia sẻ màn hình, số tin chat chưa đọc, nút "Quay lại phòng học", nút "Rời buổi học". |
| H3 | "Quay lại phòng học" (trên thanh hoặc rail "Phòng học") → hiện phòng học A, route `#/classes/A/meeting`, lớp đang xem chuyển về A. Không tạo kết nối mới. |
| H4 | Back từ phòng học chỉ thu nhỏ (như H2), không rời buổi. Back/Forward tới `#/classes/A/meeting` khi phiên A còn chạy → hiện lại phòng học. Route phòng học của lớp khác khi đã có phiên A → mở trang lớp đó, không tự vào buổi. Khi chưa có phiên: giữ hành vi cũ (vào buổi). |
| H5 | Chỉ một phiên tại một thời điểm. Ở trang lớp B, bấm "Vào buổi học" (hoặc chủ lớp bấm "Bắt đầu buổi học") khi đang có phiên A → ConfirmDialog "Bạn đang tham gia buổi học lớp “A”. Rời buổi đó để vào buổi học lớp “B”?". Đồng ý → rời A rồi vào B. Hủy → không đổi gì. Ở trang lớp A khi đang họp A, nút vẫn là "Quay lại buổi học". |
| H6 | Phiên A kết thúc (sự kiện WebSocket hoặc polling thấy `meetingOpen=false`) khi đang ở màn khác → thanh biến mất, toast "Buổi học lớp “A” đã kết thúc.". Mất quyền vào lớp A (poll trả 403/404) → rời phiên, toast "Bạn không còn quyền vào lớp “A”; đã rời buổi học.". Mỗi sự kiện chỉ một toast. |
| H7 | "Rời buổi học" trên thanh tương đương nút điện thoại đỏ trong phòng học: đóng WebSocket, dừng mic và trình bày. Đăng xuất vẫn đóng kết nối. |
| H8 | Mic không tự tắt khi thu nhỏ, nhưng thanh buổi học luôn cho thấy "Mic đang bật" kèm nút tắt. |
| H9 | Khung "Tạo/Tham gia lớp" trong danh sách lớp vẫn hiện khi đang họp. |
| H10 | Trang lớp B khi đang họp A: dòng gợi ý "Bạn đang tham gia buổi học lớp “A” (chạy nền)." thay cho dòng "Xem lại các buổi đã học…". |
| H11 | Ở 390 px, thanh không tràn ngang và không che nút chính (trang có khoảng đệm dưới). Bàn phím: Tab tới được mọi nút của thanh. Trình đọc màn hình đọc được trạng thái (`aria-live="polite"`). Phần phòng học bị ẩn không nhận focus. |
| H12 | F5 ở `#/classes/A/meeting` giữ hành vi cũ (vào lại). F5 khi đang thu nhỏ ở trang khác thì phiên A mất, vì tải lại trang đóng WebSocket. Đây là giới hạn đã biết, ghi vào tài liệu; trang vẫn hiện đúng route đang xem. |

## 3. Thiết kế

### 3.1 Trạng thái trong `Classes.tsx` (agent Shell)

- `room` → `viewRoom: Detail | null`: lớp đang xem.
- `joinedMeeting` → `session: { room: Detail; meetingId: number } | null`: lớp đang họp, có bản `Detail` riêng.
- `inMeeting = !!session && session.room.meetingOpen && session.room.meetingId === session.meetingId`.
- `meetingVisible = inMeeting && showingMeeting && !showingClasses`; `minimized = inMeeting && !meetingVisible`.
- Bất biến: khi `meetingVisible` thì `viewRoom?.id === session.room.id`. `showMeeting()` đặt `viewRoom` thành lớp của phiên.
- `open(id)`:
  - Bỏ chặn. Hàm chỉ đổi `viewRoom`, không đụng `session`.
  - Nếu `id === session?.room.id` thì cập nhật luôn `session.room` từ kết quả.
- `leaveMeeting()`:
  - Chạy `++revision.current`, đặt `session = null` và `showingMeeting = false`.
  - Chỉ đóng `managementOpen` nếu phòng học đang hiển thị.
- `joinMeeting()` và `changeMeeting()`:
  - Nhận lớp đích, mặc định là `viewRoom`, và xử lý H5.
  - Khi `changeMeeting` được gọi từ `ClassroomMedia.onMeetingChange`, nó phải tác động lên `session.room`, không phải `viewRoom`.
- Polling:
  - Giữ vòng 5 s hiện có cho `viewRoom`.
  - Thêm poll `GET /rooms/{session.room.id}` khi lớp của phiên khác lớp đang xem (cùng lớp thì không gửi trùng), rồi cập nhật `session.room`.
  - Lỗi `ApiError` 403/404 xử lý theo H6.
  - Giữ cơ chế `mutation`/`revision`.
- Route:
  - `meeting(session.room.id)` nếu `meetingVisible`.
  - `class(viewRoom.id)` nếu có `viewRoom` và không ở danh sách lớp.
  - Ngược lại là `classes`.
  - Listener `hashchange` theo H4: bỏ lời gọi `leaveMeeting()` khi Back.
- Render:
  - Đưa `ClassroomMedia` ra khỏi `renderRoom` và render một lần ở cấp dashboard khi `session && inMeeting`.
  - Đặt `key={'media-' + session.room.id + '-' + session.meetingId}`, lấy props từ `session.room`.
  - Thêm `minimized={!meetingVisible}` và `onRestore={showMeeting}`. Không bọc trong `hidden`.
- `ClassOverview`:
  - `inMeeting` nghĩa là đang họp **chính lớp này**; `showingMeeting` nhận `meetingVisible`.
  - Thêm prop tùy chọn `otherMeetingName?: string` cho H10.
- `ClassList`: theo H9.
- `.dashboard` thêm class `has-meeting-bar` khi `minimized`. `shell.css` đặt `padding-bottom` 96 px khi rộng hơn 480 px và 144 px khi từ 480 px trở xuống.
- Toast ở H6 do Shell phát qua `showToast`. `ClassroomMedia` không toast.

### 3.2 `ClassroomMedia` và thanh buổi học (agent Classroom)

- `MediaProps` đã có sẵn `minimized?: boolean` và `onRestore?: () => void` (commit hợp đồng BG1).
- Khi `minimized`:
  - Toàn bộ giao diện phòng học vẫn mount nhưng đặt `hidden` ở phần tử gốc. Như vậy giữ nguyên ref canvas/ảnh, hook socket, mic, phát âm thanh và trình bày.
  - Render thêm `web/src/classroom/MeetingMiniBar.tsx`, phần này không bị ẩn.
- Thanh buổi học (H2, H7, H8, H11):
  - `role="region"`, `aria-label="Buổi học đang diễn ra"`; dòng trạng thái có `aria-live="polite"`.
  - Trạng thái lấy từ `conn` của `useMediaSocket`: đang kết nối, đã kết nối, đang kết nối lại (có đếm giây), đã kết thúc, phòng đầy, mất kết nối. Ở trạng thái mất kết nối hiện thêm "Kết nối lại" nếu bản đầy đủ có nút này.
  - Nút mic dùng đúng handler hiện có.
  - Số tin chưa đọc: tin nhận khi đang thu nhỏ tính là chưa đọc (dùng lại logic unread của T5). Về phòng học và mở tab chat thì xóa.
- Khi thu nhỏ: không tự focus vào phần tử nào, không mở dialog.
- Kích thước thanh: cao tối đa 80 px khi rộng hơn 480 px, tối đa 128 px khi từ 480 px trở xuống, để khớp khoảng đệm của Shell. Dùng `position: fixed` ở đáy màn hình, `z-index` thấp hơn dialog và toast.
- CSS đặt trong `web/public/styles/classroom.css`, không tạo file CSS mới.

### 3.3 Hợp đồng giữa hai agent (BG1)

- `MediaProps.minimized?` và `MediaProps.onRestore?` đã được commit ở nhánh gốc.
- Shell luôn giữ `ClassroomMedia` mount khi có phiên và không bọc nó trong `hidden`. Classroom tự ẩn phần đầy đủ khi `minimized`.
- Khoảng đệm đáy do Shell lo; chiều cao thanh do Classroom lo, trong giới hạn ở mục 3.2.
- `onExit` nghĩa là rời buổi. `onMeetingEnded` nghĩa là buổi học kết thúc; Shell phát toast nếu lúc đó đang thu nhỏ.

## 4. Phân công

| Agent | Worktree / nhánh | Được sửa |
|---|---|---|
| Shell | `E:\PBL4_wt\bg-shell` / `feat/bg-shell` | `Classes.tsx`, `ClassOverview.tsx`, `ClassList.tsx`, `router.ts` (nếu cần), `public/styles/shell.css`, test `class-overview`, `class-navigation` và test mới cho shell |
| Classroom | `E:\PBL4_wt\bg-room` / `feat/bg-classroom` | `ClassroomMedia.tsx`, `web/src/classroom/**` (gồm `MeetingMiniBar.tsx` mới), `public/styles/classroom.css`, test phòng học (file mới hoặc `classroom-helpers`) |
| Điều phối | `E:\PBL4_wt\bg` / `feature/buoi-hoc-chay-nen` | merge, tài liệu (README, KIEM_THU), QA |

Không ai sửa `backend/`, `api.ts`, các file CSS khác hay file của agent kia. Nếu cần đổi ngoài phạm vi thì ghi vào báo cáo.

## 5. Kiểm tra

- Mỗi agent chạy và phải thấy exit 0 thật:
  - `npx --prefix web tsc --noEmit -p web`
  - `npm --prefix web test` (≥ 50 test, không giảm)
  - `npm --prefix web run build`
- Shell thêm test cho các trường hợp:
  - Mở lớp khác khi đang họp vẫn giữ phiên: không gọi leave, `ClassroomMedia` vẫn render với `minimized=true`.
  - Back chỉ thu nhỏ.
  - Vào buổi học lớp khác thì hỏi xác nhận: Hủy giữ phiên, Đồng ý chuyển phiên.
  - Poll phiên trả 403 → rời phiên và toast.
  - Buổi học kết thúc khi đang thu nhỏ → toast đúng một lần.
- Classroom thêm test cho các trường hợp:
  - Nhãn trạng thái của thanh theo từng `conn.kind`.
  - Mic bật/tắt.
  - Số tin chưa đọc khi thu nhỏ.
  - Phần giao diện đầy đủ có `hidden` khi thu nhỏ.
- Sau khi merge, điều phối chạy:
  - Cả 3 lệnh web và `mvn -f backend/pom.xml verify` (60 test).
  - QA trình duyệt hai vai theo H1–H12.

## 6. Ngoài phạm vi

- Giữ phiên qua F5 hoặc nhiều tab; Picture-in-Picture; tự vào lại buổi sau khi tải lại trang.
- Mọi thay đổi backend/CSDL.

Quy ước commit: Conventional Commits bằng tiếng Anh, kết thúc bằng dòng `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Không push. Không commit `.db`, `target/`, `web/dist`, `node_modules`.

## 7. Kết quả QA (2026-12-14)

**Môi trường:** commit `4012244` (nhánh `feature/buoi-hoc-chay-nen`), JAR dựng sẵn, cổng 18090, DB tạm ngoài repo. Trình duyệt Playwright Chromium (`--use-fake-device-for-media-stream`), điều khiển bằng `agent-browser`. Giáo viên là script Node giữ WebSocket trong lớp A và ghi mọi sự kiện presence. Tài khoản `qaadmin`, `qateacher`, `qastud1`; lớp A, lớp B (có một bài tập).

| Tiêu chí | Kết quả | Bằng chứng |
|---|---|---|
| H1 | PASS | Rail "Danh sách lớp" → mở lớp B (`#/classes/2`), không thông báo chặn. Log giáo viên không có left/joined của qastud1; `/api/admin/media/stats` `connections` = 2 trước và sau. |
| H2 / H8 | PASS | Thanh hiện "Lớp A · Đã kết nối · Mic đang tắt · 2 tin chưa đọc" sau 2 tin chat của giáo viên. Bật mic trên thanh → "Mic đang bật" + nút "Tắt mic"; mic giữ nguyên khi chuyển trang. |
| Nộp bài khi thu nhỏ | PASS | Nộp ở lớp B → "Đã nộp"; thanh vẫn còn, không đổi presence. |
| H3 | PASS | "Quay lại phòng học" → `#/classes/1/meeting`, không có joined mới; vào lại thấy tab chat, số chưa đọc về 0 (thu nhỏ lần sau không còn badge). |
| H4 | PASS | Back từ phòng học → `#/classes/2` + thanh hiện; Forward → `#/classes/1/meeting` hiện lại phòng học; presence không đổi. |
| H5 | PASS | Ở trang lớp B (giáo viên đã bắt đầu buổi B), "Vào buổi học" → hộp "Chuyển buổi học" với đúng câu hỏi; Hủy → thanh vẫn "Lớp A"; đồng ý ("Rời và vào buổi mới") → `#/classes/2/meeting`, log giáo viên thấy `qastud1 left` ở lớp A. Trang lớp B hiện dòng "…(chạy nền)" (H10). |
| H6 | PASS | Đang thu nhỏ, xem lớp A, giáo viên kết thúc buổi B bằng REST → thanh biến mất, toast "Buổi học lớp “Lớp B” đã kết thúc." (một toast, tự tắt sau vài giây), URL giữ `#/classes/1`. Nhánh 403/404 không kiểm thử. |
| H11 | PASS | 390 px: `scrollWidth` = `innerWidth` = 390; nút "Nộp câu trả lời" cuối trang nằm trên thanh (đáy nút 553 px, đỉnh thanh 729 px khi cuộn hết); Tab tuần tự tới "Bật mic", "Quay lại phòng học", "Rời buổi học". Chưa kiểm thử riêng việc phần phòng học bị ẩn không nhận focus. |
| Console | PASS | `agent-browser errors` rỗng toàn luồng. |

Chưa kiểm thử: H7 (Rời buổi học trên thanh, đăng xuất), H9, H12 (F5), nhánh mất quyền của H6, trạng thái "Đang trình bày", âm thanh thực tế.

**Lỗi:** không phát hiện lỗi, không có thay đổi mã.

Ảnh: `docs/images/qa/bg-bar-1440.png`, `bg-bar-390.png`, `bg-confirm.png`.

### Lỗi phát hiện khi xem lại ảnh QA (đã sửa)

- Thanh buổi học trải hết chiều ngang nên che rail điều hướng: trên desktop che nút Đăng xuất; ở màn hình ≤ 760 px che cả thanh điều hướng dưới, nên trên điện thoại không chuyển được lớp. Nút "Rời buổi học" lệch hàng do `margin` của `.danger`.
- Sửa bằng CSS (commit `fix(web): keep the meeting bar clear of the navigation rail`): thanh bắt đầu sau rail (98 px; 76 px khi ≤ 1050 px) và nằm trên rail dưới khi ≤ 760 px; khoảng đệm cuối trang 160 px khi ≤ 760 px, 210 px khi ≤ 480 px; các nút trên thanh bỏ `margin`.
- Kiểm tra lại bằng trang mô phỏng dùng CSS thật trên Chromium headless (agent-browser) ở 1440, 900 và 390 px: thanh không chồng lên rail hay nút Đăng xuất, nút cuối trang không bị che, các nút thẳng hàng, không tràn ngang. Chưa chụp lại trên ứng dụng thật; `bg-bar-1440.png` và `bg-bar-390.png` là ảnh trước khi sửa.
