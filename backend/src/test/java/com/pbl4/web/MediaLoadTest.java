package com.pbl4.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Relay load measurement (T3 item 9). Excluded from {@code mvn verify}; run with
 * {@code mvn -f backend/pom.xml test -Dgroups=load -DexcludedGroups=none -Dtest=MediaLoadTest}.
 *
 * <p>Each scenario: R rooms x N peers (real WebSockets), K audio senders per room at 50 packets/s (645 bytes)
 * and the owner sharing a 60 KB screen frame at 5 fps. Every packet carries {@code System.nanoTime()} of the
 * sender; clients run in the same JVM, so receive time minus that stamp is the relay latency.
 * Scenarios come from {@code -Dload.scenarios=R:N:K,...} (default {@code 1:10:1,1:30:1,1:30:3,1:60:3,3:20:1}).
 */
@Tag("load")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaLoadTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "Strong!23";
    private static final int SCREEN_BYTES = 60_000;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.database", () -> Path.of("target", "load-" + UUID.randomUUID() + ".db").toString());
        registry.add("app.media.max-per-room", () -> "64");
        registry.add("app.media.max-connections", () -> "256");
    }

    @LocalServerPort int port;
    @Autowired Database db;
    @Autowired AuthService auth;
    @Autowired ClassroomService rooms;
    @Autowired MeetingService meetings;
    @Autowired MediaTicketService tickets;
    @Autowired MediaWebSocketHandler media;

    private int prefixes;

    @Test
    void measureRelay() throws Exception {
        String spec = System.getProperty("load.scenarios", "1:10:1,1:30:1,1:30:3,1:60:3,3:20:1");
        int seconds = Integer.getInteger("load.seconds", 10);
        auth.register(new AuthService.Registration("loadadmin", "Load admin", PASSWORD, null));
        db.setRole("loadadmin", "ADMIN");
        String adminToken = auth.login(new AuthService.Login("loadadmin", PASSWORD)).token();
        var rows = new ArrayList<String>();
        rows.add("| Phòng x người | K audio/phòng | Gói audio nhận | p50 audio (ms) | p95 audio (ms) | p99 audio (ms)"
            + " | Khung màn hình nhận | p95 màn hình (ms) | audio drop | screen drop | maxQueue | CPU tiến trình (%) | Heap (MB) |");
        rows.add("|---|---|---|---|---|---|---|---|---|---|---|---|---|");
        for (String s : spec.split(",")) {
            String[] p = s.trim().split(":");
            rows.add(run(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]), seconds, adminToken));
        }
        System.out.println("\n==== MEDIA LOAD RESULTS (" + seconds + " s per scenario) ====");
        rows.forEach(System.out::println);
    }

    private record Room(Database.Account owner, long id, List<String> tokens) {}

    private Room room(int peers) throws Exception {
        String prefix = "ld" + (prefixes++) + "x";
        auth.register(new AuthService.Registration(prefix + "o", "Giảng viên " + prefix, PASSWORD, null));
        var owner = TestAccounts.asTeacher(db, prefix + "o");
        long id = rooms.create(owner, prefix + " room").id();
        var tokens = new ArrayList<String>();
        tokens.add(auth.login(new AuthService.Login(prefix + "o", PASSWORD)).token());
        for (int i = 1; i < peers; i++) {
            String name = prefix + "m" + i;
            auth.register(new AuthService.Registration(name, "Sinh viên " + name, PASSWORD, null));
            rooms.add(owner, id, name);
            tokens.add(auth.login(new AuthService.Login(name, PASSWORD)).token());
        }
        meetings.setMeeting(owner, id, true);
        return new Room(owner, id, tokens);
    }

    private String run(int roomCount, int peers, int speakers, int seconds, String adminToken) throws Exception {
        var audioLatency = new ConcurrentLinkedQueue<Long>();
        var screenLatency = new ConcurrentLinkedQueue<Long>();
        var fixtures = new ArrayList<Room>();
        for (int r = 0; r < roomCount; r++) {
            fixtures.add(room(peers));
        }
        try (var client = HttpClient.newHttpClient()) {
            JsonNode before = stats(client, adminToken);
            var groups = new ArrayList<List<WsProbe>>();
            for (var f : fixtures) {
                var group = new ArrayList<WsProbe>();
                for (String token : f.tokens()) {
                    var probe = WsProbe.connect(client, port, tickets.issue(AuthService.tokenHash(token)));
                    probe.join(f.id());
                    probe.onPacket = packet -> {
                        long now = System.nanoTime();
                        if (packet[0] == 2 && packet.length == 653) {
                            audioLatency.add(now - ByteBuffer.wrap(packet).getLong(9));
                        } else if (packet[0] == 1 && packet.length >= 9) {
                            screenLatency.add(now - ByteBuffer.wrap(packet).getLong(1));
                        }
                    };
                    group.add(probe);
                }
                group.get(0).send("{\"type\":\"screen-start\"}");
                groups.add(group);
            }
            Thread.sleep(500);
            var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            long cpuStart = os.getProcessCpuTime();
            long wallStart = System.nanoTime();
            long end = wallStart + seconds * 1_000_000_000L;
            var sendErrors = new AtomicLong();
            var threads = new ArrayList<Thread>();
            for (var group : groups) {
                // Speakers are peers 1..K; peer 0 (owner) only presents, so no socket has two sender threads
                // (java.net.http.WebSocket rejects overlapping sends with "Send pending").
                for (int k = 1; k <= speakers && k < group.size(); k++) {
                    var speaker = group.get(k);
                    threads.add(Thread.ofPlatform().start(() -> pace(end, 20_000_000L, sendErrors, () -> {
                        byte[] packet = new byte[645];
                        ByteBuffer.wrap(packet).put((byte) 2).putLong(System.nanoTime());
                        speaker.socket.sendBinary(ByteBuffer.wrap(packet), true).join();
                    })));
                }
                var presenter = group.get(0);
                threads.add(Thread.ofPlatform().start(() -> pace(end, 200_000_000L, sendErrors, () -> {
                    byte[] frame = new byte[SCREEN_BYTES];
                    ByteBuffer.wrap(frame).put((byte) 1).putLong(System.nanoTime());
                    presenter.socket.sendBinary(ByteBuffer.wrap(frame), true).join();
                })));
            }
            for (var t : threads) {
                t.join();
            }
            Thread.sleep(1000);
            double cpu = 100.0 * (os.getProcessCpuTime() - cpuStart) / (System.nanoTime() - wallStart)
                / Runtime.getRuntime().availableProcessors();
            var rt = Runtime.getRuntime();
            long heapMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            JsonNode after = stats(client, adminToken);
            groups.forEach(g -> g.forEach(p -> p.socket.abort()));
            long[] audio = sorted(audioLatency);
            long[] screen = sorted(screenLatency);
            String row = String.format(java.util.Locale.ROOT, "| %d x %d | %d | %d | %.2f | %.2f | %.2f | %d | %.2f | %d | %d | %d | %.1f | %d |",
                roomCount, peers, speakers, audio.length, ms(audio, 0.50), ms(audio, 0.95), ms(audio, 0.99),
                screen.length, ms(screen, 0.95), delta(after, before, "audioDropped"),
                delta(after, before, "screenDropped"), after.path("maxQueueLength").asLong(), cpu, heapMb);
            System.out.println(row + " sendErrors=" + sendErrors.get()
                + " audioRelayed=" + delta(after, before, "audioRelayed")
                + " screenRelayed=" + delta(after, before, "screenRelayed"));
            return row;
        } finally {
            for (var f : fixtures) {
                meetings.setMeeting(f.owner(), f.id(), false);
                media.endMeeting(f.id());
            }
            Thread.sleep(500);
        }
    }

    private interface Step {
        void run() throws Exception;
    }

    /** Sends at a fixed period against an absolute schedule, so slow sends do not lower the target rate. */
    private static void pace(long end, long period, AtomicLong errors, Step step) {
        long next = System.nanoTime();
        while (next < end) {
            try {
                step.run();
            } catch (Exception e) {
                if (errors.incrementAndGet() == 1) {
                    System.out.println("first send error: " + e);
                }
            }
            next += period;
            long wait = next - System.nanoTime();
            if (wait > 0) {
                try {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    private JsonNode stats(HttpClient client, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/admin/media/stats"))
            .header("Authorization", "Bearer " + token).GET().build();
        return JSON.readTree(client.send(request, HttpResponse.BodyHandlers.ofString()).body()).path("stats");
    }

    private static long delta(JsonNode after, JsonNode before, String field) {
        return after.path(field).asLong() - before.path(field).asLong();
    }

    private static long[] sorted(ConcurrentLinkedQueue<Long> values) {
        long[] result = values.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(result);
        return result;
    }

    private static double ms(long[] sorted, double quantile) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        int index = (int) Math.min(sorted.length - 1, Math.ceil(quantile * sorted.length) - 1);
        return sorted[Math.max(0, index)] / 1_000_000.0;
    }
}
