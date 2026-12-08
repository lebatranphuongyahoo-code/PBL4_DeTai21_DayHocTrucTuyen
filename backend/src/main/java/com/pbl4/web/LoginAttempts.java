package com.pbl4.web;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded in-memory throttling by key (account name or client IP); no permanent lock.
 *
 * <p>Methods are {@code synchronized} because requests arrive on many threads and the map is a plain
 * {@link HashMap}. The map is capped so an attacker cannot grow it without bound.
 */
final class LoginAttempts {
    private static final int MAX_KEYS = 4096;

    private record Window(long start, int count) {}

    private final Map<String, Window> attempts = new HashMap<>();
    private final int limit;
    private final long windowMillis;
    private final String message;

    /** Per-account login limit: 10 tries per minute. */
    LoginAttempts() {
        this(10, 60_000, "Thử đăng nhập quá nhiều lần. Hãy chờ một phút.");
    }

    LoginAttempts(int limit, long windowMillis, String message) {
        this.limit = limit;
        this.windowMillis = windowMillis;
        this.message = message;
    }

    /** Counts this attempt; throws 429 once {@code limit} tries were made in the window or the table is full. */
    synchronized void check(String key) {
        long now = System.currentTimeMillis();
        attempts.entrySet().removeIf(e -> now - e.getValue().start() > windowMillis);
        String normalized = key.toLowerCase(Locale.ROOT);
        var old = attempts.get(normalized);
        if (old != null && old.count() >= limit || old == null && attempts.size() >= MAX_KEYS) {
            throw new AuthService.Failure(429, message, Map.of());
        }
        attempts.put(normalized, new Window(old == null ? now : old.start(), old == null ? 1 : old.count() + 1));
    }

    synchronized void success(String key) {
        attempts.remove(key.toLowerCase(Locale.ROOT));
    }
}
