package com.pbl4.web;

import static com.pbl4.web.ClassroomAccess.denied;
import static com.pbl4.web.ClassroomAccess.invalid;
import static com.pbl4.web.ClassroomAccess.nullableInt;
import static com.pbl4.web.ClassroomAccess.nullableLong;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * Class activities (assignments) and student submissions.
 *
 * <p>Owner/member checks and the write happen in one {@link Database#transaction}, so a student removed from
 * the class cannot sneak in a submission or a review after the check.
 */
@Service
public class ActivityService {
    public record SubmissionHistoryEntry(long id, String answer, long submittedAt, Integer score, String feedback,
                                         Long reviewedAt, long archivedAt) {}

    public record ReviewHistoryEntry(long id, long submissionSubmittedAt, Integer score, String feedback,
                                     long reviewedAt) {}

    public record ActivitySubmission(long accountId, String username, String displayName, String answer,
                                     Long submittedAt, Integer score, String feedback, Long reviewedAt,
                                     List<SubmissionHistoryEntry> submissionHistory,
                                     List<ReviewHistoryEntry> reviewHistory) {}

    public record ActivityView(long id, String title, String prompt, long createdAt, Long dueAt, int submissionCount,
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
            String sql = "SELECT id,title,prompt,created_at,due_at,"
                + "(SELECT count(*) FROM activity_submissions sub WHERE sub.activity_id=a.id) "
                + "FROM class_activities a WHERE classroom_id=? ORDER BY id DESC";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, roomId);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        long activityId = r.getLong(1);
                        int count = r.getInt(6);
                        ActivitySubmission submission = owned ? null : activitySubmission(c, activityId, user.id());
                        result.add(new ActivityView(activityId, r.getString(2), r.getString(3), r.getLong(4),
                            nullableLong(r, 5), owned ? count : 0, submission));
                    }
                }
            }
            return result;
        });
    }

    public ActivityView createActivity(Database.Account user, long roomId, String title, String prompt)
            throws SQLException {
        return createActivity(user, roomId, title, prompt, null);
    }

    public ActivityView createActivity(Database.Account user, long roomId, String title, String prompt, Long dueAt)
            throws SQLException {
        String cleanTitle = title == null ? "" : title.strip();
        String cleanPrompt = prompt == null ? "" : prompt.strip();
        if (cleanTitle.length() < 2 || cleanTitle.length() > 120) {
            throw invalid("Tiêu đề bài tập cần 2–120 ký tự.");
        }
        if (cleanPrompt.isEmpty() || cleanPrompt.length() > 2000) {
            throw invalid("Nội dung bài tập cần 1–2000 ký tự.");
        }
        long now = System.currentTimeMillis();
        if (dueAt != null && dueAt <= now) {
            throw invalid("Hạn nộp bài tập phải ở thời điểm trong tương lai.");
        }
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            long createdAt = System.currentTimeMillis();
            String sql = "INSERT INTO class_activities(classroom_id,title,prompt,created_at,due_at) VALUES(?,?,?,?,?)";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, roomId);
                s.setString(2, cleanTitle);
                s.setString(3, cleanPrompt);
                s.setLong(4, createdAt);
                if (dueAt == null) {
                    s.setNull(5, Types.INTEGER);
                } else {
                    s.setLong(5, dueAt);
                }
                s.executeUpdate();
            }
            long id = ClassroomAccess.lastInsertId(c);
            return new ActivityView(id, cleanTitle, cleanPrompt, createdAt, dueAt, 0, null);
        });
    }

    /**
     * Submits or updates a student's answer before the deadline. Any previous submission (along with its
     * grade/feedback) is preserved in {@code activity_submission_history}. The owner cannot submit.
     */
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
            Long dueAt = activityDueAt(c, roomId, activityId);
            long now = System.currentTimeMillis();
            if (dueAt != null && now > dueAt) {
                throw new AuthService.Failure(409, "Bài tập đã quá hạn nộp.", Map.of());
            }
            archiveCurrentSubmissionIfPresent(c, activityId, user.id(), now);
            String sql = "INSERT INTO activity_submissions(activity_id,account_id,answer,submitted_at) VALUES(?,?,?,?) "
                + "ON CONFLICT(activity_id,account_id) DO UPDATE SET answer=excluded.answer,"
                + "submitted_at=excluded.submitted_at,score=NULL,feedback=NULL,reviewed_at=NULL";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, activityId);
                s.setLong(2, user.id());
                s.setString(3, clean);
                s.setLong(4, now);
                s.executeUpdate();
            }
            return activitySubmission(c, activityId, user.id());
        });
    }

    /** Owner view: every active member, with their submission and submission/review histories if any. */
    public List<ActivitySubmission> activitySubmissions(Database.Account user, long roomId, long activityId)
            throws SQLException {
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            requireActivity(c, roomId, activityId);
            Map<Long, List<SubmissionHistoryEntry>> subHistory = submissionHistoriesByAccount(c, activityId);
            Map<Long, List<ReviewHistoryEntry>> revHistory = reviewHistoriesByAccount(c, activityId);
            var result = new ArrayList<ActivitySubmission>();
            String sql = "SELECT " + SUBMISSION_COLUMNS + " FROM classroom_members m JOIN accounts a ON a.id=m.account_id "
                + "LEFT JOIN activity_submissions s ON s.activity_id=? AND s.account_id=a.id "
                + "WHERE m.classroom_id=? AND a.status='ACTIVE' ORDER BY a.display_name,a.id";
            try (var s = c.prepareStatement(sql)) {
                s.setLong(1, activityId);
                s.setLong(2, roomId);
                try (var r = s.executeQuery()) {
                    while (r.next()) {
                        long accountId = r.getLong(1);
                        result.add(new ActivitySubmission(accountId, r.getString(2), r.getString(3), r.getString(4),
                            nullableLong(r, 5), nullableInt(r, 6), r.getString(7), nullableLong(r, 8),
                            subHistory.getOrDefault(accountId, List.of()),
                            revHistory.getOrDefault(accountId, List.of())));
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
        String normalizedFeedback = clean.isEmpty() ? null : clean;
        return db.transaction(c -> {
            ClassroomAccess.requireOwner(user, ClassroomAccess.room(c, roomId));
            requireActivity(c, roomId, activityId);
            recordPreviousReviewIfChanged(c, roomId, activityId, accountId, score, normalizedFeedback);
            String sql = "UPDATE activity_submissions SET score=?,feedback=?,reviewed_at=? WHERE activity_id=? AND account_id=? "
                + "AND EXISTS(SELECT 1 FROM classroom_members m JOIN accounts a ON a.id=m.account_id "
                + "WHERE m.classroom_id=? AND m.account_id=? AND a.status='ACTIVE')";
            try (var s = c.prepareStatement(sql)) {
                if (score == null) {
                    s.setNull(1, Types.INTEGER);
                } else {
                    s.setInt(1, score);
                }
                if (normalizedFeedback == null) {
                    s.setNull(2, Types.VARCHAR);
                } else {
                    s.setString(2, normalizedFeedback);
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

    private void archiveCurrentSubmissionIfPresent(Connection c, long activityId, long accountId, long archivedAt)
            throws SQLException {
        String select = "SELECT answer,submitted_at,score,feedback,reviewed_at FROM activity_submissions "
            + "WHERE activity_id=? AND account_id=?";
        try (var s = c.prepareStatement(select)) {
            s.setLong(1, activityId);
            s.setLong(2, accountId);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    return;
                }
                String insert = "INSERT INTO activity_submission_history("
                    + "activity_id,account_id,answer,submitted_at,score,feedback,reviewed_at,archived_at) "
                    + "VALUES(?,?,?,?,?,?,?,?)";
                try (var ins = c.prepareStatement(insert)) {
                    ins.setLong(1, activityId);
                    ins.setLong(2, accountId);
                    ins.setString(3, r.getString(1));
                    ins.setLong(4, r.getLong(2));
                    Integer oldScore = nullableInt(r, 3);
                    if (oldScore == null) {
                        ins.setNull(5, Types.INTEGER);
                    } else {
                        ins.setInt(5, oldScore);
                    }
                    String oldFeedback = r.getString(4);
                    if (oldFeedback == null) {
                        ins.setNull(6, Types.VARCHAR);
                    } else {
                        ins.setString(6, oldFeedback);
                    }
                    Long oldReviewedAt = nullableLong(r, 5);
                    if (oldReviewedAt == null) {
                        ins.setNull(7, Types.INTEGER);
                    } else {
                        ins.setLong(7, oldReviewedAt);
                    }
                    ins.setLong(8, archivedAt);
                    ins.executeUpdate();
                }
            }
        }
    }

    private void recordPreviousReviewIfChanged(Connection c, long roomId, long activityId, long accountId,
                                               Integer nextScore, String nextFeedback) throws SQLException {
        String select = "SELECT s.submitted_at,s.score,s.feedback,s.reviewed_at FROM activity_submissions s "
            + "JOIN classroom_members m ON m.classroom_id=? AND m.account_id=s.account_id "
            + "JOIN accounts a ON a.id=m.account_id AND a.status='ACTIVE' "
            + "WHERE s.activity_id=? AND s.account_id=?";
        try (var s = c.prepareStatement(select)) {
            s.setLong(1, roomId);
            s.setLong(2, activityId);
            s.setLong(3, accountId);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    return;
                }
                Long oldReviewedAt = nullableLong(r, 4);
                Integer oldScore = nullableInt(r, 2);
                String oldFeedback = r.getString(3);
                if (oldReviewedAt == null && oldScore == null && oldFeedback == null) {
                    return;
                }
                if (Objects.equals(oldScore, nextScore) && Objects.equals(oldFeedback, nextFeedback)) {
                    return;
                }
                long reviewedAt = oldReviewedAt != null ? oldReviewedAt : System.currentTimeMillis();
                String insert = "INSERT INTO activity_review_history("
                    + "activity_id,account_id,submission_submitted_at,score,feedback,reviewed_at) VALUES(?,?,?,?,?,?)";
                try (var ins = c.prepareStatement(insert)) {
                    ins.setLong(1, activityId);
                    ins.setLong(2, accountId);
                    ins.setLong(3, r.getLong(1));
                    if (oldScore == null) {
                        ins.setNull(4, Types.INTEGER);
                    } else {
                        ins.setInt(4, oldScore);
                    }
                    if (oldFeedback == null) {
                        ins.setNull(5, Types.VARCHAR);
                    } else {
                        ins.setString(5, oldFeedback);
                    }
                    ins.setLong(6, reviewedAt);
                    ins.executeUpdate();
                }
            }
        }
    }

    private void requireActivity(Connection c, long roomId, long activityId) throws SQLException {
        activityDueAt(c, roomId, activityId);
    }

    private Long activityDueAt(Connection c, long roomId, long activityId) throws SQLException {
        try (var s = c.prepareStatement("SELECT due_at FROM class_activities WHERE id=? AND classroom_id=?")) {
            s.setLong(1, activityId);
            s.setLong(2, roomId);
            try (var r = s.executeQuery()) {
                if (!r.next()) {
                    throw new AuthService.Failure(404, "Không tìm thấy bài tập.", Map.of());
                }
                return nullableLong(r, 1);
            }
        }
    }

    private Map<Long, List<SubmissionHistoryEntry>> submissionHistoriesByAccount(Connection c, long activityId)
            throws SQLException {
        var result = new HashMap<Long, List<SubmissionHistoryEntry>>();
        String sql = "SELECT account_id,id,answer,submitted_at,score,feedback,reviewed_at,archived_at "
            + "FROM activity_submission_history WHERE activity_id=? ORDER BY id DESC";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, activityId);
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    result.computeIfAbsent(r.getLong(1), ignored -> new ArrayList<>())
                        .add(new SubmissionHistoryEntry(r.getLong(2), r.getString(3), r.getLong(4),
                            nullableInt(r, 5), r.getString(6), nullableLong(r, 7), r.getLong(8)));
                }
            }
        }
        return result;
    }

    private Map<Long, List<ReviewHistoryEntry>> reviewHistoriesByAccount(Connection c, long activityId)
            throws SQLException {
        var result = new HashMap<Long, List<ReviewHistoryEntry>>();
        String sql = "SELECT account_id,id,submission_submitted_at,score,feedback,reviewed_at "
            + "FROM activity_review_history WHERE activity_id=? ORDER BY id DESC";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, activityId);
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    result.computeIfAbsent(r.getLong(1), ignored -> new ArrayList<>())
                        .add(new ReviewHistoryEntry(r.getLong(2), r.getLong(3), nullableInt(r, 4), r.getString(5),
                            r.getLong(6)));
                }
            }
        }
        return result;
    }

    private List<SubmissionHistoryEntry> submissionHistory(Connection c, long activityId, long accountId)
            throws SQLException {
        var list = new ArrayList<SubmissionHistoryEntry>();
        String sql = "SELECT id,answer,submitted_at,score,feedback,reviewed_at,archived_at "
            + "FROM activity_submission_history WHERE activity_id=? AND account_id=? ORDER BY id DESC";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, activityId);
            s.setLong(2, accountId);
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    list.add(new SubmissionHistoryEntry(r.getLong(1), r.getString(2), r.getLong(3),
                        nullableInt(r, 4), r.getString(5), nullableLong(r, 6), r.getLong(7)));
                }
            }
        }
        return list;
    }

    private List<ReviewHistoryEntry> reviewHistory(Connection c, long activityId, long accountId) throws SQLException {
        var list = new ArrayList<ReviewHistoryEntry>();
        String sql = "SELECT id,submission_submitted_at,score,feedback,reviewed_at "
            + "FROM activity_review_history WHERE activity_id=? AND account_id=? ORDER BY id DESC";
        try (var s = c.prepareStatement(sql)) {
            s.setLong(1, activityId);
            s.setLong(2, accountId);
            try (var r = s.executeQuery()) {
                while (r.next()) {
                    list.add(new ReviewHistoryEntry(r.getLong(1), r.getLong(2), nullableInt(r, 3), r.getString(4),
                        r.getLong(5)));
                }
            }
        }
        return list;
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
                    r.getLong(5), nullableInt(r, 6), r.getString(7), nullableLong(r, 8),
                    submissionHistory(c, activityId, accountId),
                    reviewHistory(c, activityId, accountId));
            }
        }
    }
}
