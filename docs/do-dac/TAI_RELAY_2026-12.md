# Đo tải relay lớp học (media WebSocket) - 12/2026

## Môi trường
- Máy: Windows 11 Home (10.0.26300), 16 logical processors, 16 GB RAM.
- JDK: Java 21.0.9 LTS; Spring Boot, SQLite; client và server cùng một JVM (loopback).
- Giới hạn bật cho bài đo: `app.media.max-per-room=64`, `app.media.max-connections=256` (mặc định production là 40 / 128).

## Kịch bản
- Mỗi phòng có N người (WebSocket thật). Chủ phòng (peer 0) chia sẻ màn hình: khung 60.000 byte, 5 khung/giây.
- K người nói (peer 1..K), mỗi người gửi gói audio 645 byte payload, 50 gói/giây (20 ms/gói).
- Mỗi gói mang `System.nanoTime()` của người gửi; độ trễ = thời điểm nhận - dấu thời gian (cùng JVM, nên chỉ đo độ trễ relay + hàng đợi + loopback).
- Mỗi kịch bản chạy 10 giây. Bộ đếm drop và maxQueue lấy từ `GET /api/admin/media/stats`.

## Kết quả đo thực tế
| Phòng x người | K audio/phòng | Gói audio nhận | p50 audio (ms) | p95 audio (ms) | p99 audio (ms) | Khung màn hình nhận | p95 màn hình (ms) | audio drop | screen drop | maxQueue | CPU tiến trình (%) | Heap (MB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 x 10 | 1 | 4500 | 1.48 | 2.66 | 3.26 | 450 | 13.45 | 0 | 0 | 1 | 2.6 | 96 |
| 4 x 10 | 1 | 18000 | 0.77 | 1.90 | 2.69 | 1800 | 7.14 | 0 | 0 | 1 | 3.5 | 85 |
| 3 x 40 | 2 | 117000 | 2.24 | 4.72 | 6.84 | 5850 | 22.47 | 0 | 0 | 2 | 18.5 | 197 |

Số gói nhận khớp lý thuyết (ví dụ 1x10: 500 gói x 9 người nhận = 4500; 3x40: 3 phòng x 2 người nói x 500 x 39 = 117000), `sendErrors=0`. CPU là % của toàn bộ 16 luồng logic, tính cho cả client lẫn server trong cùng tiến trình; Heap là heap đang dùng sau khi chạy xong kịch bản (chưa GC cưỡng bức).

## Cách chạy lại
```
mvn -q -f backend/pom.xml test -Dgroups=load -DexcludedGroups=none -Dtest=MediaLoadTest \
    -Dload.scenarios=1:10:1,4:10:1,3:40:2 -Dload.seconds=10
```
Định dạng `-Dload.scenarios=Phòng:Người:KNgườiNói`. `mvn verify` mặc định bỏ qua test này (tag `load`).

## Hạn chế
- Client và server chung một JVM và một máy, qua loopback: không có độ trễ mạng, và client cạnh tranh CPU với server nên CPU/độ trễ chỉ mang tính tham khảo.
- Chỉ đo 10 giây mỗi kịch bản, một lần chạy, chưa lặp lại nên chưa có độ lệch chuẩn; chưa đo cấu hình tối đa 128 kết nối / 40 người mỗi phòng.
- Luồng audio là gói giả (không phải Opus thật), kích thước/tốc độ giống thực tế.
- Heap là số tức thời, không phải đỉnh.

## Lần chạy kiểm chứng (2026-12-08, danh sách kịch bản mặc định)

Chạy lại đúng lệnh tái lập ở trên trên cùng máy, không truyền tham số chọn kịch bản, nên `MediaLoadTest` dùng danh sách mặc định (tới 60 người trong một phòng). Tổng thời gian 197 s; mọi kịch bản `sendErrors=0`, số gói `audioRelayed`/`screenRelayed` trên endpoint thống kê khớp với số gói nhận. Kịch bản 1 x 10 cho p95 audio 2,67 ms so với 2,66 ms ở lần đo trên, nên số đo ổn định giữa hai lần chạy. Heap là giá trị cuối kịch bản, phụ thuộc thời điểm GC.

| Phòng x người | K audio/phòng | Gói audio nhận | p50 audio (ms) | p95 audio (ms) | p99 audio (ms) | Khung màn hình nhận | p95 màn hình (ms) | audio drop | screen drop | maxQueue | CPU tiến trình (%) | Heap (MB) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 x 10 | 1 | 4500 | 1.69 | 2.67 | 3.93 | 450 | 16.14 | 0 | 0 | 0 | 3.2 | 38 |
| 1 x 30 | 1 | 14500 | 1.80 | 2.44 | 3.04 | 1450 | 9.66 | 0 | 0 | 1 | 3.6 | 132 |
| 1 x 30 | 3 | 43500 | 2.40 | 3.53 | 4.27 | 1450 | 17.05 | 0 | 0 | 3 | 5.3 | 105 |
| 1 x 60 | 3 | 88500 | 2.00 | 4.28 | 5.37 | 2950 | 13.24 | 0 | 0 | 5 | 10.8 | 132 |
| 3 x 20 | 1 | 28500 | 1.41 | 2.66 | 3.33 | 2850 | 10.13 | 0 | 0 | 5 | 6.1 | 229 |
