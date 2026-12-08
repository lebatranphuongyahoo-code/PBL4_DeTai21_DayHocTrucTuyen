package com.pbl4.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.sql.SQLException;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authentication, session and WebSocket-ticket endpoints under {@code /api}; error mapping is in {@link ApiErrors}. */
@RestController
@RequestMapping("/api")
public class ApiController {
    public record PasswordChange(String currentPassword, String newPassword) {}

    private final AuthService auth;
    private final Database db;
    private final MediaTicketService mediaTickets;
    private final MediaWebSocketHandler media;
    private final boolean trustProxy;
    private final String version;

    public ApiController(AuthService auth, Database db, MediaTicketService mediaTickets,
                         MediaWebSocketHandler media, @Value("${app.trust-proxy:false}") boolean trustProxy,
                         ObjectProvider<BuildProperties> build) {
        this.auth = auth;
        this.db = db;
        this.mediaTickets = mediaTickets;
        this.media = media;
        this.trustProxy = trustProxy;
        var info = build.getIfAvailable();
        this.version = info == null ? "dev" : info.getVersion();
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("ok", true, "service", "classroom-java", "version", version);
    }

    /** X-Forwarded-For is attacker-controlled unless a trusted reverse proxy sets it, hence the opt-in. */
    private String clientIp(HttpServletRequest request) {
        if (trustProxy) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                String first = forwarded.split(",")[0].strip();
                if (!first.isEmpty() && first.length() <= 64) {
                    return first;
                }
            }
        }
        return request.getRemoteAddr();
    }

    @PostMapping("/auth/register")
    public ResponseEntity<?> register(@RequestBody AuthService.Registration input, HttpServletRequest request)
            throws SQLException {
        return ResponseEntity.status(201).body(Map.of("ok", true, "user", auth.register(input, clientIp(request))));
    }

    /** Sets or clears the HttpOnly restore cookie; the cookie only restores a bearer, it never authorizes writes. */
    private void restoreCookie(HttpServletRequest request, HttpServletResponse response, String token, long age) {
        boolean secure = request.isSecure() || "https".equalsIgnoreCase(request.getHeader("X-Forwarded-Proto"));
        var cookie = ResponseCookie.from("pbl4_restore", token)
            .httpOnly(true)
            .secure(secure)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(age)
            .build();
        response.addHeader("Set-Cookie", cookie.toString());
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody AuthService.Login input, HttpServletRequest request,
                                     HttpServletResponse response) throws SQLException {
        var session = auth.login(input, clientIp(request));
        restoreCookie(request, response, session.token(), 8 * 60 * 60);
        return Map.of("ok", true, "user", session.user(), "token", session.token());
    }

    /** Cookie restores a bearer into memory only; it never authorizes modifying APIs. */
    @GetMapping("/auth/session")
    public ResponseEntity<?> restore(@CookieValue(name = "pbl4_restore", required = false) String token)
            throws SQLException {
        var account = token == null || token.length() > 128 ? null : db.sessionAccount(AuthService.tokenHash(token));
        if (account == null) {
            return ResponseEntity.status(401).header("Cache-Control", "no-store")
                .body(Map.of("ok", false, "message", "Phiên đã hết hạn. Hãy đăng nhập lại."));
        }
        return ResponseEntity.ok().header("Cache-Control", "no-store")
            .body(Map.of("ok", true, "user", AuthService.publicUser(account), "token", token));
    }

    @PostMapping("/media/ticket")
    public Map<String, Object> mediaTicket(Authentication identity,
                                           @RequestHeader("Authorization") String authorization) {
        String sessionHash = AuthService.tokenHash(authorization.substring(7));
        return Map.of("ok", true, "ticket", mediaTickets.issue(sessionHash));
    }

    @GetMapping("/me")
    public Map<String, Object> me(Authentication identity) {
        return Map.of("ok", true, "user", AuthService.publicUser((Database.Account) identity.getPrincipal()));
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(@RequestHeader("Authorization") String authorization,
                                      HttpServletRequest request, HttpServletResponse response) throws SQLException {
        String hash = AuthService.tokenHash(authorization.substring(7));
        db.deleteSession(hash);
        media.disconnectSession(hash);
        restoreCookie(request, response, "", 0);
        return Map.of("ok", true);
    }

    @PostMapping("/auth/password")
    public Map<String, Object> password(Authentication identity, @RequestBody PasswordChange input,
                                        HttpServletRequest request, HttpServletResponse response)
            throws SQLException {
        var account = (Database.Account) identity.getPrincipal();
        auth.changePassword(account, input.currentPassword(), input.newPassword());
        media.disconnectAccount(account.username());
        restoreCookie(request, response, "", 0);
        return Map.of("ok", true);
    }

    @GetMapping("/rooms")
    public Map<String, Object> rooms(Authentication identity) throws SQLException {
        return Map.of("ok", true, "rooms", db.listClassrooms(((Database.Account) identity.getPrincipal()).id()));
    }
}
