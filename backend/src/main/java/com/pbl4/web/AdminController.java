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

/** REST endpoints under {@code /api/admin}; role checks live in {@link AdminService}. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    public record CreateRoom(String name, String teacherUsername) {}

    public record RestoreRoom(String name) {}

    public record Owner(String username) {}

    public record Move(long targetRoomId) {}

    private final AdminService admin;
    private final MediaWebSocketHandler media;

    public AdminController(AdminService admin, MediaWebSocketHandler media) {
        this.admin = admin;
        this.media = media;
    }

    private Database.Account user(Authentication a) {
        return (Database.Account) a.getPrincipal();
    }

    @GetMapping("/rooms")
    public Map<String, Object> rooms(Authentication a) throws SQLException {
        return Map.of("ok", true, "rooms", admin.adminClassrooms(user(a)));
    }

    @PostMapping("/rooms")
    public Map<String, Object> createRoom(Authentication a, @RequestBody CreateRoom input) throws SQLException {
        long roomId = admin.createForTeacher(user(a), input.name(), input.teacherUsername());
        return Map.of("ok", true, "roomId", roomId);
    }

    @GetMapping("/rooms/{id}")
    public Map<String, Object> detail(Authentication a, @PathVariable long id) throws SQLException {
        return Map.of("ok", true, "room", admin.adminDetail(user(a), id));
    }

    /**
     * The DB change and the socket disconnect share the handler lock so no one can rejoin the meeting
     * between "closed in DB" and "sockets dropped".
     */
    @PostMapping("/rooms/{id}/archive")
    public Map<String, Object> archive(Authentication a, @PathVariable long id) throws SQLException {
        synchronized (media) {
            admin.archiveAsAdmin(user(a), id);
            media.endMeeting(id);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/rooms/{id}/restore")
    public Map<String, Object> restore(Authentication a, @PathVariable long id,
                                       @RequestBody(required = false) RestoreRoom input) throws SQLException {
        admin.restore(user(a), id, input == null ? null : input.name());
        return Map.of("ok", true);
    }

    @PostMapping("/rooms/{id}/owner")
    public Map<String, Object> owner(Authentication a, @PathVariable long id, @RequestBody Owner input)
            throws SQLException {
        synchronized (media) {
            if (admin.assignOwner(user(a), id, input.username())) {
                media.endMeeting(id);
            }
        }
        return Map.of("ok", true);
    }

    @PostMapping("/rooms/{source}/members/{account}/transfer")
    public Map<String, Object> transfer(Authentication a, @PathVariable long source, @PathVariable long account,
                                        @RequestBody Move input) throws SQLException {
        synchronized (media) {
            String username = admin.transferMember(user(a), source, account, input.targetRoomId());
            media.disconnectMember(source, username);
        }
        return Map.of("ok", true);
    }

    @GetMapping("/users")
    public Map<String, Object> users(Authentication a, @RequestParam(required = false) String status)
            throws SQLException {
        return Map.of("ok", true, "users", admin.adminUsers(user(a), status));
    }

    @PostMapping("/users/{account}/disable")
    public Map<String, Object> disable(Authentication a, @PathVariable long account) throws SQLException {
        media.disconnectAccount(admin.disableAccount(user(a), account));
        return Map.of("ok", true);
    }

    @PostMapping("/users/{account}/enable")
    public Map<String, Object> enable(Authentication a, @PathVariable long account) throws SQLException {
        admin.enableAccount(user(a), account);
        return Map.of("ok", true);
    }

    /** The temporary password is returned once, in this response only. */
    @PostMapping("/users/{account}/reset-password")
    public Map<String, Object> resetPassword(Authentication a, @PathVariable long account) throws SQLException {
        var reset = admin.resetPassword(user(a), account);
        media.disconnectAccount(reset.username());
        return Map.of("ok", true, "temporaryPassword", reset.temporaryPassword());
    }

    @PostMapping("/users/{account}/teacher")
    public Map<String, Object> promoteTeacher(Authentication a, @PathVariable long account) throws SQLException {
        admin.promoteStudentToTeacher(user(a), account);
        return Map.of("ok", true);
    }

    @DeleteMapping("/users/{account}/teacher")
    public Map<String, Object> demoteTeacher(Authentication a, @PathVariable long account) throws SQLException {
        admin.demoteTeacherToStudent(user(a), account);
        return Map.of("ok", true);
    }
}
