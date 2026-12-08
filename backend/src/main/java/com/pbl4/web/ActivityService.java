package com.pbl4.web;

import static com.pbl4.web.ClassroomAccess.denied;
import static com.pbl4.web.ClassroomAccess.invalid;
import static com.pbl4.web.ClassroomAccess.nullableInt;
import static com.pbl4.web.ClassroomAccess.nullableLong;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Class activities (assignments) and student submissions.
 *
 * <p>Owner/member checks and the write happen in one {@link Database#transaction}, so a student removed from
 * the class cannot sneak in a submission or a review after the check.
 */
@Service
public class ActivityService {
    public record ActivitySubmission(long accountId, String username, String displayName, String answer,
                                     Long submittedAt, Integer score, String feedback, Long reviewedAt) {}

    public record ActivityView(long id, String title, String prompt, long createdAt, int submissionCount,
                               ActivitySubmission submission) {}

    private static final String SUBMISSION_COLUMNS =
        "a.id,a.username,a.display_name,s.answer,s.submitted_at,s.score,s.feedback,s.reviewed_at";

    private final Database db;

    public ActivityService(Database db) {
        this.db = db;
    }

    /** Owner sees submission counts; a member sees only their own submission. */
    public List<ActivityView> activities(Database.Account user, long roomId) throws SQLException {
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, roomId);
            ClassroomAccess.requireAccess(c, user, room);
            boolean owned = room.ownerId() == user.id();
            var result = new ArrayList<ActivityView>();
            String sql = "SELECT id,title,prompt,created_at,"
                + "(SELECT count(*) FROM activity_submissions sub WHERE sub.activity_id=a.id) "
                + "FROM class_activities a WHERE classroom_id=? ORDER BY id DESC";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, roomId);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        long activityId = r.getLong(1);
                        int count = r.getInt(5);
                        ActivitySubmission submission = owned ? null : activitySubmission(c, activityId, user.id());
                        result.add(new ActivityView(activityId, r.getString(2), r.getString(3), r.getLong(4),
                            owned ? count : 0, submission));
                    }
                }
            }
            return result;
        });
    }

    public ActivityView createActivity(Database.Account user, long roomId, String title, String prompt)
            throws SQLException {
        String cleanTitle = title == null ? "" : title.strip();
        String cleanPrompt = prompt == null ? "" : prompt.strip();
        if (cleanTitle.length() < 2 || cleanTitle.length() > 120) {
            throw invalid("Tiêu đề bài tập cần 2–120 ký tự.");
        }
        if (cleanPrompt.isEmpty() || cleanPrompt.length() > 2000) {
            throw invalid("Nội dung bài tập cần 1–2000 ký tự.");
        }
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            String sql = "INSERT INTO class_activities(classroom_id,title,prompt,created_at) VALUES(?,?,?,?)";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, roomId);
                s.setString(2, cleanTitle);
                s.setString(3, cleanPrompt);
                s.setLong(4, System.currentTimeMillis());
                s.executeUpdate();
            }
            long id = ClassroomAccess.lastInsertId(c);
            return new ActivityView(id, cleanTitle, cleanPrompt, System.currentTimeMillis(), 0, null);
        });
    }

    /** A student's (re)submission resets any earlier score and feedback. The owner cannot submit. */
    public ActivitySubmission submitActivity(Database.Account user, long roomId, long activityId, String answer)
            throws SQLException {
        String clean = answer == null ? "" : answer.strip();
        if (clean.isEmpty() || clean.length() > 5000) {
            throw invalid("Câu trả lời cần 1–5000 ký tự.");
        }
        return db.transaction(c -> {
            var room = ClassroomAccess.room(c, roomId);
            ClassroomAccess.requireAccess(c, user, room);
            if (room.ownerId() == user.id()) {
                throw denied();
            }
            requireActivity(c, roomId, activityId);
            String sql = "INSERT INTO activity_submissions(activity_id,account_id,answer,submitted_at) VALUES(?,?,?,?) "
                + "ON CONFLICT(activity_id,account_id) DO UPDATE SET answer=excluded.answer,"
                + "submitted_at=excluded.submitted_at,score=NULL,feedback=NULL,reviewed_at=NULL";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, activityId);
                s.setLong(2, user.id());
                s.setString(3, clean);
                s.setLong(4, System.currentTimeMillis());
                s.executeUpdate();
            }
            return activitySubmission(c, activityId, user.id());
        });
    }

    /** Owner view: every active member, with their submission if any. */
    public List<ActivitySubmission> activitySubmissions(Database.Account user, long roomId, long activityId)
            throws SQLException {
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            requireActivity(c, roomId, activityId);
            var result = new ArrayList<ActivitySubmission>();
            String sql = "SELECT " + SUBMISSION_COLUMNS + " FROM classroom_members m JOIN accounts a ON a.id=m.account_id "
                + "LEFT JOIN activity_submissions s ON s.activity_id=? AND s.account_id=a.id "
                + "WHERE m.classroom_id=? AND a.status='ACTIVE' ORDER BY a.display_name,a.id";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, activityId);
                s.setLong(2, roomId);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        result.add(new ActivitySubmission(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                            nullableLong(r, 5), nullableInt(r, 6), r.getString(7), nullableLong(r, 8)));
                    }
                }
            }
            return result;
        });
    }

    public ActivitySubmission reviewActivity(Database.Account user, long roomId, long activityId, long accountId,
                                             Integer score, String feedback) throws SQLException {
        String clean = feedback == null ? "" : feedback.strip();
        if (score != null && (score < 0 || score > 10)) {
            throw invalid("Điểm cần nằm trong khoảng 0–10.");
        }
        if (clean.length() > 2000) {
            throw invalid("Nhận xét tối đa 2000 ký tự.");
        }
        if (score == null && clean.isEmpty()) {
            throw invalid("Hãy nhập điểm hoặc nhận xét.");
        }
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            requireActivity(c, roomId, activityId);
            String sql = "UPDATE activity_submissions SET score=?,feedback=?,reviewed_at=? WHERE activity_id=? AND account_id=? "
                + "AND EXISTS(SELECT 1 FROM classroom_members m JOIN accounts a ON a.id=m.account_id "
                + "WHERE m.classroom_id=? AND m.account_id=? AND a.status='ACTIVE')";
            try (var s = c.prepareStatement(sql)) {
                if (score == null) {
                    s.setNull(1, Types.INTEGER);
                } else {
                    s.setInt(1, score);
                }
                if (clean.isEmpty()) {
                    s.setNull(2, Types.VARCHAR);
                } else {
                    s.setString(2, clean);
                }
                s.setLong(3, System.currentTimeMillis());
                s.setLong(4, activityId);
                s.setLong(5, accountId);
                s.setLong(6, roomId);
                s.setLong(7, accountId);
                if (s.executeUpdate() != 1) {
                    throw invalid("Học viên chưa nộp bài hoặc không còn trong lớp.");
                }
            }
            return activitySubmission(c, activityId, accountId);
        });
    }

    private void requireActivity(Connection c, long roomId, long activityId) throws SQLException {
        try (var s = c.prepareStatement("SELECT 1 FROM class_activities WHERE id=? AND classroom_id=?")) {
            s.setLong(1, activityId);
            s.setLong(2, roomId);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    throw new AuthService.Failure(404, "Không tìm thấy bài tập.", Map.of());
                }
            }
        }
    }

    private ActivitySubmission activitySubmission(Connection c, long activityId, long accountId) throws SQLException {
        String sql = "SELECT " + SUBMISSION_COLUMNS + " FROM activity_submissions s JOIN accounts a ON a.id=s.account_id "
            + "WHERE s.activity_id=? AND s.account_id=?";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, activityId);
            s.setLong(2, accountId);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    return null;
                }
                return new ActivitySubmission(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                    r.getLong(5), nullableInt(r, 6), r.getString(7), nullableLong(r, 8));
            }
        }
    }
}
