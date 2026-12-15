package com.pbl4.web;

import static com.pbl4.web.ClassroomAccess.invalid;
import static com.pbl4.web.ClassroomAccess.isMember;
import static com.pbl4.web.ClassroomAccess.meetingOpen;
import static com.pbl4.web.ClassroomAccess.requireAdmin;

import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Operations behind {@code /api/admin/**}. Every method re-checks the ADMIN role here, not only in the
 * controller, and does its permission check and write in one transaction.
 */
@Service
public class AdminService {
    public record AdminDetail(long id, String name, long ownerId, String ownerUsername, String ownerDisplayName,
                              String status, boolean meetingOpen, List<ClassroomService.Member> members) {}

    /** Result of an admin password reset; the plain password is shown once and never stored. */
    public record Reset(String username, String temporaryPassword) {}

    private final Database db;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final SecureRandom random = new SecureRandom();

    public AdminService(Database db) {
        this.db = db;
    }

    public List<Database.AdminClassroom> adminClassrooms(Database.Account user) throws SQLException {
        requireAdmin(user);
        return db.listAdminClassrooms();
    }

    /** {@code status} is ALL (default), ACTIVE or DISABLED. */
    public List<Database.AdminUser> adminUsers(Database.Account user, String status) throws SQLException {
        requireAdmin(user);
        String filter = status == null || status.isBlank() ? "ALL" : status.strip().toUpperCase(java.util.Locale.ROOT);
        if (!List.of("ALL", "ACTIVE", "DISABLED").contains(filter)) {
            throw invalid("Trạng thái lọc phải là ALL, ACTIVE hoặc DISABLED.");
        }
        return db.listAdminUsers(filter);
    }

    /** Looks up a target that is neither the caller nor another ADMIN; returns {@code [role,status,username]}. */
    private String[] manageableTarget(Database.Account user, long accountId) throws SQLException {
        requireAdmin(user);
        String[] state = db.accountState(accountId);
        if (state == null) {
            throw new AuthService.Failure(404, "Không tìm thấy tài khoản.", Map.of());
        }
        if (user.id() == accountId || "ADMIN".equals(state[0])) {
            throw new AuthService.Failure(409, "Không thể khóa hoặc đặt lại mật khẩu tài khoản quản trị.", Map.of());
        }
        return state;
    }

    /** Disables the account and revokes its sessions; returns the username so the caller can drop its sockets. */
    public String disableAccount(Database.Account user, long accountId) throws SQLException {
        String[] state = manageableTarget(user, accountId);
        db.setAccountStatus(accountId, false);
        return state[2];
    }

    public void enableAccount(Database.Account user, long accountId) throws SQLException {
        manageableTarget(user, accountId);
        db.setAccountStatus(accountId, true);
    }

    /** Sets a random strong temporary password and revokes every session of that account. */
    public Reset resetPassword(Database.Account user, long accountId) throws SQLException {
        String[] state = manageableTarget(user, accountId);
        String temporary = AuthService.temporaryPassword(random);
        db.resetPasswordHash(accountId, encoder.encode(temporary));
        return new Reset(state[2], temporary);
    }

    public void promoteStudentToTeacher(Database.Account user, long accountId) throws SQLException {
        requireAdmin(user);
        if (!db.promoteStudentToTeacher(accountId)) {
            throw new AuthService.Failure(409,
                "Chỉ tài khoản học viên đang hoạt động mới được cấp quyền giảng viên.", Map.of());
        }
    }

    public void demoteTeacherToStudent(Database.Account user, long accountId) throws SQLException {
        requireAdmin(user);
        if (!db.demoteTeacherToStudent(accountId)) {
            List<String> owned = db.ownedClassroomLabels(accountId);
            if (!owned.isEmpty()) {
                throw new AuthService.Failure(409,
                    "Không thể thu hồi quyền vì giảng viên này đang làm chủ lớp: " + String.join(", ", owned)
                        + " (kể cả lớp đã lưu trữ vẫn giữ chủ lớp). Vui lòng chuyển quyền sở hữu các lớp này trước.",
                    Map.of());
            }
            throw new AuthService.Failure(409,
                "Chỉ có thể thu hồi quyền của giảng viên đang hoạt động chưa đứng tên lớp.", Map.of());
        }
    }

    public AdminDetail adminDetail(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            requireAdmin(user);
            var room = ClassroomAccess.room(c, id);
            var members = new ArrayList<ClassroomService.Member>();
            String membersSql = "SELECT a.id,a.username,a.display_name FROM accounts a WHERE a.id=? "
                + "OR EXISTS(SELECT 1 FROM classroom_members m WHERE m.classroom_id=? AND m.account_id=a.id) "
                + "ORDER BY a.display_name,a.id";
            try (var s = c.prepareStatement(membersSql)) {
                s.setLong(1, room.ownerId());
                s.setLong(2, id);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        members.add(new ClassroomService.Member(r.getLong(1), r.getString(2), r.getString(3),
                            r.getLong(1) == room.ownerId() ? "OWNER" : "MEMBER"));
                    }
                }
            }
            try (var s = c.prepareStatement("SELECT username,display_name FROM accounts WHERE id=?")) {
                s.setLong(1, room.ownerId());
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw new SQLException("Class owner missing");
                    }
                    return new AdminDetail(id, room.name(), room.ownerId(), r.getString(1), r.getString(2),
                        room.status(), meetingOpen(c, id), members);
                }
            }
        });
    }

    /** Creates a class owned by an active teacher account chosen by the admin. */
    public long createForTeacher(Database.Account user, String name, String teacherUsername) throws SQLException {
        requireAdmin(user);
        String clean = ClassroomService.cleanName(name);
        String username = teacherUsername == null ? "" : teacherUsername.strip();
        return db.transaction(c -> {
            long ownerId;
            try (var s = c.prepareStatement("SELECT id FROM accounts WHERE username=? AND role='TEACHER' AND status='ACTIVE'")) {
                s.setString(1, username);
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw new AuthService.Failure(400, "Hãy chọn một tài khoản giảng viên đang hoạt động.",
                            Map.of("teacherUsername", "Tài khoản phải có quyền giảng viên."));
                    }
                    ownerId = r.getLong(1);
                }
            }
            return ClassroomService.insertClassroom(c, ownerId, clean);
        });
    }

    /** Archives an active class and closes its meeting; the caller then disconnects live sockets. */
    public void archiveAsAdmin(Database.Account user, long id) throws SQLException {
        db.transaction(c -> {
            requireAdmin(user);
            ClassroomAccess.requireActive(ClassroomAccess.room(c, id));
            MeetingService.setMeetingState(c, id, false);
            try (var s = c.prepareStatement("UPDATE classrooms SET status='ARCHIVED' WHERE id=?")) {
                s.setLong(1, id);
                s.executeUpdate();
            }
            return null;
        });
    }

    /** Restores an archived class, optionally renaming it if an active class now uses its old name. */
    public void restore(Database.Account user, long id) throws SQLException {
        restore(user, id, null);
    }

    public void restore(Database.Account user, long id, String newName) throws SQLException {
        String renamed = newName == null || newName.isBlank() ? null : ClassroomService.cleanName(newName);
        db.transaction(c -> {
            requireAdmin(user);
            var room = ClassroomAccess.room(c, id);
            if ("ARCHIVED".equals(room.status())) {
                String targetName = renamed != null ? renamed : room.name().strip();
                try {
                    ClassroomService.requireUniqueActiveName(c, targetName, id);
                } catch (AuthService.Failure conflict) {
                    throw new AuthService.Failure(409,
                        "Tên lớp đã được sử dụng bởi một lớp đang hoạt động. Vui lòng đổi tên lớp để khôi phục.",
                        Map.of("name", "Tên lớp đã được sử dụng. Vui lòng đổi tên khác để khôi phục."));
                }
                try (var s = c.prepareStatement("UPDATE classrooms SET status='ACTIVE', name=? WHERE id=?")) {
                    s.setString(1, targetName);
                    s.setLong(2, id);
                    s.executeUpdate();
                }
            }
            return null;
        });
    }

    /**
     * Hands the class to another teacher; the old owner becomes a member. Returns false when nothing
     * changed (target already owns it), true when ownership moved and the meeting was closed.
     */
    public boolean assignOwner(Database.Account user, long id, String username) throws SQLException {
        return db.transaction(c -> {
            requireAdmin(user);
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireActive(room);
            long target;
            try (var s = c.prepareStatement("SELECT id,role FROM accounts WHERE username=? AND status='ACTIVE'")) {
                s.setString(1, username == null ? "" : username.strip());
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw new AuthService.Failure(404, "Không tìm thấy tài khoản phụ trách.", Map.of());
                    }
                    if (!"TEACHER".equals(r.getString("role"))) {
                        throw invalid("Tài khoản được giao phụ trách phải có vai trò giảng viên.");
                    }
                    target = r.getLong(1);
                }
            }
            if (target == room.ownerId()) {
                return false;
            }
            MeetingService.setMeetingState(c, id, false);
            String addOld = "INSERT OR IGNORE INTO classroom_members(classroom_id,account_id,joined_at) VALUES(?,?,?)";
            try (var s = c.prepareStatement(addOld)) {
                s.setLong(1, id);
                s.setLong(2, room.ownerId());
                s.setLong(3, System.currentTimeMillis());
                s.executeUpdate();
            }
            try (var s = c.prepareStatement("DELETE FROM classroom_members WHERE classroom_id=? AND account_id=?")) {
                s.setLong(1, id);
                s.setLong(2, target);
                s.executeUpdate();
            }
            try (var s = c.prepareStatement("UPDATE classrooms SET owner_id=? WHERE id=?")) {
                s.setLong(1, target);
                s.setLong(2, id);
                s.executeUpdate();
            }
            return true;
        });
    }

    /** Moves a member between two active classes; returns their username to drop old-class sockets. */
    public String transferMember(Database.Account user, long sourceId, long accountId, long targetId)
            throws SQLException {
        return db.transaction(c -> {
            requireAdmin(user);
            if (sourceId == targetId) {
                throw invalid("Lớp nguồn và lớp đích phải khác nhau.");
            }
            var source = ClassroomAccess.room(c, sourceId);
            var target = ClassroomAccess.room(c, targetId);
            ClassroomAccess.requireActive(source);
            ClassroomAccess.requireActive(target);
            if (accountId == source.ownerId() || accountId == target.ownerId()) {
                throw invalid("Không thể chuyển chủ lớp bằng thao tác học viên.");
            }
            if (!isMember(c, sourceId, accountId)) {
                throw invalid("Học viên không thuộc lớp nguồn.");
            }
            if (isMember(c, targetId, accountId)) {
                throw invalid("Học viên đã thuộc lớp đích.");
            }
            String username;
            try (var s = c.prepareStatement("SELECT username FROM accounts WHERE id=? AND status='ACTIVE'")) {
                s.setLong(1, accountId);
                try (var r = s.executeQuery()) {
                    if (!r.next()) {
                        throw invalid("Không tìm thấy học viên.");
                    }
                    username = r.getString(1);
                }
            }
            try (var s = c.prepareStatement("DELETE FROM classroom_members WHERE classroom_id=? AND account_id=?")) {
                s.setLong(1, sourceId);
                s.setLong(2, accountId);
                if (s.executeUpdate() != 1) {
                    throw new SQLException("Transfer source changed");
                }
            }
            try (var s = c.prepareStatement(
                    "INSERT INTO classroom_members(classroom_id,account_id,joined_at) VALUES(?,?,?)")) {
                s.setLong(1, targetId);
                s.setLong(2, accountId);
                s.setLong(3, System.currentTimeMillis());
                s.executeUpdate();
            }
            return username;
        });
    }
}
