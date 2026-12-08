package com.pbl4.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * T3 relay behaviour: cached grants, proactive and fallback revocation, capacity limits, display names (C1),
 * stats endpoint and a multi-room concurrency/deadlock check.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaScalingTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "Strong!23";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.database", () -> Path.of("target", "scaling-" + UUID.randomUUID() + ".db").toString());
        registry.add("app.media.sweep-ms", () -> "300");
        registry.add("app.media.max-per-room", () -> "6");
        registry.add("app.media.max-connections", () -> "40");
    }

    @LocalServerPort int port;
    @Autowired Database db;
    @Autowired AuthService auth;
    @Autowired ClassroomService rooms;
    @MockitoSpyBean MediaTicketService tickets;
    @Autowired MediaWebSocketHandler media;
    @MockitoSpyBean MeetingService meetings;

    private record Fixture(Database.Account owner, long room, List<String> memberTokens, String ownerToken) {}

    private Fixture fixture(String prefix, int members) throws Exception {
        auth.register(new AuthService.Registration(prefix + "owner", "Giảng viên " + prefix, PASSWORD, null));
        var owner = TestAccounts.asTeacher(db, prefix + "owner");
        long room = rooms.create(owner, prefix + " room").id();
        var memberTokens = new ArrayList<String>();
        for (int i = 0; i < members; i++) {
            String name = prefix + "m" + i;
            auth.register(new AuthService.Registration(name, "Nguyễn Văn " + name, PASSWORD, null));
            rooms.add(owner, room, name);
            memberTokens.add(auth.login(new AuthService.Login(name, PASSWORD)).token());
        }
        meetings.setMeeting(owner, room, true);
        String ownerToken = auth.login(new AuthService.Login(prefix + "owner", PASSWORD)).token();
        return new Fixture(owner, room, memberTokens, ownerToken);
    }

    private WsProbe connect(HttpClient client, String token) throws Exception {
        return WsProbe.connect(client, port, tickets.issue(AuthService.tokenHash(token)));
    }

    private static byte[] audio(int sequence) {
        byte[] packet = new byte[645];
        ByteBuffer.wrap(packet).put((byte) 2).putInt(sequence);
        return packet;
    }

    private static long calls(Object spy, String method) {
        return Mockito.mockingDetails(spy).getInvocations().stream()
            .filter(i -> i.getMethod().getName().equals(method)).count();
    }

    @Test
    void relayingAndChatNeverCallPermissionChecksPerRecipient() throws Exception {
        var f = fixture("cache", 5);
        try (var client = HttpClient.newHttpClient()) {
            var probes = new ArrayList<WsProbe>();
            probes.add(connect(client, f.ownerToken()));
            for (String token : f.memberTokens()) {
                probes.add(connect(client, token));
            }
            try {
                for (var probe : probes) {
                    probe.join(f.room());
                }
                long accessBefore = calls(meetings, "mediaAccess");
                long sessionLookupsBefore = calls(tickets, "current");
                var speaker = probes.get(1);
                for (int i = 0; i < 20; i++) {
                    speaker.socket.sendBinary(ByteBuffer.wrap(audio(i)), true).join();
                }
                for (int i = 0; i < 5; i++) {
                    probes.get(i).send("{\"type\":\"chat\",\"text\":\"hello " + i + "\"}");
                    for (var probe : probes) {
                        probe.event("chat");
                    }
                }
                for (int i = 0; i < 20; i++) {
                    assertNotNull(probes.get(2).packets.poll(3, TimeUnit.SECONDS));
                }
                assertEquals(accessBefore, calls(meetings, "mediaAccess"),
                    "relay and chat must reuse the grant cached at join");
                assertEquals(sessionLookupsBefore, calls(tickets, "current"),
                    "relay and chat must not look the session up again");
            } finally {
                probes.forEach(p -> p.socket.abort());
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void proactiveRevocationDisconnectsWithinOneSecond() throws Exception {
        var f = fixture("revoke", 1);
        try (var client = HttpClient.newHttpClient()) {
            var member = connect(client, f.memberTokens().get(0));
            try {
                member.join(f.room());
                rooms.remove(f.owner(), f.room(), db.findAccount("revokem0").id());
                long start = System.nanoTime();
                media.disconnectMember(f.room(), "revokem0");
                assertEquals(1008, member.closed.get(1, TimeUnit.SECONDS));
                assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1000);
            } finally {
                member.socket.abort();
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void fallbackSweepRevokesUnannouncedMembershipAndMeetingChanges() throws Exception {
        var f = fixture("sweep", 2);
        try (var client = HttpClient.newHttpClient()) {
            var removed = connect(client, f.memberTokens().get(0));
            var stays = connect(client, f.memberTokens().get(1));
            try {
                removed.join(f.room());
                stays.join(f.room());
                // Nobody calls disconnectMember: only the scheduled batched sweep (300 ms here) can notice.
                rooms.remove(f.owner(), f.room(), db.findAccount("sweepm0").id());
                assertEquals(1008, removed.closed.get(3, TimeUnit.SECONDS));
                assertFalse(stays.closed.isDone(), "members that kept access must stay connected");
                meetings.setMeeting(f.owner(), f.room(), false);
                assertEquals(4000, stays.closed.get(3, TimeUnit.SECONDS));
            } finally {
                removed.socket.abort();
                stays.socket.abort();
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void fullRoomRejectsExtraMembersWithRoomFullAndOwnerStillJoins() throws Exception {
        var f = fixture("full", 8);
        try (var client = HttpClient.newHttpClient()) {
            var probes = new ArrayList<WsProbe>();
            try {
                var a = connect(client, f.memberTokens().get(0));
                probes.add(a);
                a.join(f.room());
                for (int i = 1; i < 6; i++) {
                    // Together with member 0 this fills the 6 seats of the room.
                    var seated = connect(client, f.memberTokens().get(i));
                    probes.add(seated);
                    seated.join(f.room());
                }
                var extra = connect(client, f.memberTokens().get(6));
                probes.add(extra);
                extra.send("{\"type\":\"join\",\"roomId\":" + f.room() + "}");
                assertEquals("room-full", extra.event("error").path("code").asText());
                assertEquals(1013, extra.closed.get(3, TimeUnit.SECONDS));
                var owner = connect(client, f.ownerToken());
                probes.add(owner);
                owner.join(f.room());
                // A seat frees up when someone leaves: the room is not permanently blocked.
                a.send("{\"type\":\"leave\"}");
                a.event("controls");
                var again = connect(client, f.memberTokens().get(7));
                probes.add(again);
                again.send("{\"type\":\"join\",\"roomId\":" + f.room() + "}");
                // The owner took the freed seat, so the room is still full for members.
                assertEquals(1013, again.closed.get(3, TimeUnit.SECONDS));
            } finally {
                probes.forEach(p -> p.socket.abort());
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void displayNameAppearsInControlsPresenceChatAndHistory() throws Exception {
        var f = fixture("names", 1);
        try (var client = HttpClient.newHttpClient()) {
            var owner = connect(client, f.ownerToken());
            var member = connect(client, f.memberTokens().get(0));
            try {
                owner.join(f.room());
                member.send("{\"type\":\"join\",\"roomId\":" + f.room() + "}");
                assertEquals("Nguyễn Văn namesm0", owner.eventFor("presence", "namesm0").path("displayName").asText());
                JsonNode controls = member.event("controls");
                assertTrue(controls.path("participants").size() >= 1);
                for (var p : controls.path("participants")) {
                    assertFalse(p.path("displayName").asText().isBlank());
                }
                member.send("{\"type\":\"chat\",\"text\":\"xin chào\"}");
                assertEquals("Nguyễn Văn namesm0", owner.eventFor("chat", "namesm0").path("displayName").asText());
            } finally {
                owner.socket.abort();
                member.socket.abort();
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void chatHistoryCarriesDisplayNameOnReconnect() throws Exception {
        var f = fixture("hist", 1);
        try (var client = HttpClient.newHttpClient()) {
            var first = connect(client, f.memberTokens().get(0));
            try {
                first.join(f.room());
                first.send("{\"type\":\"chat\",\"text\":\"lưu lại\"}");
                first.event("chat");
            } finally {
                first.socket.abort();
            }
            var second = connect(client, f.memberTokens().get(0));
            try {
                second.send("{\"type\":\"join\",\"roomId\":" + f.room() + "}");
                var messages = second.event("chat-history").path("messages");
                assertEquals(1, messages.size());
                assertEquals("Nguyễn Văn histm0", messages.get(0).path("displayName").asText());
                assertEquals("histm0", messages.get(0).path("username").asText());
            } finally {
                second.socket.abort();
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    @Test
    void connectionCapRejectsWithServerFull() throws Exception {
        var f = fixture("cap", 1);
        int limit = media.stats().maxConnections();
        try (var client = HttpClient.newHttpClient()) {
            var open = new ArrayList<WsProbe>();
            try {
                while (media.stats().connections() < limit) {
                    open.add(connect(client, f.ownerToken()));
                    Thread.sleep(5);
                }
                var over = connect(client, f.ownerToken());
                open.add(over);
                assertEquals(1013, over.closed.get(3, TimeUnit.SECONDS));
            } finally {
                open.forEach(p -> p.socket.abort());
            }
        }
    }

    @Test
    void statsEndpointIsAdminOnlyAndCountsRelayedPackets() throws Exception {
        var f = fixture("stat", 1);
        auth.register(new AuthService.Registration("statadmin", "Quản trị", PASSWORD, null));
        db.setRole("statadmin", "ADMIN");
        String adminToken = auth.login(new AuthService.Login("statadmin", PASSWORD)).token();
        try (var client = HttpClient.newHttpClient()) {
            var owner = connect(client, f.ownerToken());
            var member = connect(client, f.memberTokens().get(0));
            try {
                owner.join(f.room());
                member.join(f.room());
                long before = media.stats().audioRelayed();
                owner.socket.sendBinary(ByteBuffer.wrap(audio(1)), true).join();
                assertNotNull(member.packets.poll(3, TimeUnit.SECONDS));
                assertTrue(media.stats().audioRelayed() > before);
                var uri = URI.create("http://127.0.0.1:" + port + "/api/admin/media/stats");
                var denied = client.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer "
                    + f.memberTokens().get(0)).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, denied.statusCode());
                var teacherDenied = client.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer "
                    + f.ownerToken()).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(403, teacherDenied.statusCode());
                var ok = client.send(HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + adminToken)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, ok.statusCode());
                var stats = JSON.readTree(ok.body()).path("stats");
                assertTrue(stats.path("connections").asInt() >= 2);
                assertTrue(stats.path("audioRelayed").asLong() >= 1);
                assertTrue(stats.has("screenDropped") && stats.has("maxQueueLength") && stats.has("rooms"));
            } finally {
                owner.socket.abort();
                member.socket.abort();
                meetings.setMeeting(f.owner(), f.room(), false);
                media.endMeeting(f.room());
            }
        }
    }

    /** Three rooms with five clients each talk, chat and rejoin concurrently; a deadlock would hit the timeout. */
    @Test
    void parallelRoomsWithChurnDoNotDeadlockOrLeakAcrossRooms() throws Exception {
        var fixtures = new ArrayList<Fixture>();
        for (int r = 0; r < 3; r++) {
            fixtures.add(fixtureLarge("par" + r));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
            try (var client = HttpClient.newHttpClient()) {
                var all = new ArrayList<List<WsProbe>>();
                for (var f : fixtures) {
                    var group = new ArrayList<WsProbe>();
                    group.add(connect(client, f.ownerToken()));
                    for (String token : f.memberTokens()) {
                        group.add(connect(client, token));
                    }
                    all.add(group);
                }
                try {
                    for (int r = 0; r < 3; r++) {
                        for (var probe : all.get(r)) {
                            probe.join(fixtures.get(r).room());
                        }
                    }
                    var failures = new AtomicInteger();
                    var threads = new ArrayList<Thread>();
                    for (int r = 0; r < 3; r++) {
                        var group = all.get(r);
                        long room = fixtures.get(r).room();
                        for (int i = 0; i < group.size(); i++) {
                            final int index = i;
                            final int base = (r + 1) * 1000;
                            threads.add(Thread.ofPlatform().start(() -> {
                                try {
                                    var probe = group.get(index);
                                    for (int n = 0; n < 40; n++) {
                                        probe.socket.sendBinary(ByteBuffer.wrap(audio(base + n)), true).join();
                                        if (n % 10 == 5) {
                                            probe.send("{\"type\":\"chat\",\"text\":\"c" + n + "\"}");
                                        }
                                        if (index == 4 && n % 13 == 6) {
                                            probe.send("{\"type\":\"leave\"}");
                                            probe.send("{\"type\":\"join\",\"roomId\":" + room + "}");
                                        }
                                        Thread.sleep(5);
                                    }
                                } catch (Exception e) {
                                    failures.incrementAndGet();
                                }
                            }));
                        }
                    }
                    for (var thread : threads) {
                        thread.join();
                    }
                    assertEquals(0, failures.get());
                    for (int r = 0; r < 3; r++) {
                        int bandLow = (r + 1) * 1000;
                        Set<Integer> seen = new HashSet<>();
                        WsProbe observer = all.get(r).get(0);
                        byte[] packet;
                        while ((packet = observer.packets.poll(500, TimeUnit.MILLISECONDS)) != null) {
                            int sequence = ByteBuffer.wrap(packet).getInt(9);
                            assertTrue(sequence >= bandLow && sequence < bandLow + 1000,
                                "room " + r + " received a packet from another room: " + sequence);
                            seen.add(sequence);
                        }
                        assertFalse(seen.isEmpty(), "room " + r + " received no audio");
                    }
                } finally {
                    all.forEach(group -> group.forEach(p -> p.socket.abort()));
                    for (var f : fixtures) {
                        meetings.setMeeting(f.owner(), f.room(), false);
                        media.endMeeting(f.room());
                    }
                }
            }
            return null;
        });
    }

    private Fixture fixtureLarge(String prefix) throws Exception {
        // Owner + 4 members = 5 seats, within the class-wide cap of 6.
        return fixture(prefix, 4);
    }
}
