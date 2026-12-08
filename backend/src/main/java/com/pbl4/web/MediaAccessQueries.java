package com.pbl4.web;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Batched read-only queries for the media relay, so the relay never needs one SQLite transaction per
 * connection or per recipient.
 *
 * <p>Every method runs in a single {@link Database#transaction}. The {@code Database} monitor is a leaf lock:
 * callers must never hold a room lock while calling in here (see the lock ordering in
 * {@link MediaWebSocketHandler}).
 */
@Component
final class MediaAccessQueries {
    private static final int CHUNK = 500;

    /** One live connection as the sweep sees it: its session, its account and the room it joined (0 = none). */
    record Grant(String sessionHash, long accountId, long room) {}

    /** Outcome of re-checking a {@link Grant}; mirrors the failures of {@code MeetingService.mediaAccess}. */
    enum Verdict { VALID, SESSION_GONE, ACCESS_GONE, MEETING_ENDED }

    private final Database db;

    MediaAccessQueries(Database db) {
        this.db = db;
    }

    /**
     * Re-validates all grants with three queries (sessions, rooms+meeting state, memberships) instead of
     * one access check per connection.
     */
    Map<Grant, Verdict> verdicts(Collection<Grant> grants) throws SQLException {
        if (grants.isEmpty()) {
            return Map.of();
        }
        return db.transaction(c -> {
            Set<String> sessions = validSessions(c, grants.stream().map(Grant::sessionHash).distinct().toList());
            Set<Long> roomIds = new LinkedHashSet<>();
            for (Grant grant : grants) {
                if (grant.room() != 0) {
                    roomIds.add(grant.room());
                }
            }
            Map<Long, long[]> rooms = roomStates(c, List.copyOf(roomIds));
            Set<String> members = memberships(c, List.copyOf(roomIds));
            var result = new HashMap<Grant, Verdict>();
            for (Grant grant : grants) {
                result.put(grant, verdict(grant, sessions, rooms, members));
            }
            return result;
        });
    }

    private static Verdict verdict(Grant grant, Set<String> sessions, Map<Long, long[]> rooms, Set<String> members) {
        if (!sessions.contains(grant.sessionHash())) {
            return Verdict.SESSION_GONE;
        }
        if (grant.room() == 0) {
            return Verdict.VALID;
        }
        long[] room = rooms.get(grant.room());
        if (room == null) {
            return Verdict.ACCESS_GONE;
        }
        boolean owner = room[0] == grant.accountId();
        if (!owner && !members.contains(grant.room() + ":" + grant.accountId())) {
            return Verdict.ACCESS_GONE;
        }
        return room[1] == 1 ? Verdict.VALID : Verdict.MEETING_ENDED;
    }

    private static Set<String> validSessions(Connection c, List<String> hashes) throws SQLException {
        var valid = new HashSet<String>();
        for (int from = 0; from < hashes.size(); from += CHUNK) {
            List<String> part = hashes.subList(from, Math.min(hashes.size(), from + CHUNK));
            String sql = "SELECT s.token_hash FROM sessions s JOIN accounts a ON a.id=s.account_id "
                + "WHERE s.expires_at>? AND a.status='ACTIVE' AND s.token_hash IN (" + marks(part.size()) + ")";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, System.currentTimeMillis());
                for (int i = 0; i < part.size(); i++) {
                    s.setString(i + 2, part.get(i));
                }
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        valid.add(r.getString(1));
                    }
                }
            }
        }
        return valid;
    }

    /** Active classrooms only: id to {ownerId, meetingOpen(0/1)}. */
    private static Map<Long, long[]> roomStates(Connection c, List<Long> ids) throws SQLException {
        var rooms = new HashMap<Long, long[]>();
        for (int from = 0; from < ids.size(); from += CHUNK) {
            List<Long> part = ids.subList(from, Math.min(ids.size(), from + CHUNK));
            String sql = "SELECT c.id,c.owner_id,COALESCE(m.is_open,0) FROM classrooms c "
                + "LEFT JOIN classroom_meetings m ON m.classroom_id=c.id "
                + "WHERE c.status='ACTIVE' AND c.id IN (" + marks(part.size()) + ")";
            try (var s = c.prepareStatement(sql)) {
                for (int i = 0; i < part.size(); i++) {
                    s.setLong(i + 1, part.get(i));
                }
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        rooms.put(r.getLong(1), new long[] {r.getLong(2), r.getLong(3)});
                    }
                }
            }
        }
        return rooms;
    }

    /** Keys "roomId:accountId" for every membership of the given rooms. */
    private static Set<String> memberships(Connection c, List<Long> ids) throws SQLException {
        var members = new HashSet<String>();
        for (int from = 0; from < ids.size(); from += CHUNK) {
            List<Long> part = ids.subList(from, Math.min(ids.size(), from + CHUNK));
            String sql = "SELECT classroom_id,account_id FROM classroom_members WHERE classroom_id IN ("
                + marks(part.size()) + ")";
            try (var s = c.prepareStatement(sql)) {
                for (int i = 0; i < part.size(); i++) {
                    s.setLong(i + 1, part.get(i));
                }
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        members.add(r.getLong(1) + ":" + r.getLong(2));
                    }
                }
            }
        }
        return members;
    }

    /** username to display name, used to enrich chat history without touching {@code ChatMessage}. */
    Map<String, String> displayNames(Collection<String> usernames) throws SQLException {
        List<String> names = usernames.stream().distinct().toList();
        if (names.isEmpty()) {
            return Map.of();
        }
        return db.transaction(c -> {
            var result = new HashMap<String, String>();
            for (int from = 0; from < names.size(); from += CHUNK) {
                List<String> part = names.subList(from, Math.min(names.size(), from + CHUNK));
                String sql = "SELECT username,display_name FROM accounts WHERE username IN (" + marks(part.size()) + ")";
                try (var s = c.prepareStatement(sql)) {
                    for (int i = 0; i < part.size(); i++) {
                        s.setString(i + 1, part.get(i));
                    }
                    try (var r = s.executeQuery()) {
                        while (r.next()) {
                            result.put(r.getString(1), r.getString(2));
                        }
                    }
                }
            }
            return result;
        });
    }

    private static String marks(int count) {
        return "?,".repeat(count - 1) + "?";
    }
}
