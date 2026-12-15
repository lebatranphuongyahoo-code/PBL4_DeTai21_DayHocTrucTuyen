package com.pbl4.web;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

/**
 * Versioned schema migrations for the SQLite database, applied in order 1..9 at startup.
 *
 * <p>Each migration is additive and recorded in {@code schema_versions}. Two steps are deliberately
 * re-run on every start because they are idempotent repairs that older releases always performed:
 * version 2 (meeting rows for every class) and the chat/microphone tables that sit between 4 and 5.
 * After the migrations, {@link #cleanUpAfterRestart} closes anything the previous server process left open.
 */
final class SchemaMigrations {
    @FunctionalInterface
    private interface Step {
        void apply(Statement s) throws Exception;
    }

    /** {@code version == null} marks an unversioned repair step; {@code alwaysRun} steps ignore the recorded version. */
    private record Migration(Integer version, boolean alwaysRun, Step step) {
        static Migration versioned(int version, Step step) {
            return new Migration(version, false, step);
        }

        static Migration versionedAlways(int version, Step step) {
            return new Migration(version, true, step);
        }

        static Migration repair(Step step) {
            return new Migration(null, true, step);
        }
    }

    private static final List<Migration> MIGRATIONS = List.of(
        Migration.versioned(1, SchemaMigrations::v1Foundation),
        Migration.versionedAlways(2, SchemaMigrations::v2ClassroomMeetings),
        Migration.versioned(3, SchemaMigrations::v3MeetingSessions),
        Migration.versioned(4, SchemaMigrations::v4Attendance),
        Migration.repair(SchemaMigrations::ensureChatAndMicrophoneTables),
        Migration.versioned(5, SchemaMigrations::v5OwnerLease),
        Migration.versioned(6, SchemaMigrations::v6ChatSession),
        Migration.versioned(7, SchemaMigrations::v7Activities),
        Migration.versioned(8, SchemaMigrations::v8Indexes),
        Migration.versioned(9, SchemaMigrations::v9ActivityDeadlinesAndHistory));

    private SchemaMigrations() {
    }

    /** Runs pending migrations and the restart cleanup. The caller owns the transaction. */
    static void migrate(Connection connection) throws Exception {
        try (Statement s = connection.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS schema_versions(version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)");
            for (Migration migration : MIGRATIONS) {
                if (migration.alwaysRun() || !isApplied(s, migration.version())) {
                    migration.step().apply(s);
                    if (migration.version() != null) {
                        s.execute("INSERT OR IGNORE INTO schema_versions VALUES(" + migration.version()
                            + ",strftime('%s','now'))");
                    }
                }
            }
            cleanUpAfterRestart(s);
        }
    }

    private static boolean isApplied(Statement s, int version) throws SQLException {
        try (ResultSet rs = s.executeQuery("SELECT version FROM schema_versions WHERE version=" + version)) {
            return rs.next();
        }
    }

    private static void v1Foundation(Statement s) throws Exception {
        try (var input = SchemaMigrations.class.getResourceAsStream("/db/V001__foundation.sql")) {
            if (input == null) {
                throw new IllegalStateException("Migration missing");
            }
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            for (String command : sql.split(";")) {
                if (!command.isBlank()) {
                    s.execute(command);
                }
            }
        }
    }

    private static void v2ClassroomMeetings(Statement s) throws SQLException {
        s.execute("CREATE TABLE IF NOT EXISTS classroom_meetings("
            + "classroom_id INTEGER PRIMARY KEY REFERENCES classrooms(id) ON DELETE CASCADE, "
            + "is_open INTEGER NOT NULL DEFAULT 0 CHECK(is_open IN (0,1)))");
        s.execute("INSERT OR IGNORE INTO classroom_meetings(classroom_id) SELECT id FROM classrooms");
    }

    private static void v3MeetingSessions(Statement s) throws SQLException {
        s.execute("CREATE TABLE meeting_sessions(id INTEGER PRIMARY KEY, "
            + "classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, "
            + "started_at INTEGER NOT NULL, ended_at INTEGER)");
        s.execute("CREATE UNIQUE INDEX meeting_sessions_open ON meeting_sessions(classroom_id) WHERE ended_at IS NULL");
        // Existing open meetings are recorded from migration time, not their unknown original start.
        s.execute("INSERT INTO meeting_sessions(classroom_id,started_at) "
            + "SELECT classroom_id,CAST(strftime('%s','now') AS INTEGER)*1000 FROM classroom_meetings WHERE is_open=1");
    }

    private static void v4Attendance(Statement s) throws SQLException {
        s.execute("ALTER TABLE meeting_sessions ADD COLUMN start_uncertain INTEGER NOT NULL DEFAULT 1");
        s.execute("CREATE TABLE meeting_connections(id INTEGER PRIMARY KEY, "
            + "session_id INTEGER NOT NULL REFERENCES meeting_sessions(id) ON DELETE CASCADE, "
            + "account_id INTEGER NOT NULL REFERENCES accounts(id), joined_at INTEGER NOT NULL, left_at INTEGER, "
            + "interrupted INTEGER NOT NULL DEFAULT 0)");
        s.execute("CREATE INDEX meeting_connections_session ON meeting_connections(session_id,id)");
    }

    /** Idempotent; must run after v4 (indexes reference meeting_connections) and before v6 (alters class_messages). */
    private static void ensureChatAndMicrophoneTables(Statement s) throws SQLException {
        s.execute("CREATE TABLE IF NOT EXISTS meeting_microphone_blocks("
            + "session_id INTEGER NOT NULL REFERENCES meeting_sessions(id) ON DELETE CASCADE, "
            + "username TEXT NOT NULL, PRIMARY KEY(session_id,username))");
        s.execute("CREATE TABLE IF NOT EXISTS class_messages(id INTEGER PRIMARY KEY, "
            + "classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, "
            + "account_id INTEGER NOT NULL REFERENCES accounts(id), "
            + "body TEXT NOT NULL CHECK(length(body) BETWEEN 1 AND 500), sent_at INTEGER NOT NULL)");
        s.execute("CREATE INDEX IF NOT EXISTS class_messages_room ON class_messages(classroom_id,id)");
        s.execute("CREATE INDEX IF NOT EXISTS meeting_connections_account "
            + "ON meeting_connections(session_id,account_id,joined_at)");
    }

    private static void v5OwnerLease(Statement s) throws SQLException {
        s.execute("ALTER TABLE meeting_sessions ADD COLUMN owner_seen_at INTEGER NOT NULL DEFAULT 0");
        s.execute("ALTER TABLE meeting_sessions ADD COLUMN end_reason TEXT");
    }

    private static void v6ChatSession(Statement s) throws SQLException {
        // Older messages have no reliable meeting identity; keep them unassigned.
        s.execute("ALTER TABLE class_messages ADD COLUMN session_id INTEGER REFERENCES meeting_sessions(id)");
        s.execute("CREATE INDEX class_messages_session ON class_messages(classroom_id,session_id,id)");
    }

    private static void v7Activities(Statement s) throws SQLException {
        s.execute("CREATE TABLE class_activities(id INTEGER PRIMARY KEY, "
            + "classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, "
            + "title TEXT NOT NULL CHECK(length(title) BETWEEN 2 AND 120), "
            + "prompt TEXT NOT NULL CHECK(length(prompt) BETWEEN 1 AND 2000), created_at INTEGER NOT NULL)");
        s.execute("CREATE INDEX class_activities_room ON class_activities(classroom_id,id)");
        s.execute("CREATE TABLE activity_submissions(id INTEGER PRIMARY KEY, "
            + "activity_id INTEGER NOT NULL REFERENCES class_activities(id) ON DELETE CASCADE, "
            + "account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, "
            + "answer TEXT NOT NULL CHECK(length(answer) BETWEEN 1 AND 5000), submitted_at INTEGER NOT NULL, "
            + "score INTEGER CHECK(score BETWEEN 0 AND 10), feedback TEXT, reviewed_at INTEGER, "
            + "UNIQUE(activity_id,account_id))");
        s.execute("CREATE INDEX activity_submissions_activity ON activity_submissions(activity_id,submitted_at)");
    }

    private static void v8Indexes(Statement s) throws SQLException {
        s.execute("CREATE INDEX IF NOT EXISTS classrooms_owner ON classrooms(owner_id)");
        s.execute("CREATE INDEX IF NOT EXISTS join_requests_account ON join_requests(account_id,status)");
        s.execute("CREATE INDEX IF NOT EXISTS classroom_members_account ON classroom_members(account_id)");
    }

    private static void v9ActivityDeadlinesAndHistory(Statement s) throws SQLException {
        s.execute("ALTER TABLE class_activities ADD COLUMN due_at INTEGER");
        s.execute("CREATE TABLE activity_submission_history("
            + "id INTEGER PRIMARY KEY, "
            + "activity_id INTEGER NOT NULL REFERENCES class_activities(id) ON DELETE CASCADE, "
            + "account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, "
            + "answer TEXT NOT NULL CHECK(length(answer) BETWEEN 1 AND 5000), "
            + "submitted_at INTEGER NOT NULL, "
            + "score INTEGER CHECK(score BETWEEN 0 AND 10), "
            + "feedback TEXT, "
            + "reviewed_at INTEGER, "
            + "archived_at INTEGER NOT NULL)");
        s.execute("CREATE INDEX activity_submission_history_lookup "
            + "ON activity_submission_history(activity_id,account_id,id DESC)");
        s.execute("CREATE TABLE activity_review_history("
            + "id INTEGER PRIMARY KEY, "
            + "activity_id INTEGER NOT NULL REFERENCES class_activities(id) ON DELETE CASCADE, "
            + "account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, "
            + "submission_submitted_at INTEGER NOT NULL, "
            + "score INTEGER CHECK(score BETWEEN 0 AND 10), "
            + "feedback TEXT, "
            + "reviewed_at INTEGER NOT NULL)");
        s.execute("CREATE INDEX activity_review_history_lookup "
            + "ON activity_review_history(activity_id,account_id,id DESC)");
    }

    /** Open records from the previous server process have an unknown departure time. */
    private static void cleanUpAfterRestart(Statement s) throws SQLException {
        s.execute("UPDATE meeting_connections SET interrupted=1 WHERE left_at IS NULL AND interrupted=0");
        s.execute("UPDATE meeting_sessions SET ended_at=CAST(strftime('%s','now') AS INTEGER)*1000,"
            + "end_reason='SERVER_RESTART' WHERE ended_at IS NULL");
        s.execute("UPDATE classroom_meetings SET is_open=0 WHERE is_open=1");
    }
}
