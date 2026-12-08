package com.pbl4.web;

import static com.pbl4.web.ClassroomAccess.invalid;
import static com.pbl4.web.ClassroomAccess.latestMeeting;
import static com.pbl4.web.ClassroomAccess.meetingOpen;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Meeting lifecycle, attendance history, microphone blocks and in-meeting chat.
 *
 * <p>Every method runs in one {@link Database#transaction} so that "is the meeting still open?" and the
 * write that depends on it cannot be separated by a concurrent end-of-meeting.
 */
@Service
public class MeetingService {
    /** Owner silence longer than this closes the meeting (see {@link #closeAbandonedMeetings}). */
    private static final long OWNER_TIMEOUT_MILLIS = 600_000;
    private static final String MEETING_ENDED_RETRY = "Buổi học đã kết thúc. Chờ chủ lớp bắt đầu buổi mới.";

    public record ConnectionHistory(long id, String username, String displayName, long joinedAt, Long leftAt,
                                    boolean interrupted) {}

    public record MeetingHistory(long id, long startedAt, Long endedAt, boolean startUncertain, String endReason,
                                 List<ConnectionHistory> connections) {}

    public record ChatMessage(long id, String username, String displayName, String text, long sentAt, Long meetingId) {}

    private final Database db;

    public MeetingService(Database db) {
        this.db = db;
    }

    /**
     * Opens or closes the meeting row and its history record. Idempotent: does nothing when the state
     * already matches. Package-private because archive/owner-change flows must close meetings inside their
     * own transaction.
     */
    static void setMeetingState(Connection c, long id, boolean open) throws SQLException {
        if (meetingOpen(c, id) == open) {
            return;
        }
        String upsert = "INSERT INTO classroom_meetings(classroom_id,is_open) VALUES(?,?) "
            + "ON CONFLICT(classroom_id) DO UPDATE SET is_open=excluded.is_open";
        try (var s = c.prepareStatement(upsert)) {
            s.setLong(1, id);
            s.setInt(2, open ? 1 : 0);
            s.executeUpdate();
        }
        String sql = open
            ? "INSERT INTO meeting_sessions(classroom_id,started_at,start_uncertain,owner_seen_at) VALUES(?,?,0,?)"
            : "UPDATE meeting_sessions SET ended_at=?,end_reason='OWNER' WHERE classroom_id=? AND ended_at IS NULL";
        try (var s = c.prepareStatement(sql)) {
            if (open) {
                long now = System.currentTimeMillis();
                s.setLong(1, id);
                s.setLong(2, now);
                s.setLong(3, now);
            } else {
                s.setLong(1, System.currentTimeMillis());
                s.setLong(2, id);
            }
            s.executeUpdate();
        }
    }

    /**
     * Small access query used for every relay operation, including existing sockets. Returns whether
     * the user owns the class; throws when the user has no access or the meeting is not open.
     */
    public boolean mediaAccess(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireAccess(c, user, room);
            if (!meetingOpen(c, id)) {
                throw invalid(MEETING_ENDED_RETRY);
            }
            return room.ownerId() == user.id();
        });
    }

    public void setMeeting(Database.Account user, long id, boolean open) throws SQLException {
        db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, id));
            setMeetingState(c, id, open);
            return null;
        });
    }

    public boolean isMeetingOpen(long id) throws SQLException {
        return db.transaction(c -> meetingOpen(c, id));
    }

    /** Refreshes the owner's "last seen" time; the abandoned-meeting sweep compares against it. */
    public void ownerHeartbeat(Database.Account user, long id) throws SQLException {
        db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, id));
            String sql = "UPDATE meeting_sessions SET owner_seen_at=? WHERE classroom_id=? AND ended_at IS NULL";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, System.currentTimeMillis());
                s.setLong(2, id);
                s.executeUpdate();
            }
            return null;
        });
    }

    /** Closes meetings whose owner has been silent too long and returns their classroom ids. */
    public List<Long> closeAbandonedMeetings(long now) throws SQLException {
        return db.transaction(c -> {
            var expired = new ArrayList<Long>();
            String select = "SELECT classroom_id FROM meeting_sessions WHERE ended_at IS NULL AND owner_seen_at<=?";
            try (var s = c.prepareStatement(select)) {
                s.setLong(1, now - OWNER_TIMEOUT_MILLIS);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        expired.add(r.getLong(1));
                    }
                }
            }
            for (long id : expired) {
                setMeetingState(c, id, false);
                String relabel = "UPDATE meeting_sessions SET ended_at=?,end_reason='OWNER_TIMEOUT' WHERE classroom_id=? "
                    + "AND id=(SELECT MAX(id) FROM meeting_sessions WHERE classroom_id=?)";
                try (var s = c.prepareStatement(relabel)) {
                    s.setLong(1, now);
                    s.setLong(2, id);
                    s.setLong(3, id);
                    s.executeUpdate();
                }
            }
            return expired;
        });
    }

    public Set<String> blockedMicrophones(long id) throws SQLException {
        return db.transaction(c -> {
            var names = new HashSet<String>();
            String sql = "SELECT b.username FROM meeting_microphone_blocks b JOIN meeting_sessions m ON m.id=b.session_id "
                + "WHERE m.classroom_id=? AND m.ended_at IS NULL";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, id);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        names.add(r.getString(1));
                    }
                }
            }
            return names;
        });
    }

    public void blockMicrophone(Database.Account user, long id, String username, boolean blocked) throws SQLException {
        db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, id));
            if (!meetingOpen(c, id)) {
                throw invalid("Buổi học đã kết thúc.");
            }
            String sql = blocked
                ? "INSERT OR IGNORE INTO meeting_microphone_blocks(session_id,username) "
                    + "SELECT id,? FROM meeting_sessions WHERE classroom_id=? AND ended_at IS NULL"
                : "DELETE FROM meeting_microphone_blocks WHERE username=? "
                    + "AND session_id IN (SELECT id FROM meeting_sessions WHERE classroom_id=? AND ended_at IS NULL)";
            try (var s = c.prepareStatement(sql)) {
                s.setString(1, username);
                s.setLong(2, id);
                s.executeUpdate();
            }
            return null;
        });
    }

    /** Records that a user connected to the open meeting; returns the connection id for {@link #leaveHistory}. */
    public long joinHistory(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireAccess(c, user, room);
            if (!meetingOpen(c, id)) {
                throw invalid(MEETING_ENDED_RETRY);
            }
            String sql = "INSERT INTO meeting_connections(session_id,account_id,joined_at) "
                + "SELECT id,?,? FROM meeting_sessions WHERE classroom_id=? AND ended_at IS NULL";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, user.id());
                s.setLong(2, System.currentTimeMillis());
                s.setLong(3, id);
                if (s.executeUpdate() != 1) {
                    throw new SQLException("Open meeting history missing");
                }
            }
            return ClassroomAccess.lastInsertId(c);
        });
    }

    public void leaveHistory(long id) throws SQLException {
        db.transaction(c -> {
            String sql = "UPDATE meeting_connections SET left_at=? WHERE id=? AND left_at IS NULL AND interrupted=0";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, System.currentTimeMillis());
                s.setLong(2, id);
                s.executeUpdate();
            }
            return null;
        });
    }

    public List<MeetingHistory> history(Database.Account user, long id) throws SQLException {
        return history(user, id, Long.MAX_VALUE);
    }

    /** One page (50) of meetings older than {@code before}; attendance lists are shown to the owner only. */
    public List<MeetingHistory> history(Database.Account user, long id, long before) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, id);
            ClassroomAccess.requireAccess(c, user, room);
            boolean owned = room.ownerId() == user.id();
            var result = new ArrayList<MeetingHistory>();
            String sessions = "SELECT id,started_at,ended_at,start_uncertain,end_reason FROM meeting_sessions "
                + "WHERE classroom_id=? AND id<? ORDER BY id DESC LIMIT 50";
            try (var s = c.prepareStatement(sessions)) {
                s.setLong(1, id);
                s.setLong(2, before);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        long session = r.getLong(1);
                        var entries = connections(c, session, owned);
                        result.add(new MeetingHistory(session, r.getLong(2), ClassroomAccess.nullableLongObject(r, 3),
                            r.getInt(4) != 0, r.getString(5), entries));
                    }
                }
            }
            return result;
        });
    }

    private List<ConnectionHistory> connections(Connection c, long session, boolean owned) throws SQLException {
        var entries = new ArrayList<ConnectionHistory>();
        String sql = "SELECT mc.id,a.username,a.display_name,mc.joined_at,mc.left_at,mc.interrupted "
            + "FROM meeting_connections mc JOIN accounts a ON a.id=mc.account_id "
            + "WHERE mc.session_id=? ORDER BY mc.id DESC LIMIT 200";
        try (var q = c.prepareStatement(sql)) {
            q.setLong(1, session);
            if (owned) {
                try (var e = q.executeQuery()) {
                    while (e.next()) {
                        entries.add(new ConnectionHistory(e.getLong(1), e.getString(2), e.getString(3), e.getLong(4),
                            ClassroomAccess.nullableLongObject(e, 5), e.getInt(6) != 0));
                    }
                }
            }
        }
        return entries;
    }

    public ChatMessage postMessage(Database.Account user, long id, String body) throws SQLException {
        return postMessage(user, id, 0, body);
    }

    /** Stores a chat line in the current meeting; {@code session} 0 means "whatever is current". */
    public ChatMessage postMessage(Database.Account user, long id, long session, String body) throws SQLException {
        String clean = body == null ? "" : body.strip();
        if (clean.isEmpty() || clean.length() > 500) {
            throw invalid("Tin nhắn cần 1–500 ký tự.");
        }
        return db.transaction(c -> {
            ClassroomAccess.requireAccess(c, user, ClassroomAccess.room(c, id));
            if (!meetingOpen(c, id)) {
                throw invalid("Buổi học đã kết thúc.");
            }
            Long current = latestMeeting(c, id);
            if (current == null || (session != 0 && session != current)) {
                throw invalid("Buổi học đã kết thúc. Hãy kết nối buổi hiện tại.");
            }
            long now = System.currentTimeMillis();
            String sql = "INSERT INTO class_messages(classroom_id,account_id,body,sent_at,session_id) VALUES(?,?,?,?,?)";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, id);
                s.setLong(2, user.id());
                s.setString(3, clean);
                s.setLong(4, now);
                s.setLong(5, current);
                s.executeUpdate();
            }
            return new ChatMessage(ClassroomAccess.lastInsertId(c), user.username(), user.displayName(), clean, now, current);
        });
    }

    public List<ChatMessage> messages(Database.Account user, long id, long before) throws SQLException {
        return messages(user, id, -1, before);
    }

    /** True when the class still has chat lines from before messages were tied to meetings. */
    public boolean hasLegacyChat(Database.Account user, long id) throws SQLException {
        return db.transaction(c -> {
            ClassroomAccess.requireAccess(c, user, ClassroomAccess.room(c, id));
            String sql = "SELECT 1 FROM class_messages WHERE classroom_id=? AND session_id IS NULL LIMIT 1";
            try (var statement = c.prepareStatement(sql)) {
                statement.setLong(1, id);
                try (var rows = statement.executeQuery()) {
                    return rows.next();
                }
            }
        });
    }

    /**
     * Page of up to 50 messages older than {@code before}. {@code session} -1 = latest meeting,
     * 0 = legacy messages without a meeting, otherwise an explicit meeting id.
     */
    public List<ChatMessage> messages(Database.Account user, long id, long session, long before) throws SQLException {
        return db.transaction(c -> {
            ClassroomAccess.requireAccess(c, user, ClassroomAccess.room(c, id));
            var result = new ArrayList<ChatMessage>();
            Long selected = session == -1 ? latestMeeting(c, id) : session == 0 ? null : session;
            if (session == -1 && selected == null) {
                return result;
            }
            if (selected != null) {
                try (var s = c.prepareStatement("SELECT 1 FROM meeting_sessions WHERE id=? AND classroom_id=?")) {
                    s.setLong(1, selected);
                    s.setLong(2, id);
                    try (var r = s.executeQuery()) {
                        if (!r.next()) {
                            throw new AuthService.Failure(404, "Không tìm thấy buổi học.", Map.of());
                        }
                    }
                }
            }
            String sql = "SELECT m.id,a.username,a.display_name,m.body,m.sent_at FROM class_messages m JOIN accounts a ON a.id=m.account_id "
                + "WHERE m.classroom_id=? AND m.session_id IS ? AND m.id<? ORDER BY m.id DESC LIMIT 50";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, id);
                if (selected == null) {
                    s.setNull(2, Types.INTEGER);
                } else {
                    s.setLong(2, selected);
                }
                s.setLong(3, before);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        result.add(new ChatMessage(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getLong(5), selected));
                    }
                }
            }
            Collections.reverse(result);
            return result;
        });
    }
}
