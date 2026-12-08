package com.pbl4.web;

import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only runtime counters of the media relay, used to read load without attaching a profiler. */
@RestController
public class MediaStatsController {
    private final MediaWebSocketHandler media;

    public MediaStatsController(MediaWebSocketHandler media) {
        this.media = media;
    }

    @GetMapping("/api/admin/media/stats")
    public Map<String, Object> stats(Authentication authentication) {
        ClassroomAccess.requireAdmin((Database.Account) authentication.getPrincipal());
        return Map.of("ok", true, "stats", media.stats());
    }
}
