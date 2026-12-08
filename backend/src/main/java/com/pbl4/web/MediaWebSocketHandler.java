package com.pbl4.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.BinaryWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/**
 * Classroom relay: independent bounded queues keep a slow recipient off the receive thread.
 *
 * <p>Locking model, outermost first: the handler monitor (connect/disconnect/control commands, also taken by
 * REST controllers that change membership), then {@code synchronized(peer)} for one connection's text
 * commands, then {@code synchronized(MediaControls)} per room. Binary media frames never take the handler
 * monitor: they only use the per-room lock and the sender's rate lock, so 20 ms audio is not blocked by chat
 * or SQLite work.
 */
@Component
public class MediaWebSocketHandler extends BinaryWebSocketHandler {
    private static final int SCREEN = 1;
    private static final int AUDIO = 2;
    private static final int MAX_SCREEN = 256_000;
    private static final int AUDIO_INPUT = 645;
    private static final int PEER_QUEUE_CAPACITY = 64;
    private static final int MEDIA_QUEUE_SOFT_LIMIT = 48;
    private static final int MAX_QUEUED_BYTES = 2 * 1024 * 1024;
    private static final int MEDIA_SOFT_BYTES = 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(MediaWebSocketHandler.class);
    private static final Set<String> CONTROL_TYPES = Set.of("screen-request", "screen-cancel", "screen-start",
        "screen-review", "screen-revoke", "mic-lock", "mic-request", "mic-review", "mic-block", "screen-grant");

    private final ClassroomService rooms;
    private final MeetingService meetings;
    private final MediaTicketService tickets;
    private final ObjectMapper json = new ObjectMapper();
    private final ConcurrentMap<Long, MediaControls> controls = new ConcurrentHashMap<>();
    private final AtomicLong sourceIds = new AtomicLong();
    private final ConcurrentMap<String, Peer> connections = new ConcurrentHashMap<>();

    /**
     * One WebSocket connection. Outgoing messages go through a single-thread executor with a bounded queue
     * so one slow client can only hurt itself (media is dropped, control messages disconnect it).
     */
    private static final class Peer {
        final ConcurrentWebSocketSessionDecorator socket;
        final String sessionHash;
        final long sourceId;
        final String username;
        long historyId;
        long meetingId;
        volatile boolean owner;
        final ThreadPoolExecutor sends;
        final AtomicInteger queuedBytes = new AtomicInteger();
        final AtomicLong droppedMedia = new AtomicLong();
        /** Guards the rate-limit counters below, which are touched by the receive thread only. */
        final Object rateLock = new Object();
        volatile long room;
        long screenAt;
        long audioAt;
        long chatAt;
        int audioBurst;

        Peer(WebSocketSession raw, String sessionHash, long sourceId, String username) {
            this.socket = new ConcurrentWebSocketSessionDecorator(raw, 2000, MAX_QUEUED_BYTES);
            this.sessionHash = sessionHash;
            this.sourceId = sourceId;
            this.username = username;
            this.sends = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(PEER_QUEUE_CAPACITY),
                Thread.ofVirtual().name("media-send-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
            this.sends.allowCoreThreadTimeOut(true);
        }
    }

    public MediaWebSocketHandler(ClassroomService rooms, MeetingService meetings, MediaTicketService tickets) {
        this.rooms = rooms;
        this.meetings = meetings;
        this.tickets = tickets;
    }

    @Override
    public synchronized void afterConnectionEstablished(WebSocketSession raw) {
        var grant = tickets.consumeGrant(queryTicket(raw));
        if (grant == null || connections.size() >= 128) {
            close(raw, CloseStatus.POLICY_VIOLATION);
            return;
        }
        raw.setBinaryMessageSizeLimit(MAX_SCREEN + 1);
        raw.setTextMessageSizeLimit(4096);
        var peer = new Peer(raw, grant.sessionHash(), sourceIds.incrementAndGet(), grant.user().username());
        connections.put(raw.getId(), peer);
        send(peer, text(Map.of("type", "ready")));
    }

    /** Text commands are serialized by the handler monitor and then per peer, so join/leave cannot interleave. */
    @Override
    protected synchronized void handleTextMessage(WebSocketSession raw, TextMessage message) {
        Peer peer = connections.get(raw.getId());
        if (peer == null) {
            return;
        }
        if (message.getPayloadLength() > 4096) {
            disconnect(peer);
            return;
        }
        try {
            var command = json.readTree(message.getPayload());
            String type = command.path("type").asText();
            synchronized (peer) {
                handleCommand(peer, type, command);
            }
        } catch (AuthService.Failure denied) {
            if (denied.getMessage().startsWith("Buổi học đã kết thúc")) {
                disconnect(peer, new CloseStatus(4000, "meeting-ended"));
            } else {
                disconnect(peer);
            }
        } catch (IOException | IllegalArgumentException malformed) {
            send(peer, text(Map.of("type", "error", "message", "Dữ liệu không hợp lệ.")));
        } catch (SQLException unavailable) {
            disconnect(peer);
        }
    }

    private void handleCommand(Peer peer, String type, JsonNode command) throws SQLException {
        if (type.equals("leave")) {
            leave(peer);
            return;
        }
        var user = tickets.current(peer.sessionHash);
        if (user == null) {
            disconnect(peer);
            return;
        }
        if (type.equals("join")) {
            join(peer, user, command);
            return;
        }
        if (peer.room == 0 || !valid(peer)) {
            return;
        }
        if (control(peer, type, command)) {
            return;
        }
        if (type.equals("ping")) {
            if (peer.owner) {
                meetings.ownerHeartbeat(user, peer.room);
            }
            send(peer, text(Map.of("type", "pong")));
            return;
        }
        if (type.equals("chat")) {
            chat(peer, user, command);
        } else if (type.equals("screen-stop")) {
            var state = controls.get(peer.room);
            synchronized (state) {
                if (state.presenter.equals(peer.socket.getId())) {
                    state.presenter = "";
                    broadcast(peer.room, Map.of("type", "screen-stop"));
                    publishControls(peer.room);
                }
            }
        }
    }

    private void join(Peer peer, Database.Account user, JsonNode command) throws SQLException {
        long room = command.path("roomId").asLong(0);
        boolean owner = meetings.mediaAccess(user, room);
        long meetingId = rooms.detail(user, room).meetingId();
        long requestedMeeting = command.path("meetingId").asLong(0);
        if (requestedMeeting != 0 && requestedMeeting != meetingId) {
            throw new AuthService.Failure(409, "Buổi học đã kết thúc. Hãy tải lại trạng thái lớp.", Map.of());
        }
        if (peer.room == room) {
            return;
        }
        leave(peer);
        peer.historyId = meetings.joinHistory(user, room);
        peer.room = room;
        peer.owner = owner;
        if (!controls.containsKey(room)) {
            var state = new MediaControls();
            state.microphoneBlocks.addAll(meetings.blockedMicrophones(room));
            controls.put(room, state);
        }
        peer.meetingId = meetingId;
        if (owner) {
            meetings.ownerHeartbeat(user, room);
        }
        send(peer, text(Map.of("type", "joined", "roomId", room, "meetingId", peer.meetingId)));
        send(peer, text(Map.of("type", "chat-history", "meetingId", peer.meetingId,
            "messages", meetings.messages(user, room, peer.meetingId, Long.MAX_VALUE))));
        broadcast(room, Map.of("type", "presence", "username", user.username(), "state", "joined"));
        publishControls(room);
    }

    private void chat(Peer peer, Database.Account user, JsonNode command) throws SQLException {
        String content = command.path("text").asText("").strip();
        long now = System.nanoTime();
        if (content.isEmpty() || content.length() > 500 || now - peer.chatAt < 200_000_000L) {
            return;
        }
        var saved = meetings.postMessage(user, peer.room, peer.meetingId, content);
        peer.chatAt = now;
        broadcast(peer.room, Map.of("type", "chat", "id", saved.id(), "username", saved.username(),
            "text", saved.text(), "sentAt", saved.sentAt(), "meetingId", saved.meetingId()));
    }

    /** Per-room lock + in-memory authorization keeps 20ms audio/screen relay off the global lock and SQLite. */
    @Override
    protected void handleBinaryMessage(WebSocketSession raw, BinaryMessage message) {
        Peer sender = connections.get(raw.getId());
        if (sender == null) {
            return;
        }
        long room = sender.room;
        if (room == 0) {
            return;
        }
        ByteBuffer input = message.getPayload().asReadOnlyBuffer();
        if (!input.hasRemaining()) {
            return;
        }
        int kind = Byte.toUnsignedInt(input.get());
        int size = input.remaining();
        if ((kind == SCREEN && (size < 1 || size > MAX_SCREEN))
                || (kind == AUDIO && size != AUDIO_INPUT - 1)
                || (kind != SCREEN && kind != AUDIO)) {
            return;
        }
        try {
            var state = controls.get(room);
            if (state == null) {
                return;
            }
            synchronized (state) {
                if (kind == SCREEN) {
                    if (!state.presenter.equals(sender.socket.getId())) {
                        return;
                    }
                } else if (!state.microphoneAllowed(sender.socket.getId(), sender.username, sender.owner)) {
                    return;
                }
            }
            long now = System.nanoTime();
            synchronized (sender.rateLock) {
                if (sender.room != room) {
                    return;
                }
                if (kind == SCREEN) {
                    if (now - sender.screenAt < 90_000_000L) {
                        return;
                    }
                    sender.screenAt = now;
                } else {
                    if (now - sender.audioAt > 1_000_000_000L) {
                        sender.audioAt = now;
                        sender.audioBurst = 0;
                    }
                    if (++sender.audioBurst > 65) {
                        return;
                    }
                }
            }
            byte[] packet;
            if (kind == AUDIO) {
                packet = new byte[size + 9];
                ByteBuffer out = ByteBuffer.wrap(packet);
                out.put((byte) AUDIO).putLong(sender.sourceId).put(input);
            } else {
                packet = new byte[size + 1];
                input.rewind();
                input.get(packet);
            }
            var binary = new BinaryMessage(packet);
            for (Peer target : connections.values()) {
                if (target != sender && target.room == room && target.socket.isOpen()) {
                    sendMedia(target, binary);
                }
            }
        } catch (RuntimeException unavailable) {
            log.warn("Media processing failed source={} room={} cause={}", sender.sourceId, room,
                unavailable.getClass().getSimpleName());
            disconnect(sender);
        }
    }

    /** Re-checks session and membership against the database; disconnects the peer when access is gone. */
    private boolean valid(Peer peer) {
        if (peer.room == 0) {
            return false;
        }
        try {
            var user = tickets.current(peer.sessionHash);
            if (user != null) {
                meetings.mediaAccess(user, peer.room);
                return true;
            }
        } catch (AuthService.Failure denied) {
            if (denied.getMessage().startsWith("Buổi học đã kết thúc")) {
                disconnect(peer, new CloseStatus(4000, "meeting-ended"));
                return false;
            }
        } catch (SQLException denied) {
            // Revoke existing connections as well.
        }
        disconnect(peer);
        return false;
    }

    /** Media is best-effort: when the recipient's queue is full the frame is dropped instead of queued. */
    private void sendMedia(Peer peer, BinaryMessage message) {
        if (!peer.socket.isOpen()) {
            return;
        }
        int bytes = message.getPayloadLength();
        if (peer.sends.getQueue().size() >= MEDIA_QUEUE_SOFT_LIMIT || peer.queuedBytes.get() + bytes > MEDIA_SOFT_BYTES) {
            peer.droppedMedia.incrementAndGet();
            return;
        }
        if (peer.queuedBytes.addAndGet(bytes) > MEDIA_SOFT_BYTES) {
            peer.queuedBytes.addAndGet(-bytes);
            peer.droppedMedia.incrementAndGet();
            return;
        }
        try {
            peer.sends.execute(() -> {
                try {
                    if (peer.socket.isOpen()) {
                        peer.socket.sendMessage(message);
                    }
                } catch (IOException | RuntimeException failure) {
                    log.warn("Media send failed source={} room={} cause={}", peer.sourceId, peer.room,
                        failure.getClass().getSimpleName());
                    disconnect(peer, new CloseStatus(1011, "send-failed"));
                } finally {
                    peer.queuedBytes.addAndGet(-bytes);
                }
            });
        } catch (RejectedExecutionException congested) {
            peer.queuedBytes.addAndGet(-bytes);
            peer.droppedMedia.incrementAndGet();
        }
    }

    /** Control/text messages must not be lost: a recipient that cannot keep up is disconnected instead. */
    private void send(Peer peer, WebSocketMessage<?> message) {
        if (!peer.socket.isOpen()) {
            return;
        }
        int bytes = message.getPayloadLength();
        if (peer.queuedBytes.addAndGet(bytes) > MAX_QUEUED_BYTES) {
            peer.queuedBytes.addAndGet(-bytes);
            disconnect(peer, new CloseStatus(1013, "slow-recipient"));
            return;
        }
        try {
            peer.sends.execute(() -> {
                try {
                    if (peer.socket.isOpen()) {
                        peer.socket.sendMessage(message);
                    }
                } catch (IOException | RuntimeException failure) {
                    log.warn("Media send failed source={} room={} cause={}", peer.sourceId, peer.room,
                        failure.getClass().getSimpleName());
                    disconnect(peer, new CloseStatus(1011, "send-failed"));
                } finally {
                    peer.queuedBytes.addAndGet(-bytes);
                }
            });
        } catch (RejectedExecutionException slow) {
            peer.queuedBytes.addAndGet(-bytes);
            disconnect(peer, new CloseStatus(1013, "slow-recipient"));
        }
    }

    /** Presenter/microphone permissions; all state changes happen under the per-room {@link MediaControls} lock. */
    private boolean control(Peer peer, String type, JsonNode command) throws SQLException {
        if (!CONTROL_TYPES.contains(type)) {
            return false;
        }
        var state = controls.computeIfAbsent(peer.room, k -> new MediaControls());
        synchronized (state) {
            String id = peer.socket.getId();
            String targetId = command.path("peerId").asText();
            Peer target = connections.get(targetId);
            if (type.equals("screen-request")) {
                if (!peer.owner && !state.presenter.equals(id)) {
                    state.screenRequests.add(id);
                }
            } else if (type.equals("screen-cancel")) {
                state.screenRequests.remove(id);
            } else if (type.equals("screen-start")) {
                if (peer.owner || state.presenter.equals(id)) {
                    if (!state.presenter.equals(id)) {
                        broadcast(peer.room, Map.of("type", "screen-stop"));
                    }
                    state.presenter = id;
                }
            } else if (type.equals("mic-request")) {
                if (!state.microphoneAllowed(id, peer.username, peer.owner)) {
                    state.microphoneRequests.add(id);
                }
            } else {
                if (!peer.owner) {
                    send(peer, text(Map.of("type", "error", "message", "Chỉ người dạy được quản lý quyền media.")));
                    return true;
                }
                ownerControl(peer, type, command, state, targetId, target);
            }
            publishControls(peer.room);
            return true;
        }
    }

    private void ownerControl(Peer peer, String type, JsonNode command, MediaControls state, String targetId,
                              Peer target) throws SQLException {
        if (type.equals("mic-lock")) {
            state.microphonesLocked = command.path("locked").asBoolean();
            state.microphoneGrants.clear();
            state.microphoneRequests.clear();
        } else if (type.equals("screen-revoke")) {
            state.presenter = "";
            broadcast(peer.room, Map.of("type", "screen-stop"));
        } else if (target != null && target.room == peer.room && !target.owner) {
            boolean approve = command.path("approve").asBoolean();
            if (type.equals("mic-block")) {
                boolean blocked = command.path("blocked").asBoolean();
                meetings.blockMicrophone(tickets.current(peer.sessionHash), peer.room, target.username, blocked);
                if (blocked) {
                    state.microphoneBlocks.add(target.username);
                    state.microphoneGrants.remove(targetId);
                } else {
                    state.microphoneBlocks.remove(target.username);
                }
            } else if (type.equals("screen-grant")) {
                broadcast(peer.room, Map.of("type", "screen-stop"));
                state.presenter = targetId;
                state.screenRequests.remove(targetId);
                send(target, text(Map.of("type", "notice",
                    "message", "Chủ lớp đã mời bạn trình bày. Bấm Chia sẻ bài giảng để chọn nguồn.")));
            } else if (type.equals("screen-review")) {
                if (state.screenRequests.remove(targetId) && approve) {
                    broadcast(peer.room, Map.of("type", "screen-stop"));
                    state.presenter = targetId;
                }
            } else if (type.equals("mic-review")) {
                state.microphoneRequests.remove(targetId);
                if (approve) {
                    meetings.blockMicrophone(tickets.current(peer.sessionHash), peer.room, target.username, false);
                    state.microphoneBlocks.remove(target.username);
                    state.microphoneGrants.add(targetId);
                } else {
                    state.microphoneGrants.remove(targetId);
                }
            }
        }
    }

    private void publishControls(long room) {
        var state = controls.get(room);
        if (state == null) {
            return;
        }
        synchronized (state) {
            var participants = connections.values().stream().filter(p -> p.room == room).map(p -> Map.of(
                "peerId", p.socket.getId(), "sourceId", Long.toString(p.sourceId), "username", p.username,
                "owner", p.owner,
                "micAllowed", state.microphoneAllowed(p.socket.getId(), p.username, p.owner),
                "screenRequested", state.screenRequests.contains(p.socket.getId()),
                "micRequested", state.microphoneRequests.contains(p.socket.getId()),
                "micBlocked", state.microphoneBlocks.contains(p.username))).toList();
            for (Peer peer : connections.values()) {
                if (peer.room == room) {
                    send(peer, text(Map.of("type", "controls", "peerId", peer.socket.getId(),
                        "presenter", state.presenter, "microphonesLocked", state.microphonesLocked,
                        "participants", participants)));
                }
            }
        }
    }

    private TextMessage text(Map<String, ?> value) {
        try {
            return new TextMessage(json.writeValueAsString(value));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void broadcast(long room, Map<String, ?> event) {
        var message = text(event);
        for (Peer peer : connections.values()) {
            if (peer.room == room && valid(peer)) {
                send(peer, message);
            }
        }
    }

    private void leave(Peer peer) {
        long room = peer.room;
        peer.room = 0;
        if (room == 0) {
            return;
        }
        try {
            meetings.leaveHistory(peer.historyId);
        } catch (SQLException failure) {
            log.error("Unable to record media departure source={} room={}", peer.sourceId, room, failure);
        }
        peer.historyId = 0;
        var state = controls.get(room);
        if (state != null) {
            synchronized (state) {
                boolean presenting = state.presenter.equals(peer.socket.getId());
                state.remove(peer.socket.getId());
                if (presenting) {
                    broadcast(room, Map.of("type", "screen-stop"));
                }
                publishControls(room);
            }
        }
        var user = tickets.current(peer.sessionHash);
        broadcast(room, Map.of("type", "presence", "username", user == null ? "Thành viên" : user.username(),
            "state", "left"));
    }

    private synchronized void disconnect(Peer peer) {
        disconnect(peer, new CloseStatus(1008, "session-or-membership-revoked"));
    }

    /** Removing from {@code connections} first makes the teardown run exactly once per peer. */
    private synchronized void disconnect(Peer peer, CloseStatus status) {
        if (!connections.remove(peer.socket.getId(), peer)) {
            return;
        }
        log.info("Media closed source={} room={} code={} reason={}", peer.sourceId, peer.room, status.getCode(),
            status.getReason());
        leave(peer);
        peer.sends.shutdownNow();
        close(peer.socket, status);
    }

    public synchronized void endMeeting(long room) {
        for (Peer peer : connections.values()) {
            if (peer.room == room) {
                disconnect(peer, new CloseStatus(4000, "meeting-ended"));
            }
        }
        controls.remove(room);
    }

    public synchronized void disconnectMember(long room, String username) {
        if (username == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.room == room && peer.username.equals(username)) {
                disconnect(peer, new CloseStatus(1008, "membership-changed"));
            }
        }
    }

    public synchronized void disconnectSession(String sessionHash) {
        if (sessionHash == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.sessionHash.equals(sessionHash)) {
                disconnect(peer, new CloseStatus(1008, "session-revoked"));
            }
        }
    }

    public synchronized void disconnectAccount(String username) {
        if (username == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.username.equals(username)) {
                disconnect(peer, new CloseStatus(1008, "account-session-revoked"));
            }
        }
    }

    /** Once per second: drop connections whose session or membership was revoked. */
    @Scheduled(fixedDelay = 1000)
    public synchronized void sweep() {
        for (Peer peer : connections.values()) {
            if (peer.room != 0) {
                valid(peer);
            } else if (tickets.current(peer.sessionHash) == null) {
                disconnect(peer);
            }
        }
    }

    /** Every 5 seconds: end meetings whose owner has been silent for 10 minutes. */
    @Scheduled(fixedDelay = 5000)
    public synchronized void closeAbandonedMeetings() {
        try {
            for (long id : meetings.closeAbandonedMeetings(System.currentTimeMillis())) {
                endMeeting(id);
                log.info("Closed abandoned meeting room={}", id);
            }
        } catch (SQLException failure) {
            log.error("Unable to close abandoned meetings", failure);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession raw, CloseStatus status) {
        Peer peer = connections.get(raw.getId());
        if (peer != null) {
            disconnect(peer, status);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession raw, Throwable failure) {
        Peer peer = connections.get(raw.getId());
        if (peer != null) {
            log.warn("Media transport error source={} cause={}", peer.sourceId, failure.getClass().getSimpleName());
            disconnect(peer, new CloseStatus(1011, "transport-error"));
        }
    }

    @PreDestroy
    public void stop() {
        for (Peer peer : connections.values()) {
            disconnect(peer);
        }
    }

    private static String queryTicket(WebSocketSession s) {
        String query = s.getUri() == null ? null : s.getUri().getQuery();
        if (query == null) {
            return "";
        }
        for (String field : query.split("&")) {
            if (field.startsWith("ticket=")) {
                return field.substring(7);
            }
        }
        return "";
    }

    private static void close(WebSocketSession s, CloseStatus status) {
        try {
            s.close(status);
        } catch (IOException ignored) {
            // Already closed by the peer.
        }
    }
}
