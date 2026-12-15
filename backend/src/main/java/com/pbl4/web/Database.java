package com.pbl4.web;

import jakarta.annotation.PreDestroy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The single SQLite connection of the server.
 *
 * <p>SQLite allows one writer and a JDBC connection is not thread-safe, so every method that touches
 * {@code connection} is {@code synchronized} on this object. Locks are held only for short statements: no
 * network I/O and no password hashing happen under it, otherwise every request would queue behind it.
 */
@Component
public class Database {
    public record Account(long id, String username, String displayName, String passwordHash, String role) {}

    public record Classroom(long id, String name, int members, boolean owned) {}

    public record AdminUser(long id, String username, String displayName, String role, String status, long createdAt) {}

    public record AdminClassroom(long id, String name, long ownerId, String ownerUsername, String ownerDisplayName,
                                 int members, String status, long createdAt, boolean ownerDisabled) {}

    @FunctionalInterface
    interface Transaction<T> {
        T execute(Connection connection) throws SQLException;
    }

    private final Connection connection;

    /**
     * Runs {@code work} atomically: commit on success, roll back on any SQL or runtime failure.
     * Holding the lock for the whole unit is what lets services check a permission and write in one step.
     */
    synchronized <T> T transaction(Transaction<T> work) throws SQLException {
        connection.setAutoCommit(false);
        try {
            T result = work.execute(connection);
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        } finally {
            connection.setAutoCommit(true);
        }
    }

    public Database(@Value("${app.database}") String path) throws Exception {
        Path target = Path.of(path).toAbsolutePath().normalize();
        Files.createDirectories(target.getParent());
        Connection opened = DriverManager.getConnection("jdbc:sqlite:" + target);
        try {
            try (Statement s = opened.createStatement()) {
                s.execute("PRAGMA foreign_keys=ON");
                s.execute("PRAGMA busy_timeout=5000");
                // WAL lets readers proceed during a write; NORMAL is crash-safe under WAL (may lose only the last commit on power loss).
                s.execute("PRAGMA journal_mode=WAL");
                s.execute("PRAGMA synchronous=NORMAL");
                // Legacy schema must only be imported by an explicit, reviewed migration.
                String legacy = "SELECT name FROM sqlite_master WHERE type='table' AND lower(name) IN ('users','rooms')";
                try (ResultSet rs = s.executeQuery(legacy)) {
                    if (rs.next()) {
                        throw new IllegalStateException(
                            "Legacy database detected. Use a separate web database; do not migrate pbl4.db in place.");
                    }
                }
            }
            opened.setAutoCommit(false);
            try {
                SchemaMigrations.migrate(opened);
                opened.commit();
            } catch (Exception e) {
                opened.rollback();
                throw e;
            }
            opened.setAutoCommit(true);
            connection = opened;
        } catch (Exception e) {
            opened.close();
            throw e;
        }
    }

    public synchronized boolean createStudent(String username, String displayName, String hash) throws SQLException {
        String sql = "INSERT INTO accounts(username,display_name,password_hash,role,created_at) "
            + "VALUES (?,?,?,'STUDENT',?) ON CONFLICT(username) DO NOTHING";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setString(1, username);
            s.setString(2, displayName);
            s.setString(3, hash);
            s.setLong(4, System.currentTimeMillis());
            return s.executeUpdate() == 1;
        }
    }

    /** Only the local operator command calls this; public registration always creates students. */
    public synchronized boolean setRole(String username, String role) throws SQLException {
        if (!List.of("STUDENT", "TEACHER", "ADMIN").contains(role)) {
            throw new IllegalArgumentException("Unsupported role");
        }
        try (PreparedStatement s = connection.prepareStatement(
                "UPDATE accounts SET role=? WHERE username=? AND status='ACTIVE'")) {
            s.setString(1, role);
            s.setString(2, username == null ? "" : username.strip());
            return s.executeUpdate() == 1;
        }
    }

    public synchronized boolean promoteStudentToTeacher(long accountId) throws SQLException {
        String sql = "UPDATE accounts SET role='TEACHER' WHERE id=? AND role='STUDENT' AND status='ACTIVE'";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setLong(1, accountId);
            return s.executeUpdate() == 1;
        }
    }

    /** A teacher who still owns a class cannot be demoted, otherwise the class would have an invalid owner. */
    public synchronized boolean demoteTeacherToStudent(long accountId) throws SQLException {
        String sql = "UPDATE accounts SET role='STUDENT' WHERE id=? AND role='TEACHER' AND status='ACTIVE' "
            + "AND NOT EXISTS(SELECT 1 FROM classrooms WHERE owner_id=accounts.id)";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setLong(1, accountId);
            return s.executeUpdate() == 1;
        }
    }

    /** Returns display labels of classes owned by {@code accountId}, including archived ones. */
    public synchronized List<String> ownedClassroomLabels(long accountId) throws SQLException {
        String sql = "SELECT name,status FROM classrooms WHERE owner_id=? ORDER BY id";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setLong(1, accountId);
            var labels = new ArrayList<String>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    String statusLabel = "ARCHIVED".equals(rs.getString(2)) ? "đã lưu trữ" : "đang hoạt động";
                    labels.add("“" + rs.getString(1) + "” (" + statusLabel + ")");
                }
            }
            return labels;
        }
    }

    private Account account(ResultSet rs) throws SQLException {
        return new Account(rs.getLong("id"), rs.getString("username"), rs.getString("display_name"),
            rs.getString("password_hash"), rs.getString("role"));
    }

    public synchronized Account findAccount(String username) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement(
                "SELECT * FROM accounts WHERE username=? AND status='ACTIVE'")) {
            s.setString(1, username);
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? account(rs) : null;
            }
        }
    }

    /** Stores a login session (token hash only) and prunes expired ones in the same lock. */
    public synchronized void saveSession(String hash, long id, long expiry) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("DELETE FROM sessions WHERE expires_at<=?")) {
            s.setLong(1, System.currentTimeMillis());
            s.executeUpdate();
        }
        try (PreparedStatement s = connection.prepareStatement("INSERT INTO sessions VALUES (?,?,?)")) {
            s.setString(1, hash);
            s.setLong(2, id);
            s.setLong(3, expiry);
            s.executeUpdate();
        }
    }

    public synchronized Account sessionAccount(String hash) throws SQLException {
        String sql = "SELECT a.* FROM accounts a JOIN sessions s ON s.account_id=a.id "
            + "WHERE s.token_hash=? AND s.expires_at>? AND a.status='ACTIVE'";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setString(1, hash);
            s.setLong(2, System.currentTimeMillis());
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? account(rs) : null;
            }
        }
    }

    public synchronized void deleteSession(String hash) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("DELETE FROM sessions WHERE token_hash=?")) {
            s.setString(1, hash);
            s.executeUpdate();
        }
    }

    public synchronized List<Classroom> listClassrooms(long accountId) throws SQLException {
        String sql = "SELECT c.id,c.name,(SELECT count(*) FROM classroom_members cm WHERE cm.classroom_id=c.id) members,"
            + "c.owner_id FROM classrooms c WHERE c.status='ACTIVE' AND (c.owner_id=? OR EXISTS("
            + "SELECT 1 FROM classroom_members m WHERE m.classroom_id=c.id AND m.account_id=?)) ORDER BY c.id";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            s.setLong(1, accountId);
            s.setLong(2, accountId);
            var result = new ArrayList<Classroom>();
            try (ResultSet rs = s.executeQuery()) {
                while (rs.next()) {
                    result.add(new Classroom(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getLong(4) == accountId));
                }
            }
            return result;
        }
    }

    public synchronized List<AdminClassroom> listAdminClassrooms() throws SQLException {
        String sql = "SELECT c.id,c.name,c.owner_id,o.username,o.display_name,"
            + "(SELECT count(*) FROM classroom_members m WHERE m.classroom_id=c.id),c.status,c.created_at,o.status "
            + "FROM classrooms c JOIN accounts o ON o.id=c.owner_id ORDER BY c.id";
        try (PreparedStatement s = connection.prepareStatement(sql); ResultSet rs = s.executeQuery()) {
            var result = new ArrayList<AdminClassroom>();
            while (rs.next()) {
                result.add(new AdminClassroom(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4),
                    rs.getString(5), rs.getInt(6), rs.getString(7), rs.getLong(8), "DISABLED".equals(rs.getString(9))));
            }
            return result;
        }
    }

    /** {@code status} is ALL, ACTIVE or DISABLED (already validated by the caller). */
    public synchronized List<AdminUser> listAdminUsers(String status) throws SQLException {
        String sql = "SELECT id,username,display_name,role,status,created_at FROM accounts "
            + ("ALL".equals(status) ? "" : "WHERE status=? ") + "ORDER BY username COLLATE NOCASE";
        try (PreparedStatement s = connection.prepareStatement(sql)) {
            if (!"ALL".equals(status)) {
                s.setString(1, status);
            }
            try (ResultSet rs = s.executeQuery()) {
                var result = new ArrayList<AdminUser>();
                while (rs.next()) {
                    result.add(new AdminUser(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getLong(6)));
                }
                return result;
            }
        }
    }

    /** Returns {@code [role, status, username]} of any account (also disabled ones), or null. */
    public synchronized String[] accountState(long id) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("SELECT role,status,username FROM accounts WHERE id=?")) {
            s.setLong(1, id);
            try (ResultSet rs = s.executeQuery()) {
                return rs.next() ? new String[] {rs.getString(1), rs.getString(2), rs.getString(3)} : null;
            }
        }
    }

    /** Sets ACTIVE/DISABLED and, when disabling, revokes every session in the same transaction. */
    public void setAccountStatus(long id, boolean active) throws SQLException {
        transaction(c -> {
            try (var s = c.prepareStatement("UPDATE accounts SET status=? WHERE id=?")) {
                s.setString(1, active ? "ACTIVE" : "DISABLED");
                s.setLong(2, id);
                s.executeUpdate();
            }
            if (!active) {
                deleteSessions(c, id);
            }
            return null;
        });
    }

    /** Replaces the password hash and revokes every session of that account. */
    public void resetPasswordHash(long id, String hash) throws SQLException {
        transaction(c -> {
            try (var s = c.prepareStatement("UPDATE accounts SET password_hash=? WHERE id=?")) {
                s.setString(1, hash);
                s.setLong(2, id);
                s.executeUpdate();
            }
            deleteSessions(c, id);
            return null;
        });
    }

    private static void deleteSessions(Connection c, long accountId) throws SQLException {
        try (var s = c.prepareStatement("DELETE FROM sessions WHERE account_id=?")) {
            s.setLong(1, accountId);
            s.executeUpdate();
        }
    }

    @PreDestroy
    public synchronized void close() throws SQLException {
        connection.close();
    }
}
