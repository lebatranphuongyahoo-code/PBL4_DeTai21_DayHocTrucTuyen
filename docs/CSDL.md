# Cơ sở dữ liệu (SQLite)

Một file SQLite, mặc định `./data/classroom-web.db` (tính từ thư mục chạy JAR), đổi bằng biến môi trường `PBL4_WEB_DB`. Server mở **một** connection duy nhất (`Database`, mọi truy cập `synchronized`) với `foreign_keys=ON`, `journal_mode=WAL`, `synchronous=NORMAL`, `busy_timeout=5000`.

**Sao lưu**: ở chế độ WAL, dữ liệu mới nằm tạm trong `<tên>.db-wal` và `<tên>.db-shm`. Khi sao chép file phải dừng server rồi chép **cả ba** (`.db`, `-wal`, `-shm`), hoặc chép sau khi server đã dừng hẳn. Không đưa các file này lên Git (đã nằm trong `.gitignore`).

## Sơ đồ quan hệ

```mermaid
erDiagram
  accounts ||--o{ sessions : "có"
  accounts ||--o{ classrooms : "sở hữu (owner_id)"
  accounts ||--o{ classroom_members : "tham gia"
  classrooms ||--o{ classroom_members : "có"
  accounts ||--o{ join_requests : "gửi"
  classrooms ||--o{ join_requests : "nhận"
  classrooms ||--|| classroom_meetings : "cờ mở/đóng"
  classrooms ||--o{ meeting_sessions : "có buổi học"
  meeting_sessions ||--o{ meeting_connections : "lịch sử kết nối"
  accounts ||--o{ meeting_connections : "vào/ra"
  meeting_sessions ||--o{ meeting_microphone_blocks : "chặn mic"
  classrooms ||--o{ class_messages : "chat"
  accounts ||--o{ class_messages : "gửi"
  meeting_sessions ||--o{ class_messages : "thuộc buổi (session_id)"
  classrooms ||--o{ class_activities : "bài tập"
  class_activities ||--o{ activity_submissions : "bài nộp"
  accounts ||--o{ activity_submissions : "nộp"
```

## Bảng và cột chính

| Bảng | Cột chính |
|---|---|
| `accounts` | `id`, `username` (NOCASE, duy nhất), `display_name`, `password_hash` (BCrypt), `role` (`STUDENT`/`TEACHER`/`ADMIN`), `status` (`ACTIVE`/`DISABLED`), `created_at` |
| `sessions` | `token_hash` (khóa chính, SHA-256 của bearer), `account_id`, `expires_at` |
| `classrooms` | `id`, `name`, `owner_id`, `invite_code` (duy nhất), `status` (`ACTIVE`/`ARCHIVED`), `created_at` |
| `classroom_members` | khóa chính `(classroom_id, account_id)`, `joined_at` |
| `join_requests` | khóa chính `(classroom_id, account_id)`, `status` (`PENDING`/`APPROVED`/`REJECTED`), `requested_at`, `reviewed_at`, `reviewed_by` |
| `classroom_meetings` | `classroom_id` (khóa chính), `is_open` (cờ buổi học đang mở) |
| `meeting_sessions` | `id`, `classroom_id`, `started_at`, `ended_at`, `start_uncertain`, `owner_seen_at`, `end_reason`; chỉ một buổi mở mỗi lớp (chỉ mục duy nhất `WHERE ended_at IS NULL`) |
| `meeting_connections` | `session_id`, `account_id`, `joined_at`, `left_at`, `interrupted` (lịch sử vào/ra kỹ thuật, không phải điểm danh) |
| `meeting_microphone_blocks` | khóa chính `(session_id, username)` |
| `class_messages` | `classroom_id`, `account_id`, `body` (1-500 ký tự), `sent_at`, `session_id` |
| `class_activities` | `classroom_id`, `title` (2-120), `prompt` (1-2000), `created_at`, `due_at` (tùy chọn) |
| `activity_submissions` | `activity_id`, `account_id`, `answer` (1-5000), `submitted_at`, `score` (0-10), `feedback`, `reviewed_at`; duy nhất `(activity_id, account_id)` |
| `activity_submission_history` | `activity_id`, `account_id`, `answer`, `submitted_at`, `score`, `feedback`, `reviewed_at`, `archived_at` (lịch sử các lần nộp trước) |
| `activity_review_history` | `activity_id`, `account_id`, `submission_submitted_at`, `score`, `feedback`, `reviewed_at` (lịch sử các lần chấm điểm/phản hồi trước) |
| `schema_versions` | `version`, `applied_at` |

## Migration 1-9

Migration chỉ **thêm** (additive), ghi vào `schema_versions`; khai báo trong `SchemaMigrations.java`, riêng v1 đọc `backend/src/main/resources/db/V001__foundation.sql`. Không xóa hay đổi tên cột cũ.

| Phiên bản | Nội dung |
|---|---|
| 1 | Nền tảng: `accounts`, `sessions`, `classrooms`, `classroom_members`, `join_requests` |
| 2 | `classroom_meetings` (cờ mở/đóng); luôn chạy lại để bổ sung dòng cho lớp mới |
| 3 | `meeting_sessions` và chỉ mục duy nhất một buổi mở mỗi lớp |
| 4 | Cột `start_uncertain`; bảng `meeting_connections` |
| 5 | Cột `owner_seen_at`, `end_reason` (heartbeat và lý do kết thúc, ví dụ `OWNER_TIMEOUT`). Giữa 4 và 5 có bước sửa chữa chạy lại mỗi lần khởi động, tạo `meeting_microphone_blocks` và `class_messages` nếu thiếu |
| 6 | Cột `class_messages.session_id` (chat theo buổi học) |
| 7 | `class_activities`, `activity_submissions` |
| 8 | Chỉ mục: `classrooms_owner`, `join_requests_account`, `classroom_members_account` |
| 9 | Cột `class_activities.due_at`; bảng `activity_submission_history` và `activity_review_history` |

Cột `accounts.status` (khóa/mở khóa tài khoản của Admin) đã có trong migration 1, nên đợt quản lý tài khoản không đổi lược đồ ngoài chỉ mục của migration 8.
