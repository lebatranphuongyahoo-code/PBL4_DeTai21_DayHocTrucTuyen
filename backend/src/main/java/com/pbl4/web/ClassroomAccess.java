package com.pbl4.web;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;

/**
 * Shared lookups and permission checks used by every classroom-related service.
 *
 * <p>All methods take the caller's open {@link Connection} so a permission decision and the write it
 * guards run inside the same SQLite transaction (see {@link Database#transaction}). Checking and
 * writing in separate transactions would let a membership change slip in between.
 */
final class ClassroomAccess {
    /** Row of {@code classrooms} joined with the owner's display name. */
    record Room(long id, String name, long ownerId, String owner, String invite, String status) {}

    private ClassroomAccess() {
    }

    static AuthService.Failure denied() {
        return new AuthService.Failure(403, "Bạn không có quyền thực hiện thao tác này.", Map.of());
    }

    static AuthService.Failure invalid(String message) {
        return new AuthService.Failure(400, message, Map.of());
    }

    static void requireAdmin(Database.Account user) {
        if (!"ADMIN".equals(user.role())) {
            throw denied();
        }
    }

    /** Loads a classroom or fails with 404; does not check who is asking. */
    static Room room(Connection c, long id) throws SQLException {
        String sql = "SELECT c.*,a.display_name owner FROM classrooms c JOIN accounts a ON a.id=c.owner_id WHERE c.id=?";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, id);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    throw new AuthService.Failure(404, "Không tìm thấy lớp học.", Map.of());
                }
                return new Room(id, r.getString("name"), r.getLong("owner_id"), r.getString("owner"),
                    r.getString("invite_code"), r.getString("status"));
            }
        }
    }

    static boolean isMember(Connection c, long room, long account) throws SQLException {
        try (var s = c.prepareStatement("SELECT 1 FROM classroom_members WHERE classroom_id=? AND account_id=?")) {
            s.setLong(1, room);
            s.setLong(2, account);
            try (var r = s.executeQuery()) {
                return r.next();
            }
        }
    }

    static void requireActive(Room room) {
        if (!room.status().equals("ACTIVE")) {
            throw invalid("Lớp đã được lưu trữ.");
        }
    }

    /** Only the class owner may act, and only while the class is active. */
    static void requireOwner(Database.Account user, Room room) {
        if (room.ownerId() != user.id()) {
            throw denied();
        }
        requireActive(room);
    }

    static void requireOwnerOrAdmin(Database.Account user, Room room) {
        if (!"ADMIN".equals(user.role()) && room.ownerId() != user.id()) {
            throw denied();
        }
        requireActive(room);
    }

    /** Owner or member of an active class (admins are intentionally not included). */
    static void requireAccess(Connection c, Database.Account user, Room room) throws SQLException {
        requireActive(room);
        if (room.ownerId() != user.id() && !isMember(c, room.id(), user.id())) {
            throw denied();
        }
    }

    static boolean meetingOpen(Connection c, long id) throws SQLException {
        try (var s = c.prepareStatement("SELECT is_open FROM classroom_meetings WHERE classroom_id=?")) {
            s.setLong(1, id);
            try (var r = s.executeQuery()) {
                return r.next() && r.getInt(1) == 1;
            }
        }
    }

    static Long latestMeeting(Connection c, long id) throws SQLException {
        try (var s = c.prepareStatement("SELECT id FROM meeting_sessions WHERE classroom_id=? ORDER BY id DESC LIMIT 1")) {
            s.setLong(1, id);
            try (var r = s.executeQuery()) {
                return r.next() ? r.getLong(1) : null;
            }
        }
    }

    static long lastInsertId(Connection c) throws SQLException {
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT last_insert_rowid()")) {
            r.next();
            return r.getLong(1);
        }
    }

    static Long nullableLong(ResultSet r, int column) throws SQLException {
        long value = r.getLong(column);
        return r.wasNull() ? null : value;
    }

    /** Reads a nullable long via {@code getObject}, as the history queries always did. */
    static Long nullableLongObject(ResultSet r, int column) throws SQLException {
        return r.getObject(column) == null ? null : r.getLong(column);
    }

    static Integer nullableInt(ResultSet r, int column) throws SQLException {
        int value = r.getInt(column);
        return r.wasNull() ? null : value;
    }
}
