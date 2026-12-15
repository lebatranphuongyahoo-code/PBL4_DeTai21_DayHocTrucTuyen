package com.pbl4.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Opening a database built by the pre-refactor migrations (schema v7) must keep schema and data intact. */
class SchemaMigrationTest {
    /** The statements the old inline migration ran, in order, to produce schema versions 2..7. */
    private static final List<String> LEGACY_V2_TO_V7 = List.of(
        "CREATE TABLE IF NOT EXISTS classroom_meetings(classroom_id INTEGER PRIMARY KEY REFERENCES classrooms(id) ON DELETE CASCADE, is_open INTEGER NOT NULL DEFAULT 0 CHECK(is_open IN (0,1)))",
        "INSERT OR IGNORE INTO classroom_meetings(classroom_id) SELECT id FROM classrooms",
        "INSERT OR IGNORE INTO schema_versions VALUES(2,strftime('%s','now'))",
        "CREATE TABLE meeting_sessions(id INTEGER PRIMARY KEY, classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, started_at INTEGER NOT NULL, ended_at INTEGER)",
        "CREATE UNIQUE INDEX meeting_sessions_open ON meeting_sessions(classroom_id) WHERE ended_at IS NULL",
        "INSERT INTO schema_versions VALUES(3,strftime('%s','now'))",
        "ALTER TABLE meeting_sessions ADD COLUMN start_uncertain INTEGER NOT NULL DEFAULT 1",
        "CREATE TABLE meeting_connections(id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL REFERENCES meeting_sessions(id) ON DELETE CASCADE, account_id INTEGER NOT NULL REFERENCES accounts(id), joined_at INTEGER NOT NULL, left_at INTEGER, interrupted INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX meeting_connections_session ON meeting_connections(session_id,id)",
        "INSERT INTO schema_versions VALUES(4,strftime('%s','now'))",
        "CREATE TABLE IF NOT EXISTS meeting_microphone_blocks(session_id INTEGER NOT NULL REFERENCES meeting_sessions(id) ON DELETE CASCADE, username TEXT NOT NULL, PRIMARY KEY(session_id,username))",
        "CREATE TABLE IF NOT EXISTS class_messages(id INTEGER PRIMARY KEY, classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, account_id INTEGER NOT NULL REFERENCES accounts(id), body TEXT NOT NULL CHECK(length(body) BETWEEN 1 AND 500), sent_at INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS class_messages_room ON class_messages(classroom_id,id)",
        "CREATE INDEX IF NOT EXISTS meeting_connections_account ON meeting_connections(session_id,account_id,joined_at)",
        "ALTER TABLE meeting_sessions ADD COLUMN owner_seen_at INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE meeting_sessions ADD COLUMN end_reason TEXT",
        "INSERT INTO schema_versions VALUES(5,strftime('%s','now'))",
        "ALTER TABLE class_messages ADD COLUMN session_id INTEGER REFERENCES meeting_sessions(id)",
        "CREATE INDEX class_messages_session ON class_messages(classroom_id,session_id,id)",
        "INSERT INTO schema_versions VALUES(6,strftime('%s','now'))",
        "CREATE TABLE class_activities(id INTEGER PRIMARY KEY, classroom_id INTEGER NOT NULL REFERENCES classrooms(id) ON DELETE CASCADE, title TEXT NOT NULL CHECK(length(title) BETWEEN 2 AND 120), prompt TEXT NOT NULL CHECK(length(prompt) BETWEEN 1 AND 2000), created_at INTEGER NOT NULL)",
        "CREATE INDEX class_activities_room ON class_activities(classroom_id,id)",
        "CREATE TABLE activity_submissions(id INTEGER PRIMARY KEY, activity_id INTEGER NOT NULL REFERENCES class_activities(id) ON DELETE CASCADE, account_id INTEGER NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, answer TEXT NOT NULL CHECK(length(answer) BETWEEN 1 AND 5000), submitted_at INTEGER NOT NULL, score INTEGER CHECK(score BETWEEN 0 AND 10), feedback TEXT, reviewed_at INTEGER, UNIQUE(activity_id,account_id))",
        "CREATE INDEX activity_submissions_activity ON activity_submissions(activity_id,submitted_at)",
        "INSERT INTO schema_versions VALUES(7,strftime('%s','now'))");

    private static String path(String name) {
        return Path.of("target", "migration-" + UUID.randomUUID(), name).toAbsolutePath().toString();
    }

    private static void buildLegacyV7(String path) throws Exception {
        Files.createDirectories(Path.of(path).getParent());
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path); var s = c.createStatement()) {
            s.execute("CREATE TABLE schema_versions(version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL)");
            try (var in = SchemaMigrationTest.class.getResourceAsStream("/db/V001__foundation.sql")) {
                for (String command : new String(in.readAllBytes(), StandardCharsets.UTF_8).split(";")) {
                    if (!command.isBlank()) {
                        s.execute(command);
                    }
                }
            }
            s.executeUpdate("INSERT INTO schema_versions VALUES (1, strftime('%s','now'))");
            for (String sql : LEGACY_V2_TO_V7) {
                s.execute(sql);
            }
            s.execute("INSERT INTO accounts(id,username,display_name,password_hash,role,created_at) VALUES(1,'teacher','Giảng viên','hash','TEACHER',1000)");
            s.execute("INSERT INTO accounts(id,username,display_name,password_hash,role,created_at) VALUES(2,'student','Học viên','hash','STUDENT',1000)");
            s.execute("INSERT INTO classrooms(id,name,owner_id,invite_code,created_at) VALUES(1,'Lớp cũ',1,'ABC123',2000)");
            s.execute("INSERT INTO classroom_meetings(classroom_id,is_open) VALUES(1,1) ON CONFLICT(classroom_id) DO UPDATE SET is_open=1");
            s.execute("INSERT INTO classroom_members VALUES(1,2,2500)");
            s.execute("INSERT INTO meeting_sessions(id,classroom_id,started_at,start_uncertain,owner_seen_at) VALUES(1,1,3000,0,3000)");
            s.execute("INSERT INTO meeting_connections(id,session_id,account_id,joined_at) VALUES(1,1,2,3100)");
            s.execute("INSERT INTO class_messages(id,classroom_id,account_id,body,sent_at,session_id) VALUES(1,1,2,'Xin chào',3200,1)");
            s.execute("INSERT INTO class_activities(id,classroom_id,title,prompt,created_at) VALUES(1,1,'Bài 1','Làm bài',3300)");
            s.execute("INSERT INTO activity_submissions(activity_id,account_id,answer,submitted_at,score) VALUES(1,2,'Đáp án',3400,9)");
        }
    }

    private static Map<String, String> schema(String path) throws Exception {
        var result = new TreeMap<String, String>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
             var s = c.createStatement();
             var r = s.executeQuery("SELECT name,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'")) {
            while (r.next()) {
                result.put(r.getString(1), r.getString(2));
            }
        }
        return result;
    }

    private static List<String> column(String path, String sql) throws Exception {
        var values = new ArrayList<String>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path);
             var s = c.createStatement();
             var r = s.executeQuery(sql)) {
            while (r.next()) {
                values.add(r.getString(1));
            }
        }
        return values;
    }

    @Test
    void legacyV7DatabaseKeepsSchemaAndData() throws Exception {
        String legacy = path("legacy.db");
        buildLegacyV7(legacy);
        var before = schema(legacy);

        new Database(legacy).close();

        var after = schema(legacy);
        before.forEach((name, sql) -> {
            if ("class_activities".equals(name)) {
                assertTrue(after.get(name).contains("due_at INTEGER"), "migration 9 adds due_at to class_activities");
                return;
            }
            assertEquals(sql, after.get(name), "migrations 8-9 must not alter existing object " + name);
        });
        assertEquals(Set.of(
                "classrooms_owner", "join_requests_account", "classroom_members_account",
                "activity_submission_history", "activity_submission_history_lookup",
                "activity_review_history", "activity_review_history_lookup"),
            after.keySet().stream().filter(n -> !before.containsKey(n)).collect(java.util.stream.Collectors.toSet()),
            "migrations 8-9 only add the expected indexes and history tables");
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9"),
            column(legacy, "SELECT version FROM schema_versions ORDER BY version"));
        assertEquals(List.of("Học viên"), column(legacy, "SELECT display_name FROM accounts WHERE id=2"));
        assertEquals(List.of("Lớp cũ"), column(legacy, "SELECT name FROM classrooms"));
        assertEquals(List.of("Xin chào"), column(legacy, "SELECT body FROM class_messages"));
        assertEquals(List.of("Bài 1"), column(legacy, "SELECT title FROM class_activities"));
        assertEquals(List.of("9"), column(legacy, "SELECT score FROM activity_submissions"));
        // Restart cleanup: the meeting that was open when the old process died is closed and flagged.
        assertEquals(List.of("SERVER_RESTART"), column(legacy, "SELECT end_reason FROM meeting_sessions"));
        assertEquals(List.of("1"), column(legacy, "SELECT interrupted FROM meeting_connections"));
        assertEquals(List.of("0"), column(legacy, "SELECT is_open FROM classroom_meetings"));
    }

    @Test
    void freshDatabaseProducesTheSameSchemaAsTheLegacyMigrations() throws Exception {
        String legacy = path("legacy.db");
        buildLegacyV7(legacy);
        String fresh = path("fresh.db");
        new Database(fresh).close();

        new Database(legacy).close();
        assertEquals(schema(legacy), schema(fresh));
        assertFalse(column(fresh, "SELECT version FROM schema_versions").isEmpty());
        assertTrue(column(fresh, "SELECT name FROM sqlite_master WHERE name='activity_submissions'").size() == 1);
    }
}
