package com.pbl4.web;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Registration, login and password change.
 *
 * <p>BCrypt hashing is deliberately done outside {@link Database}'s lock so slow hashing never blocks other
 * requests. Only a SHA-256 hash of the bearer token is stored.
 */
@Service
public class AuthService {
    public record Registration(String username, String displayName, String password, String role) {}

    public record Login(String username, String password) {}

    public record User(String username, String displayName, String role) {}

    public record Session(String token, User user) {}

    /** A business or validation error that maps to an HTTP status and the standard error body. */
    public static class Failure extends RuntimeException {
        public final int status;
        public final Map<String, String> errors;

        public Failure(int status, String message, Map<String, String> errors) {
            super(message);
            this.status = status;
            this.errors = errors;
        }
    }

    private static final String PASSWORD_RULE =
        "Mật khẩu cần ít nhất 8 ký tự, tối đa 72 byte UTF-8, có chữ hoa A–Z, chữ thường a–z, số và ký tự đặc biệt.";

    private final Database db;
    private final LoginAttempts attempts = new LoginAttempts();
    /** Per-IP windows: slow password guessing across many usernames, and mass account creation. */
    private final LoginAttempts loginByIp =
        new LoginAttempts(30, 60_000, "Thử đăng nhập quá nhiều lần. Hãy chờ một phút.");
    private final LoginAttempts registerByIp =
        new LoginAttempts(5, 10 * 60_000, "Đăng ký quá nhiều lần. Hãy thử lại sau ít phút.");
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    /** Compared against when the account does not exist so response time does not reveal valid usernames. */
    private final String dummyHash = encoder.encode("dummy-password-for-timing");
    private final SecureRandom random = new SecureRandom();

    public AuthService(Database db) {
        this.db = db;
    }

    /** Clients only see USER, TEACHER or ADMIN; STUDENT is shown as USER. */
    public static User publicUser(Database.Account a) {
        String role = switch (a.role()) {
            case "ADMIN", "TEACHER" -> a.role();
            default -> "USER";
        };
        return new User(a.username(), a.displayName(), role);
    }

    private String text(String value) {
        return value == null ? "" : value.strip();
    }

    public User register(Registration input) throws SQLException {
        return register(input, null);
    }

    /** {@code clientIp} null skips the per-IP limit (internal callers and tests). */
    public User register(Registration input, String clientIp) throws SQLException {
        if (clientIp != null) {
            registerByIp.check(clientIp);
        }
        String username = text(input.username());
        String displayName = text(input.displayName());
        String password = input.password() == null ? "" : input.password();
        var errors = new LinkedHashMap<String, String>();
        if (!username.matches("[A-Za-z][A-Za-z0-9_]{2,31}")) {
            errors.put("username",
                "Tên tài khoản cần 3–32 ký tự, bắt đầu bằng chữ, chỉ gồm chữ không dấu, số và _.");
        }
        if (displayName.length() < 2 || displayName.length() > 80
                || displayName.codePoints().anyMatch(Character::isISOControl)) {
            errors.put("displayName", "Họ tên cần 2–80 ký tự.");
        }
        if (!strong(password)) {
            errors.put("password", PASSWORD_RULE);
        }
        if (input.role() != null && !input.role().equals("STUDENT")) {
            errors.put("role", "Tài khoản không chọn vai trò. Quyền được xác định theo từng lớp.");
        }
        if (!errors.isEmpty()) {
            throw new Failure(400, "Kiểm tra lại thông tin đăng ký.", errors);
        }
        if (!db.createStudent(username, displayName, encoder.encode(password))) {
            throw new Failure(409, "Tên tài khoản đã tồn tại.", Map.of("username", "Tên tài khoản đã tồn tại."));
        }
        return new User(username, displayName, "USER");
    }

    public Session login(Login input) throws SQLException {
        return login(input, null);
    }

    public Session login(Login input, String clientIp) throws SQLException {
        if (clientIp != null) {
            loginByIp.check(clientIp);
        }
        attempts.check(text(input.username()));
        Database.Account account = db.findAccount(text(input.username()));
        String password = input.password() == null ? "" : input.password();
        boolean matches = password.getBytes(StandardCharsets.UTF_8).length <= 72
            && encoder.matches(password, account == null ? dummyHash : account.passwordHash());
        if (account == null || !matches) {
            throw new Failure(401, "Tên tài khoản hoặc mật khẩu không đúng.", Map.of());
        }
        attempts.success(text(input.username()));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.saveSession(tokenHash(token), account.id(), System.currentTimeMillis() + 8 * 60 * 60 * 1000L);
        return new Session(token, publicUser(account));
    }

    /** Random password that always satisfies {@link #strong}: one of each class plus random filler. */
    static String temporaryPassword(SecureRandom random) {
        String upper = "ABCDEFGHJKLMNPQRSTUVWXYZ", lower = "abcdefghijkmnopqrstuvwxyz", digits = "23456789",
            special = "!@#$%&*?";
        String all = upper + lower + digits + special;
        var chars = new java.util.ArrayList<Character>();
        for (String group : new String[] {upper, lower, digits, special}) {
            chars.add(group.charAt(random.nextInt(group.length())));
        }
        while (chars.size() < 14) {
            chars.add(all.charAt(random.nextInt(all.length())));
        }
        java.util.Collections.shuffle(chars, random);
        var out = new StringBuilder();
        chars.forEach(out::append);
        return out.toString();
    }

    private boolean strong(String password) {
        return !(password.length() < 8
            || password.getBytes(StandardCharsets.UTF_8).length > 72
            || password.codePoints().anyMatch(Character::isISOControl)
            || !password.matches("(?s).*[A-Z].*")
            || !password.matches("(?s).*[a-z].*")
            || !password.matches("(?s).*[0-9].*")
            || password.codePoints().noneMatch(c -> !Character.isLetterOrDigit(c) && !Character.isWhitespace(c)));
    }

    /**
     * Changes the password and revokes every session in one transaction. The update is conditional on the
     * old hash so two concurrent changes cannot both succeed.
     */
    public void changePassword(Database.Account user, String current, String next) throws SQLException {
        if (current == null || current.getBytes(StandardCharsets.UTF_8).length > 72
                || !encoder.matches(current, user.passwordHash())) {
            throw new Failure(400, "Mật khẩu hiện tại không đúng.", Map.of());
        }
        if (next == null || !strong(next)) {
            throw new Failure(400, PASSWORD_RULE, Map.of());
        }
        if (encoder.matches(next, user.passwordHash())) {
            throw new Failure(400, "Mật khẩu mới phải khác mật khẩu hiện tại.", Map.of());
        }
        String hash = encoder.encode(next);
        db.transaction(c -> {
            String update = "UPDATE accounts SET password_hash=? WHERE id=? AND password_hash=? AND status='ACTIVE'";
            try (var q = c.prepareStatement(update)) {
                q.setString(1, hash);
                q.setLong(2, user.id());
                q.setString(3, user.passwordHash());
                if (q.executeUpdate() != 1) {
                    throw new Failure(409, "Tài khoản vừa thay đổi. Hãy đăng nhập lại.", Map.of());
                }
            }
            try (var q = c.prepareStatement("DELETE FROM sessions WHERE account_id=?")) {
                q.setLong(1, user.id());
                q.executeUpdate();
            }
            return null;
        });
    }

    public static String tokenHash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
