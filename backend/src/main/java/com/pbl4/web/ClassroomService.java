package com.pbl4.web;

import static com.pbl4.web.ClassroomAccess.denied;
import static com.pbl4.web.ClassroomAccess.invalid;
import static com.pbl4.web.ClassroomAccess.isMember;
import static com.pbl4.web.ClassroomAccess.latestMeeting;
import static com.pbl4.web.ClassroomAccess.meetingOpen;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Classrooms, members and join requests.
 *
 * <p>Permission decisions and compound writes run in the same SQLite transaction, so a membership change
 * cannot slip between the check and the write.
 */
@Service
public class ClassroomService {
    public record Detail(long id, String name, String owner, boolean owned, String inviteCode, List<Member> members,
                         boolean meetingOpen, Long meetingId) {}

    public record Member(long id, String username, String displayName, String role) {}

    public record Request(long accountId, String username, String displayName, long requestedAt) {}

    public record JoinStatus(long roomId, String roomName, String status) {}

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Database db;

    public ClassroomService(Database db) {
        this.db = db;
    }

    public Detail detail(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireAccess(c, user, room);
            return detail(c, user, room);
        });
    }

    private Detail detail(Connection c, Database.Account user, ClassroomAccess.Room room) throws SQLException {
        var members = new ArrayList<Member>();
        String sql = "SELECT a.id,a.username,a.display_name,a.role FROM accounts a WHERE a.id=? "
            + "OR EXISTS(SELECT 1 FROM classroom_members m WHERE m.classroom_id=? AND m.account_id=a.id) "
            + "ORDER BY a.display_name,a.id";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, room.ownerId());
            s.setLong(2, room.id());
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    members.add(new Member(r.getLong(1), r.getString(2), r.getString(3),
                        r.getLong(1) == room.ownerId() ? "OWNER" : "MEMBER"));
                }
            }
        }
        boolean owned = room.ownerId() == user.id();
        return new Detail(room.id(), room.name(), room.owner(), owned, owned ? room.invite() : null, members,
            meetingOpen(c, room.id()), latestMeeting(c, room.id()));
    }

    /** Only teachers create classes; admins create on behalf of a teacher via {@code AdminService}. */
    public Detail create(Database.Account user, String name) throws SQLException {
        if (!"TEACHER".equals(user.role())) {
            throw denied();
        }
        String clean = cleanName(name);
        return db.transaction(c -> {
            long id = insertClassroom(c, user.id(), clean);
            return detail(c, user, ClassroomAccess.room(c, id));
        });
    }

    static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.length() < 2 || clean.length() > 100 || clean.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("Tên lớp cần 2–100 ký tự.");
        }
        return clean;
    }

    static void requireUniqueActiveName(Connection c, String cleanName, Long excludeId) throws SQLException {
        Locale vi = Locale.forLanguageTag("vi");
        String target = cleanName.toLowerCase(vi);
        String sql = excludeId == null
            ? "SELECT name FROM classrooms WHERE status='ACTIVE'"
            : "SELECT name FROM classrooms WHERE status='ACTIVE' AND id<>?";
        try (var s = c.prepareStatement(sql)) {
            if (excludeId != null) {
                s.setLong(1, excludeId);
            }
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    if (r.getString(1).strip().toLowerCase(vi).equals(target)) {
                        throw new AuthService.Failure(409, "Tên lớp đã tồn tại. Hãy chọn tên khác.",
                            Map.of("name", "Tên lớp đã tồn tại."));
                    }
                }
            }
        }
    }

    /** Inserts the class with a random invite code (retrying on the rare collision) and its meeting row. */
    static long insertClassroom(Connection c, long ownerId, String name) throws SQLException {
        requireUniqueActiveName(c, name, null);
        for (int attempt = 0; attempt < 10; attempt++) {
            byte[] bytes = new byte[6];
            RANDOM.nextBytes(bytes);
            String invite = HexFormat.of().formatHex(bytes).toUpperCase(Locale.ROOT);
            String sql = "INSERT INTO classrooms(name,owner_id,invite_code,created_at) VALUES(?,?,?,?) "
                + "ON CONFLICT(invite_code) DO NOTHING";
            try (var s = c.prepareStatement(sql)) {
                s.setString(1, name);
                s.setLong(2, ownerId);
                s.setString(3, invite);
                s.setLong(4, System.currentTimeMillis());
                if (s.executeUpdate() == 0) {
                    continue;
                }
            }
            long id = ClassroomAccess.lastInsertId(c);
            try (var meeting = c.prepareStatement("INSERT INTO classroom_meetings(classroom_id,is_open) VALUES(?,0)")) {
                meeting.setLong(1, id);
                meeting.executeUpdate();
            }
            return id;
        }
        throw new SQLException("Invite allocation failed");
    }

    public void add(Database.Account user, long id, String username) throws SQLException {
        db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireOwner(user, room);
            try (var s = c.prepareStatement("SELECT id FROM accounts WHERE username=? AND status='ACTIVE'")) {
                s.setString(1, username == null ? "" : username.strip());
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw invalid("Không tìm thấy tài khoản học viên đang hoạt động.");
                    }
                    if (r.getLong(1) == room.ownerId()) {
                        throw invalid("Tài khoản này đã là chủ lớp.");
                    }
                    addMember(c, id, r.getLong(1));
                }
            }
            return null;
        });
    }

    /** Adds the member and marks any pending join request as approved, in the caller's transaction. */
    private void addMember(Connection c, long room, long account) throws SQLException {
        try (var s = c.prepareStatement("INSERT INTO classroom_members VALUES(?,?,?) ON CONFLICT DO NOTHING")) {
            s.setLong(1, room);
            s.setLong(2, account);
            s.setLong(3, System.currentTimeMillis());
            s.executeUpdate();
        }
        String approve = "UPDATE join_requests SET status='APPROVED',reviewed_at=? "
            + "WHERE classroom_id=? AND account_id=? AND status='PENDING'";
        try (var s = c.prepareStatement(approve)) {
            s.setLong(1, System.currentTimeMillis());
            s.setLong(2, room);
            s.setLong(3, account);
            s.executeUpdate();
        }
    }

    /** Returns the removed member's username so the caller can drop their live connections. */
    public String remove(Database.Account user, long id, long account) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireOwner(user, room);
            if (account == room.ownerId()) {
                throw invalid("Không thể xóa chủ lớp.");
            }
            String username = null;
            try (var s = c.prepareStatement("SELECT username FROM accounts WHERE id=?")) {
                s.setLong(1, account);
                try (var r = s.executeQuery()) {
                    if (r.next()) {
                        username = r.getString(1);
                    }
                }
            }
            deleteMember(c, id, account);
            return username;
        });
    }

    public void leave(Database.Account user, long id) throws SQLException {
        db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireAccess(c, user, room);
            if (room.ownerId() == user.id()) {
                throw invalid("Chủ lớp hãy lưu trữ lớp thay vì rút khỏi danh sách.");
            }
            deleteMember(c, id, user.id());
            return null;
        });
    }

    private void deleteMember(Connection c, long room, long account) throws SQLException {
        try (var s = c.prepareStatement("DELETE FROM classroom_members WHERE classroom_id=? AND account_id=?")) {
            s.setLong(1, room);
            s.setLong(2, account);
            s.executeUpdate();
        }
    }

    /** Archives the class (owner or admin) and closes its open meeting in the same transaction. */
    public void archive(Database.Account user, long id) throws SQLException {
        db.transaction(c -> {
            ClassroomAccess.requireOwnerOrAdmin(user, ClassroomAccess.room(c, id));
            MeetingService.setMeetingState(c, id, false);
            try (var s = c.prepareStatement("UPDATE classrooms SET status='ARCHIVED' WHERE id=?")) {
                s.setLong(1, id);
                s.executeUpdate();
            }
            return null;
        });
    }

    public void requestJoin(Database.Account user, String code) throws SQLException {
        db.transaction(c -> {
            long id;
            try (var s = c.prepareStatement("SELECT id,owner_id FROM classrooms WHERE invite_code=? AND status='ACTIVE'")) {
                s.setString(1, code == null ? "" : code.strip().toUpperCase(Locale.ROOT));
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw invalid("Mã lớp không hợp lệ.");
                    }
                    id = r.getLong(1);
                    if (r.getLong(2) == user.id()) {
                        throw invalid("Bạn đã là chủ lớp.");
                    }
                }
            }
            if (isMember(c, id, user.id())) {
                throw invalid("Bạn đã là thành viên lớp.");
            }
            String sql = "INSERT INTO join_requests(classroom_id,account_id,status,requested_at) VALUES(?,?,'PENDING',?) "
                + "ON CONFLICT(classroom_id,account_id) DO UPDATE SET status='PENDING',requested_at=excluded.requested_at,"
                + "reviewed_at=NULL,reviewed_by=NULL WHERE join_requests.status!='PENDING'";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, id);
                s.setLong(2, user.id());
                s.setLong(3, System.currentTimeMillis());
                s.executeUpdate();
            }
            return null;
        });
    }

    public List<Request> requests(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, id));
            var requests = new ArrayList<Request>();
            String sql = "SELECT a.id,a.username,a.display_name,r.requested_at FROM join_requests r "
                + "JOIN accounts a ON a.id=r.account_id "
                + "WHERE r.classroom_id=? AND r.status='PENDING' AND a.status='ACTIVE' ORDER BY r.requested_at";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, id);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        requests.add(new Request(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4)));
                    }
                }
            }
            return requests;
        });
    }

    public List<JoinStatus> myRequests(Database.Account user) throws SQLException {
        return db.transaction(c -> {
            var result = new ArrayList<JoinStatus>();
            String sql = "SELECT c.id,c.name,r.status FROM join_requests r JOIN classrooms c ON c.id=r.classroom_id "
                + "WHERE r.account_id=? AND c.status='ACTIVE' ORDER BY r.requested_at DESC LIMIT 100";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, user.id());
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        result.add(new JoinStatus(r.getLong(1), r.getString(2), r.getString(3)));
                    }
                }
            }
            return result;
        });
    }

    /** Approves or rejects a pending request; approval also adds the member atomically. */
    public void review(Database.Account user, long id, long account, boolean approve) throws SQLException {
        db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, id));
            String sql = "UPDATE join_requests SET status=?,reviewed_at=?,reviewed_by=? "
                + "WHERE classroom_id=? AND account_id=? AND status='PENDING' "
                + "AND EXISTS(SELECT 1 FROM accounts a WHERE a.id=? AND a.status='ACTIVE')";
            try (var s = c.prepareStatement(sql)) {
                s.setString(1, approve ? "APPROVED" : "REJECTED");
                s.setLong(2, System.currentTimeMillis());
                s.setLong(3, user.id());
                s.setLong(4, id);
                s.setLong(5, account);
                s.setLong(6, account);
                if (s.executeUpdate() != 1) {
                    throw new AuthService.Failure(409, "Yêu cầu không còn chờ duyệt.", Map.of());
                }
            }
            if (approve) {
                addMember(c, id, account);
            }
            return null;
        });
    }
}
