package com.pbl4.web;

import java.sql.SQLException;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** REST endpoints under {@code /api/rooms}: classes, members, meetings, chat history and activities. */
@RestController
@RequestMapping("/api/rooms")
public class ClassroomController {
    public record Create(String name) {}

    public record Add(String username) {}

    public record Join(String code) {}

    public record Review(boolean approve) {}

    public record Activity(String title, String prompt, Long dueAt) {}

    public record Answer(String answer) {}

    public record ActivityReview(Integer score, String feedback) {}

    private final ClassroomService rooms;
    private final MeetingService meetings;
    private final ActivityService activities;
    private final MediaWebSocketHandler media;

    public ClassroomController(ClassroomService rooms, MeetingService meetings, ActivityService activities,
                               MediaWebSocketHandler media) {
        this.rooms = rooms;
        this.meetings = meetings;
        this.activities = activities;
        this.media = media;
    }

    private Database.Account user(Authentication a) {
        return (Database.Account) a.getPrincipal();
    }

    @PostMapping
    public Map<String, Object> create(Authentication a, @RequestBody Create input) throws SQLException {
        return Map.of("ok", true, "room", rooms.create(user(a), input.name()));
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(Authentication a, @PathVariable long id) throws SQLException {
        return Map.of("ok", true, "room", rooms.detail(user(a), id));
    }

    @GetMapping("/{id}/meetings")
    public Map<String, Object> history(Authentication a, @PathVariable long id,
                                       @RequestParam(defaultValue = "9223372036854775807") long before)
            throws SQLException {
        var account = user(a);
        var history = meetings.history(account, id, before);
        return before == Long.MAX_VALUE
            ? Map.of("ok", true, "meetings", history, "hasLegacyChat", meetings.hasLegacyChat(account, id))
            : Map.of("ok", true, "meetings", history);
    }

    @GetMapping("/{id}/messages")
    public Map<String, Object> messages(Authentication a, @PathVariable long id,
                                        @RequestParam(defaultValue = "-1") long meeting,
                                        @RequestParam(defaultValue = "9223372036854775807") long before)
            throws SQLException {
        return Map.of("ok", true, "messages", meetings.messages(user(a), id, meeting, before));
    }

    @GetMapping("/{id}/activities")
    public Map<String, Object> activities(Authentication a, @PathVariable long id) throws SQLException {
        return Map.of("ok", true, "activities", activities.activities(user(a), id));
    }

    @PostMapping("/{id}/activities")
    public Map<String, Object> createActivity(Authentication a, @PathVariable long id, @RequestBody Activity input)
            throws SQLException {
        return Map.of("ok", true, "activity",
            activities.createActivity(user(a), id, input.title(), input.prompt(), input.dueAt()));
    }

    @PostMapping("/{id}/activities/{activity}/submissions")
    public Map<String, Object> submitActivity(Authentication a, @PathVariable long id, @PathVariable long activity,
                                              @RequestBody Answer input) throws SQLException {
        return Map.of("ok", true, "submission", activities.submitActivity(user(a), id, activity, input.answer()));
    }

    @GetMapping("/{id}/activities/{activity}/submissions")
    public Map<String, Object> activitySubmissions(Authentication a, @PathVariable long id,
                                                   @PathVariable long activity) throws SQLException {
        return Map.of("ok", true, "submissions", activities.activitySubmissions(user(a), id, activity));
    }

    @PostMapping("/{id}/activities/{activity}/submissions/{account}/review")
    public Map<String, Object> reviewActivity(Authentication a, @PathVariable long id, @PathVariable long activity,
                                              @PathVariable long account, @RequestBody ActivityReview input)
            throws SQLException {
        var submission = activities.reviewActivity(user(a), id, activity, account, input.score(), input.feedback());
        return Map.of("ok", true, "submission", submission);
    }

    @PostMapping("/{id}/members")
    public Map<String, Object> add(Authentication a, @PathVariable long id, @RequestBody Add input)
            throws SQLException {
        rooms.add(user(a), id, input.username());
        return Map.of("ok", true);
    }

    /**
     * DB change and socket disconnect happen under the media handler lock so a removed member cannot
     * reconnect between the two steps.
     */
    @DeleteMapping("/{id}/members/{account}")
    public Map<String, Object> remove(Authentication a, @PathVariable long id, @PathVariable long account)
            throws SQLException {
        synchronized (media) {
            String username = rooms.remove(user(a), id, account);
            media.disconnectMember(id, username);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/leave")
    public Map<String, Object> leave(Authentication a, @PathVariable long id) throws SQLException {
        var account = user(a);
        synchronized (media) {
            rooms.leave(account, id);
            media.disconnectMember(id, account.username());
        }
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/meeting/start")
    public Map<String, Object> start(Authentication a, @PathVariable long id) throws SQLException {
        synchronized (media) {
            meetings.setMeeting(user(a), id, true);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/meeting/end")
    public Map<String, Object> end(Authentication a, @PathVariable long id) throws SQLException {
        synchronized (media) {
            meetings.setMeeting(user(a), id, false);
            media.endMeeting(id);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/{id}/archive")
    public Map<String, Object> archive(Authentication a, @PathVariable long id) throws SQLException {
        synchronized (media) {
            rooms.archive(user(a), id);
            media.endMeeting(id);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/join-requests")
    public Map<String, Object> request(Authentication a, @RequestBody Join input) throws SQLException {
        rooms.requestJoin(user(a), input.code());
        return Map.of("ok", true);
    }

    @GetMapping("/join-requests")
    public Map<String, Object> myRequests(Authentication a) throws SQLException {
        return Map.of("ok", true, "joinStatuses", rooms.myRequests(user(a)));
    }

    @GetMapping("/{id}/requests")
    public Map<String, Object> requests(Authentication a, @PathVariable long id) throws SQLException {
        return Map.of("ok", true, "requests", rooms.requests(user(a), id));
    }

    @PostMapping("/{id}/requests/{account}")
    public Map<String, Object> review(Authentication a, @PathVariable long id, @PathVariable long account,
                                      @RequestBody Review input) throws SQLException {
        rooms.review(user(a), id, account, input.approve());
        return Map.of("ok", true);
    }
}
