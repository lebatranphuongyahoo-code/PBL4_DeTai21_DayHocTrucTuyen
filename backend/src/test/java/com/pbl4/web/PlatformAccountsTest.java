package com.pbl4.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Admin account management (C2), per-IP throttling, error mapping, health, security headers and WAL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class PlatformAccountsTest {
    private static final String PASSWORD = "Strong!23";
    private static final ObjectMapper JSON = new ObjectMapper();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        String path = Files.createTempDirectory("pbl4-platform-").resolve("platform.db").toString();
        registry.add("app.database", () -> path);
    }

    @Autowired MockMvc mvc;
    @Autowired Database db;
    @Autowired AuthService auth;
    @Autowired ClassroomService rooms;
    @Autowired MeetingService meetings;
    @MockitoSpyBean MediaWebSocketHandler media;

    private void register(String... names) throws Exception {
        for (String n : names) {
            auth.register(new AuthService.Registration(n, "Name " + n, PASSWORD, null));
        }
    }

    private String token(String username) throws Exception {
        return "Bearer " + auth.login(new AuthService.Login(username, PASSWORD)).token();
    }

    private long id(String username) throws Exception {
        return db.findAccount(username).id();
    }

    private static RequestPostProcessor ip(String address) {
        return r -> {
            r.setRemoteAddr(address);
            return r;
        };
    }

    private JsonNode body(org.springframework.test.web.servlet.ResultActions r) throws Exception {
        return JSON.readTree(r.andReturn().getResponse().getContentAsString());
    }

    @Test
    void onlyAdminCanManageAccountsAndAdminsAreProtected() throws Exception {
        register("c2admin", "c2admin2", "c2teacher", "c2student");
        db.setRole("c2admin", "ADMIN");
        db.setRole("c2admin2", "ADMIN");
        TestAccounts.asTeacher(db, "c2teacher");
        String admin = token("c2admin"), teacher = token("c2teacher"), student = token("c2student");
        long studentId = id("c2student");

        for (String path : new String[] {"disable", "enable", "reset-password"}) {
            mvc.perform(post("/api/admin/users/" + studentId + "/" + path).header("Authorization", teacher))
                .andExpect(status().isForbidden());
            mvc.perform(post("/api/admin/users/" + studentId + "/" + path).header("Authorization", student))
                .andExpect(status().isForbidden());
            mvc.perform(post("/api/admin/users/" + studentId + "/" + path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/admin/users?status=ALL").header("Authorization", student)).andExpect(status().isForbidden());

        for (String path : new String[] {"disable", "enable", "reset-password"}) {
            mvc.perform(post("/api/admin/users/" + id("c2admin") + "/" + path).header("Authorization", admin))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.ok").value(false));
            mvc.perform(post("/api/admin/users/" + id("c2admin2") + "/" + path).header("Authorization", admin))
                .andExpect(status().isConflict());
            mvc.perform(post("/api/admin/users/999999/" + path).header("Authorization", admin))
                .andExpect(status().isNotFound());
        }
        assertEquals("ACTIVE", db.accountState(id("c2admin2"))[1]);
    }

    @Test
    void disabledAccountCannotLoginUsesSameErrorAndIsDroppedFromMedia() throws Exception {
        register("c2admin3", "victim");
        db.setRole("c2admin3", "ADMIN");
        String admin = token("c2admin3"), victim = token("victim");
        long victimId = id("victim");

        mvc.perform(post("/api/admin/users/" + victimId + "/disable").header("Authorization", admin))
            .andExpect(status().isOk());
        verify(media).disconnectAccount("victim");
        mvc.perform(get("/api/me").header("Authorization", victim)).andExpect(status().isUnauthorized());

        String wrong = "{\"username\":\"victim\",\"password\":\"Wrong!234\"}";
        String disabledLogin = "{\"username\":\"victim\",\"password\":\"" + PASSWORD + "\"}";
        String wrongBody = mvc.perform(post("/api/auth/login").contentType("application/json").content(wrong))
            .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        String disabledBody = mvc.perform(post("/api/auth/login").contentType("application/json").content(disabledLogin))
            .andExpect(status().isUnauthorized()).andReturn().getResponse().getContentAsString();
        assertEquals(wrongBody, disabledBody, "A disabled account must look exactly like a wrong password");

        var disabledList = body(mvc.perform(get("/api/admin/users?status=DISABLED").header("Authorization", admin)));
        assertTrue(disabledList.get("users").findValuesAsText("username").contains("victim"));
        disabledList.get("users").forEach(u -> assertEquals("DISABLED", u.get("status").asText()));
        var active = body(mvc.perform(get("/api/admin/users?status=ACTIVE").header("Authorization", admin)));
        assertTrue(active.get("users").findValuesAsText("username").stream().noneMatch("victim"::equals));
        var all = body(mvc.perform(get("/api/admin/users").header("Authorization", admin)));
        assertTrue(all.get("users").findValuesAsText("username").contains("victim"));
        mvc.perform(get("/api/admin/users?status=BOGUS").header("Authorization", admin)).andExpect(status().isBadRequest());

        mvc.perform(post("/api/admin/users/" + victimId + "/enable").header("Authorization", admin))
            .andExpect(status().isOk());
        mvc.perform(post("/api/auth/login").contentType("application/json").content(disabledLogin))
            .andExpect(status().isOk());
    }

    @Test
    void disablingAClassOwnerFlagsTheirClassroomsForAdmin() throws Exception {
        register("c2admin4", "c2owner");
        db.setRole("c2admin4", "ADMIN");
        var owner = TestAccounts.asTeacher(db, "c2owner");
        long room = rooms.create(owner, "Owner disabled class").id();
        String admin = token("c2admin4");
        mvc.perform(get("/api/admin/rooms").header("Authorization", admin))
            .andExpect(jsonPath("$.rooms[?(@.id==" + room + ")].ownerDisabled").value(false));
        mvc.perform(post("/api/admin/users/" + owner.id() + "/disable").header("Authorization", admin))
            .andExpect(status().isOk());
        mvc.perform(get("/api/admin/rooms").header("Authorization", admin))
            .andExpect(jsonPath("$.rooms[?(@.id==" + room + ")].ownerDisabled").value(true));
    }

    @Test
    void resetPasswordGivesOneStrongTemporaryPasswordAndRevokesSessions() throws Exception {
        register("c2admin5", "forgetful");
        db.setRole("c2admin5", "ADMIN");
        String admin = token("c2admin5"), old = token("forgetful");
        long accountId = id("forgetful");

        var reply = body(mvc.perform(post("/api/admin/users/" + accountId + "/reset-password")
                .header("Authorization", admin)).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true)));
        String temporary = reply.get("temporaryPassword").asText();
        assertTrue(temporary.length() >= 12 && temporary.matches(".*[A-Z].*") && temporary.matches(".*[a-z].*")
            && temporary.matches(".*[0-9].*") && temporary.matches(".*[^A-Za-z0-9].*"), temporary);
        verify(media).disconnectAccount("forgetful");

        mvc.perform(get("/api/me").header("Authorization", old)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType("application/json")
                .content("{\"username\":\"forgetful\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login").contentType("application/json")
                .content("{\"username\":\"forgetful\",\"password\":\"" + temporary + "\"}"))
            .andExpect(status().isOk());
        String second = body(mvc.perform(post("/api/admin/users/" + accountId + "/reset-password")
            .header("Authorization", admin))).get("temporaryPassword").asText();
        assertNotEquals(temporary, second);
    }

    @Test
    void temporaryPasswordsAlwaysSatisfyThePasswordRule() {
        var random = new java.security.SecureRandom();
        for (int i = 0; i < 200; i++) {
            String p = AuthService.temporaryPassword(random);
            assertTrue(p.length() >= 8 && p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72
                && p.matches(".*[A-Z].*") && p.matches(".*[a-z].*") && p.matches(".*[0-9].*")
                && p.matches(".*[^A-Za-z0-9].*"), p);
        }
    }

    @Test
    void registrationIsThrottledPerIpAndForwardedHeaderIsIgnoredByDefault() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/auth/register").with(ip("10.1.0.1")).header("X-Forwarded-For", "9.9.9." + i)
                    .contentType("application/json")
                    .content("{\"username\":\"burst" + i + "\",\"displayName\":\"Burst\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/auth/register").with(ip("10.1.0.1")).header("X-Forwarded-For", "9.9.9.99")
                .contentType("application/json")
                .content("{\"username\":\"burst6\",\"displayName\":\"Burst\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.ok").value(false));
        mvc.perform(post("/api/auth/register").with(ip("10.1.0.2")).contentType("application/json")
                .content("{\"username\":\"burst7\",\"displayName\":\"Other\",\"password\":\"" + PASSWORD + "\"}"))
            .andExpect(status().isCreated());
    }

    @Test
    void loginIsThrottledPerIpAcrossUsernames() throws Exception {
        // A >72-byte password is rejected before BCrypt, keeping this test fast.
        String longPassword = "x".repeat(80);
        for (int i = 0; i < 30; i++) {
            mvc.perform(post("/api/auth/login").with(ip("10.2.0.1")).contentType("application/json")
                    .content("{\"username\":\"nobody" + i + "\",\"password\":\"" + longPassword + "\"}"))
                .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/auth/login").with(ip("10.2.0.1")).contentType("application/json")
                .content("{\"username\":\"nobody-new\",\"password\":\"" + longPassword + "\"}"))
            .andExpect(status().isTooManyRequests());
        mvc.perform(post("/api/auth/login").with(ip("10.2.0.2")).contentType("application/json")
                .content("{\"username\":\"nobody-new\",\"password\":\"" + longPassword + "\"}"))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void ipThrottleExpiresAfterItsWindow() throws Exception {
        var attempts = new LoginAttempts(2, 50, "limit");
        attempts.check("1.1.1.1");
        attempts.check("1.1.1.1");
        assertEquals(429, assertThrows(AuthService.Failure.class, () -> attempts.check("1.1.1.1")).status);
        Thread.sleep(80);
        attempts.check("1.1.1.1");
    }

    @Test
    void ipThrottleTableIsBounded() {
        var attempts = new LoginAttempts(2, 60_000, "limit");
        for (int i = 0; i < 4096; i++) {
            attempts.check("filler-" + i);
        }
        assertEquals(429, assertThrows(AuthService.Failure.class, () -> attempts.check("brand-new")).status);
        attempts.check("filler-0");
    }

    @Test
    void errorsAreJsonAndNeverLeakDetails() throws Exception {
        var sql = new ApiErrors().database(new SQLException("[SQLITE_BUSY] secret path C:/x.db"));
        assertEquals(503, sql.getStatusCode().value());
        assertEquals(java.util.Map.of("ok", false, "message", "Hệ thống đang bận, hãy thử lại."), sql.getBody());

        register("c2typed");
        mvc.perform(get("/api/rooms/abc/messages").header("Authorization", token("c2typed")))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.ok").value(false))
            .andExpect(jsonPath("$.message").isString());
    }

    @Test
    void healthReportsVersionWithoutPhaseAndSecurityHeadersAreSet() throws Exception {
        mvc.perform(get("/api/health")).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true))
            .andExpect(jsonPath("$.service").value("classroom-java")).andExpect(jsonPath("$.version").isString())
            .andExpect(jsonPath("$.phase").doesNotExist())
            .andExpect(header().string("Content-Security-Policy", SecurityConfig.CSP))
            .andExpect(header().string("Referrer-Policy", "same-origin"))
            .andExpect(header().string("Permissions-Policy", "microphone=(self), display-capture=(self)"));
        assertTrue(SecurityConfig.CSP.contains("img-src 'self' blob: data:")
            && SecurityConfig.CSP.contains("connect-src 'self' ws: wss:") && SecurityConfig.CSP.contains("font-src 'self'"));
    }

    @Test
    void walIsEnabledAndRestMessagesCarryDisplayName() throws Exception {
        assertEquals("wal", db.transaction(c -> {
            try (var s = c.createStatement(); var r = s.executeQuery("PRAGMA journal_mode")) {
                return r.next() ? r.getString(1) : null;
            }
        }));
        register("c2chatowner", "c2chatmember");
        var owner = TestAccounts.asTeacher(db, "c2chatowner");
        long room = rooms.create(owner, "Chat names").id();
        rooms.add(owner, room, "c2chatmember");
        meetings.setMeeting(owner, room, true);
        meetings.postMessage(db.findAccount("c2chatmember"), room, "Xin chào");
        mvc.perform(get("/api/rooms/" + room + "/messages").header("Authorization", token("c2chatowner")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.messages[0].username").value("c2chatmember"))
            .andExpect(jsonPath("$.messages[0].displayName").value("Name c2chatmember"));
        assertFalse(meetings.messages(owner, room, Long.MAX_VALUE).isEmpty());
    }

    @Test
    void splitStylesheetsAreServedWithoutLogin() throws Exception {
        // styles.css @imports styles/*.css; a 401 here leaves the whole UI unstyled (found in T8 QA).
        mvc.perform(get("/styles/base.css"))
            .andExpect(r -> org.assertj.core.api.Assertions.assertThat(r.getResponse().getStatus()).isNotIn(401, 403));
    }
}
