package com.pbl4.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
 * Classroom relay. Access rights are checked once, when a connection joins a room, and cached on the
 * {@link Peer}; relaying a packet or a chat line never touches SQLite for each recipient. Revocation is
 * proactive ({@link #disconnectMember}, {@link #disconnectSession}, {@link #disconnectAccount},
 * {@link #endMeeting}, called by the REST layer) with {@link #sweep()} as a slow, batched safety net.
 *
 * <p><b>Lock ordering</b> (always acquire left to right, never the other way round):
 * <pre>
 *   Peer monitor  -&gt;  RoomState.chatLock  -&gt;  RoomState.controls (the per-room lock)  -&gt;  Peer.rateLock
 *   Database monitor is a leaf: it may be taken under a Peer monitor or chatLock, never the reverse, and
 *   NEVER while holding a room lock.
 * </pre>
 * Rules that keep this deadlock free:
 * <ul>
 *   <li>A thread holds at most one room lock at a time (join/leave swap rooms one after the other).</li>
 *   <li>SQLite work (join history, chat insert, microphone block, heartbeat) happens outside the room lock.</li>
 *   <li>Sending never blocks: it only enqueues on the recipient's own bounded executor. A recipient that cannot
 *       keep up is closed from a separate virtual thread ({@link #closeSoon}), because closing runs
 *       {@link #leave} which takes a Peer monitor and must not happen under a room lock.</li>
 *   <li>Binary media frames take only the room lock (briefly) and the sender's rate lock, so 20 ms audio is
 *       never blocked by chat, joins or SQLite.</li>
 *   <li>{@code Peer.rateLock} is a leaf lock: it only guards two timestamps and a counter, no other lock is
 *       taken inside it, and the binary relay releases the room lock before taking it, so the two are never
 *       nested in practice.</li>
 *   <li>There is no global handler monitor. Rooms are independent, so a busy room cannot stall another.</li>
 * </ul>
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
    private static final Set<String> MEMBER_CONTROLS = Set.of("screen-request", "screen-cancel", "screen-start",
        "mic-request");

    /** Cumulative relay counters, exposed by {@code GET /api/admin/media/stats}. */
    public record Stats(int connections, int rooms, long audioRelayed, long audioDropped, long screenRelayed,
                        long screenDropped, long maxQueueLength, int maxConnections, int maxPerRoom) {}

    private final ClassroomService rooms;
    private final MeetingService meetings;
    private final MediaTicketService tickets;
    private final MediaAccessQueries queries;
    private final int maxConnections;
    private final int maxPerRoom;
    private final ObjectMapper json = new ObjectMapper();
    private final ConcurrentMap<Long, RoomState> roomStates = new ConcurrentHashMap<>();
    private final AtomicLong sourceIds = new AtomicLong();
    private final AtomicInteger open = new AtomicInteger();
    private final ConcurrentMap<String, Peer> connections = new ConcurrentHashMap<>();
    private final LongAdder audioRelayed = new LongAdder();
    private final LongAdder audioDropped = new LongAdder();
    private final LongAdder screenRelayed = new LongAdder();
    private final LongAdder screenDropped = new LongAdder();
    private final LongAccumulator maxQueue = new LongAccumulator(Math::max, 0);

    /**
     * Everything the relay knows about one room. {@link #controls} doubles as the per-room lock; {@link #peers}
     * is the set of connections currently joined, so broadcasting never scans other rooms.
     */
    private static final class RoomState {
        final MediaControls controls = new MediaControls();
        final Set<Peer> peers = ConcurrentHashMap.newKeySet();
        /** Reserved seats (joined or joining); enforces {@code app.media.max-per-room} atomically. */
        final AtomicInteger seats = new AtomicInteger();
        /** Keeps chat lines in the same order in the database and on the wire. */
        final Object chatLock = new Object();
        volatile boolean blocksLoaded;
        /** Set when the meeting ended: peers leaving silently skip the O(n) presence/controls fan-out. */
        volatile boolean closed;
    }

    /**
     * One WebSocket connection. Outgoing messages go through a single-thread executor with a bounded queue
     * so one slow client can only hurt itself (media is dropped, control messages disconnect it).
     * The account, display name and room grant are cached here at join time.
     */
    private static final class Peer {
        final ConcurrentWebSocketSessionDecorator socket;
        final String peerId;
        final String sessionHash;
        final long sourceId;
        final String username;
        volatile Database.Account account;
        volatile String displayName;
        long historyId;
        long meetingId;
        volatile boolean owner;
        volatile RoomState state;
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

        Peer(WebSocketSession raw, MediaTicketService.Grant grant, long sourceId) {
            this.socket = new ConcurrentWebSocketSessionDecorator(raw, 2000, MAX_QUEUED_BYTES);
            this.peerId = raw.getId();
            this.sessionHash = grant.sessionHash();
            this.sourceId = sourceId;
            this.account = grant.user();
            this.username = grant.user().username();
            this.displayName = grant.user().displayName();
            this.sends = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(PEER_QUEUE_CAPACITY),
                Thread.ofVirtual().name("media-send-", 0).factory(), new ThreadPoolExecutor.AbortPolicy());
            this.sends.allowCoreThreadTimeOut(true);
        }
    }

    public MediaWebSocketHandler(ClassroomService rooms, MeetingService meetings, MediaTicketService tickets,
                                 MediaAccessQueries queries,
                                 @Value("${app.media.max-connections:128}") int maxConnections,
                                 @Value("${app.media.max-per-room:40}") int maxPerRoom) {
        this.rooms = rooms;
        this.meetings = meetings;
        this.tickets = tickets;
        this.queries = queries;
        this.maxConnections = maxConnections;
        this.maxPerRoom = maxPerRoom;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession raw) {
        var grant = tickets.consumeGrant(queryTicket(raw));
        if (grant == null) {
            close(raw, CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (open.incrementAndGet() > maxConnections) {
            open.decrementAndGet();
            close(raw, new CloseStatus(1013, "server-full"));
            return;
        }
        raw.setBinaryMessageSizeLimit(MAX_SCREEN + 1);
        raw.setTextMessageSizeLimit(4096);
        var peer = new Peer(raw, grant, sourceIds.incrementAndGet());
        connections.put(raw.getId(), peer);
        send(peer, text(Map.of("type", "ready")));
    }

    /**
     * Text commands of one connection run one at a time (the container delivers them sequentially) under that
     * peer's monitor, so join/leave of the same connection cannot interleave with a concurrent disconnect.
     */
    @Override
    protected void handleTextMessage(WebSocketSession raw, TextMessage message) {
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
        if (type.equals("join")) {
            join(peer, command);
            return;
        }
        RoomState state = peer.state;
        if (peer.room == 0 || state == null) {
            return;
        }
        if (control(peer, state, type, command)) {
            return;
        }
        if (type.equals("ping")) {
            if (peer.owner) {
                meetings.ownerHeartbeat(peer.account, peer.room);
            }
            send(peer, text(Map.of("type", "pong")));
            return;
        }
        if (type.equals("chat")) {
            chat(peer, state, command);
        } else if (type.equals("screen-stop")) {
            synchronized (state.controls) {
                if (state.controls.presenter.equals(peer.peerId)) {
                    state.controls.presenter = "";
                    broadcast(state, Map.of("type", "screen-stop"));
                    publishControls(state);
                }
            }
        }
    }

    /** Runs under the peer monitor. Authorizes once against SQLite and caches the grant on the peer. */
    private void join(Peer peer, JsonNode command) throws SQLException {
        long room = command.path("roomId").asLong(0);
        var user = tickets.current(peer.sessionHash);
        if (user == null) {
            disconnect(peer);
            return;
        }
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
        RoomState state = roomStates.computeIfAbsent(room, k -> new RoomState());
        int seat = state.seats.incrementAndGet();
        if (!owner && seat > maxPerRoom) {
            state.seats.decrementAndGet();
            rejectRoomFull(peer);
            return;
        }
        long historyId;
        Set<String> blocks = null;
        try {
            historyId = meetings.joinHistory(user, room);
            if (!state.blocksLoaded) {
                blocks = meetings.blockedMicrophones(room);
            }
        } catch (SQLException | RuntimeException failure) {
            state.seats.decrementAndGet();
            throw failure;
        }
        peer.account = user;
        peer.displayName = user.displayName();
        peer.historyId = historyId;
        peer.meetingId = meetingId;
        peer.owner = owner;
        peer.room = room;
        peer.state = state;
        if (blocks != null) {
            synchronized (state.controls) {
                if (!state.blocksLoaded) {
                    state.controls.microphoneBlocks.addAll(blocks);
                    state.blocksLoaded = true;
                }
            }
        }
        state.peers.add(peer);
        if (roomStates.get(room) != state) {
            // endMeeting raced with this join and already tore the room down: do not stay in a dead room.
            leave(peer);
            throw new AuthService.Failure(409, "Buổi học đã kết thúc. Hãy tải lại trạng thái lớp.", Map.of());
        }
        if (owner) {
            meetings.ownerHeartbeat(user, room);
        }
        send(peer, text(Map.of("type", "joined", "roomId", room, "meetingId", meetingId)));
        send(peer, text(Map.of("type", "chat-history", "meetingId", meetingId,
            "messages", historyWithNames(meetings.messages(user, room, meetingId, Long.MAX_VALUE)))));
        broadcast(state, presence(peer, "joined"));
        publishControls(state);
    }

    /** Contract C1: each history entry carries {@code displayName}; serialized as maps, not as the record. */
    private List<Map<String, Object>> historyWithNames(List<MeetingService.ChatMessage> messages) throws SQLException {
        var names = queries.displayNames(messages.stream().map(MeetingService.ChatMessage::username).toList());
        var result = new ArrayList<Map<String, Object>>(messages.size());
        for (var m : messages) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("id", m.id());
            entry.put("username", m.username());
            entry.put("displayName", names.getOrDefault(m.username(), m.username()));
            entry.put("text", m.text());
            entry.put("sentAt", m.sentAt());
            entry.put("meetingId", m.meetingId());
            result.add(entry);
        }
        return result;
    }

    private static Map<String, Object> presence(Peer peer, String state) {
        return Map.of("type", "presence", "username", peer.username, "displayName", peer.displayName, "state", state);
    }

    /** Tells the client why before closing, then closes with 1013 "room-full". Written directly, not queued. */
    private void rejectRoomFull(Peer peer) {
        try {
            peer.socket.sendMessage(text(Map.of("type", "error", "code", "room-full",
                "message", "Phòng học đã đủ người. Hãy thử lại sau.")));
        } catch (IOException | RuntimeException ignored) {
            // The close frame below still carries the reason.
        }
        disconnect(peer, new CloseStatus(1013, "room-full"));
    }

    /** SQLite insert and broadcast share {@code chatLock} so ids and delivery order agree; no room lock is held. */
    private void chat(Peer peer, RoomState state, JsonNode command) throws SQLException {
        String content = command.path("text").asText("").strip();
        long now = System.nanoTime();
        if (content.isEmpty() || content.length() > 500 || now - peer.chatAt < 200_000_000L) {
            return;
        }
        synchronized (state.chatLock) {
            var saved = meetings.postMessage(peer.account, peer.room, peer.meetingId, content);
            peer.chatAt = now;
            broadcast(state, Map.of("type", "chat", "id", saved.id(), "username", saved.username(),
                "displayName", peer.displayName, "text", saved.text(), "sentAt", saved.sentAt(),
                "meetingId", saved.meetingId()));
        }
    }

    /** Per-room lock + cached authorization keeps 20ms audio/screen relay off any global lock and off SQLite. */
    @Override
    protected void handleBinaryMessage(WebSocketSession raw, BinaryMessage message) {
        Peer sender = connections.get(raw.getId());
        if (sender == null) {
            return;
        }
        long room = sender.room;
        RoomState state = sender.state;
        if (room == 0 || state == null) {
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
            synchronized (state.controls) {
                if (kind == SCREEN) {
                    if (!state.controls.presenter.equals(sender.peerId)) {
                        return;
                    }
                } else if (!state.controls.microphoneAllowed(sender.peerId, sender.username, sender.owner)) {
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
            // One BinaryMessage per recipient: its ByteBuffer is consumed (position advanced) by the socket write,
            // so sharing a single instance between the peers' send threads would corrupt or truncate frames.
            // The byte[] itself is never modified after this point, so it can be shared safely.
            for (Peer target : state.peers) {
                if (target != sender) {
                    sendMedia(target, new BinaryMessage(packet), kind == AUDIO);
                }
            }
        } catch (RuntimeException unavailable) {
            log.warn("Media processing failed source={} room={} cause={}", sender.sourceId, room,
                unavailable.getClass().getSimpleName());
            disconnect(sender);
        }
    }

    /** Media is best-effort: when the recipient's queue is full the frame is dropped instead of queued. */
    private void sendMedia(Peer peer, BinaryMessage message, boolean audio) {
        if (!peer.socket.isOpen()) {
            return;
        }
        int bytes = message.getPayloadLength();
        int queued = peer.sends.getQueue().size();
        maxQueue.accumulate(queued);
        if (queued >= MEDIA_QUEUE_SOFT_LIMIT || peer.queuedBytes.get() + bytes > MEDIA_SOFT_BYTES) {
            dropped(peer, audio);
            return;
        }
        if (peer.queuedBytes.addAndGet(bytes) > MEDIA_SOFT_BYTES) {
            peer.queuedBytes.addAndGet(-bytes);
            dropped(peer, audio);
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
                    closeSoon(peer, new CloseStatus(1011, "send-failed"));
                } finally {
                    peer.queuedBytes.addAndGet(-bytes);
                }
            });
            (audio ? audioRelayed : screenRelayed).increment();
        } catch (RejectedExecutionException congested) {
            peer.queuedBytes.addAndGet(-bytes);
            dropped(peer, audio);
        }
    }

    private void dropped(Peer peer, boolean audio) {
        peer.droppedMedia.incrementAndGet();
        (audio ? audioDropped : screenDropped).increment();
    }

    /** Control/text messages must not be lost: a recipient that cannot keep up is disconnected instead. */
    private void send(Peer peer, WebSocketMessage<?> message) {
        if (!peer.socket.isOpen()) {
            return;
        }
        int bytes = message.getPayloadLength();
        if (peer.queuedBytes.addAndGet(bytes) > MAX_QUEUED_BYTES) {
            peer.queuedBytes.addAndGet(-bytes);
            closeSoon(peer, new CloseStatus(1013, "slow-recipient"));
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
                    closeSoon(peer, new CloseStatus(1011, "send-failed"));
                } finally {
                    peer.queuedBytes.addAndGet(-bytes);
                }
            });
        } catch (RejectedExecutionException slow) {
            peer.queuedBytes.addAndGet(-bytes);
            closeSoon(peer, new CloseStatus(1013, "slow-recipient"));
        }
    }

    /** Disconnects from another thread so callers that hold a room lock never run {@link #leave} themselves. */
    private void closeSoon(Peer peer, CloseStatus status) {
        Thread.startVirtualThread(() -> disconnect(peer, status));
    }

    /**
     * Presenter/microphone permissions. State changes happen under the per-room lock; the SQLite write that
     * persists a microphone block is done first, outside the lock.
     */
    private boolean control(Peer peer, RoomState state, String type, JsonNode command) throws SQLException {
        if (!CONTROL_TYPES.contains(type)) {
            return false;
        }
        String id = peer.peerId;
        String targetId = command.path("peerId").asText();
        Peer target = connections.get(targetId);
        if (!MEMBER_CONTROLS.contains(type) && !peer.owner) {
            send(peer, text(Map.of("type", "error", "message", "Chỉ người dạy được quản lý quyền media.")));
            return true;
        }
        boolean validTarget = target != null && target.room == peer.room && !target.owner;
        if (validTarget && type.equals("mic-block")) {
            meetings.blockMicrophone(peer.account, peer.room, target.username, command.path("blocked").asBoolean());
        } else if (validTarget && type.equals("mic-review") && command.path("approve").asBoolean()) {
            meetings.blockMicrophone(peer.account, peer.room, target.username, false);
        }
        var controls = state.controls;
        synchronized (controls) {
            if (type.equals("screen-request")) {
                if (!peer.owner && !controls.presenter.equals(id)) {
                    controls.screenRequests.add(id);
                }
            } else if (type.equals("screen-cancel")) {
                controls.screenRequests.remove(id);
            } else if (type.equals("screen-start")) {
                if (peer.owner || controls.presenter.equals(id)) {
                    if (!controls.presenter.equals(id)) {
                        broadcast(state, Map.of("type", "screen-stop"));
                    }
                    controls.presenter = id;
                }
            } else if (type.equals("mic-request")) {
                if (!controls.microphoneAllowed(id, peer.username, peer.owner)) {
                    controls.microphoneRequests.add(id);
                }
            } else {
                ownerControl(state, type, command, targetId, validTarget ? target : null);
            }
            publishControls(state);
        }
        return true;
    }

    /** Caller holds the room lock. */
    private void ownerControl(RoomState state, String type, JsonNode command, String targetId, Peer target) {
        var controls = state.controls;
        if (type.equals("mic-lock")) {
            controls.microphonesLocked = command.path("locked").asBoolean();
            controls.microphoneGrants.clear();
            controls.microphoneRequests.clear();
        } else if (type.equals("screen-revoke")) {
            controls.presenter = "";
            broadcast(state, Map.of("type", "screen-stop"));
        } else if (target != null) {
            boolean approve = command.path("approve").asBoolean();
            if (type.equals("mic-block")) {
                if (command.path("blocked").asBoolean()) {
                    controls.microphoneBlocks.add(target.username);
                    controls.microphoneGrants.remove(targetId);
                } else {
                    controls.microphoneBlocks.remove(target.username);
                }
            } else if (type.equals("screen-grant")) {
                broadcast(state, Map.of("type", "screen-stop"));
                controls.presenter = targetId;
                controls.screenRequests.remove(targetId);
                send(target, text(Map.of("type", "notice",
                    "message", "Chủ lớp đã mời bạn trình bày. Bấm Chia sẻ bài giảng để chọn nguồn.")));
            } else if (type.equals("screen-review")) {
                if (controls.screenRequests.remove(targetId) && approve) {
                    broadcast(state, Map.of("type", "screen-stop"));
                    controls.presenter = targetId;
                }
            } else if (type.equals("mic-review")) {
                controls.microphoneRequests.remove(targetId);
                if (approve) {
                    controls.microphoneBlocks.remove(target.username);
                    controls.microphoneGrants.add(targetId);
                } else {
                    controls.microphoneGrants.remove(targetId);
                }
            }
        }
    }

    /**
     * Sends every member the same participant list (serialized once) with their own {@code peerId}.
     * Takes the room lock so snapshots reach each peer in the order they were taken (sending only enqueues).
     */
    private void publishControls(RoomState state) {
        var controls = state.controls;
        synchronized (controls) {
            var participants = new ArrayList<Map<String, Object>>();
            for (Peer p : state.peers) {
                var entry = new LinkedHashMap<String, Object>();
                entry.put("peerId", p.peerId);
                entry.put("sourceId", Long.toString(p.sourceId));
                entry.put("username", p.username);
                entry.put("displayName", p.displayName);
                entry.put("owner", p.owner);
                entry.put("micAllowed", controls.microphoneAllowed(p.peerId, p.username, p.owner));
                entry.put("screenRequested", controls.screenRequests.contains(p.peerId));
                entry.put("micRequested", controls.microphoneRequests.contains(p.peerId));
                entry.put("micBlocked", controls.microphoneBlocks.contains(p.username));
                participants.add(entry);
            }
            try {
                String tail = ",\"presenter\":" + json.writeValueAsString(controls.presenter)
                    + ",\"microphonesLocked\":" + controls.microphonesLocked
                    + ",\"participants\":" + json.writeValueAsString(participants) + "}";
                for (Peer peer : state.peers) {
                    send(peer, new TextMessage("{\"type\":\"controls\",\"peerId\":"
                        + json.writeValueAsString(peer.peerId) + tail));
                }
            } catch (JsonProcessingException impossible) {
                throw new IllegalStateException(impossible);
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

    /** Serializes once, then enqueues to every joined peer of the room. No SQLite, no room lock needed. */
    private void broadcast(RoomState state, Map<String, ?> event) {
        var message = text(event);
        for (Peer peer : state.peers) {
            send(peer, message);
        }
    }

    /**
     * Removes the peer from its room (idempotent). Holds the peer monitor; the SQLite write for attendance
     * runs outside any room lock. The username comes from the peer, not from a session lookup.
     */
    private void leave(Peer peer) {
        synchronized (peer) {
            RoomState state = peer.state;
            long room = peer.room;
            if (state == null || room == 0) {
                return;
            }
            peer.room = 0;
            peer.state = null;
            state.peers.remove(peer);
            state.seats.decrementAndGet();
            long history = peer.historyId;
            peer.historyId = 0;
            try {
                meetings.leaveHistory(history);
            } catch (SQLException failure) {
                log.error("Unable to record media departure source={} room={}", peer.sourceId, room, failure);
            }
            boolean presenting;
            synchronized (state.controls) {
                presenting = state.controls.presenter.equals(peer.peerId);
                state.controls.remove(peer.peerId);
            }
            if (state.closed) {
                return;
            }
            if (presenting) {
                broadcast(state, Map.of("type", "screen-stop"));
            }
            publishControls(state);
            broadcast(state, presence(peer, "left"));
        }
    }

    private void disconnect(Peer peer) {
        disconnect(peer, new CloseStatus(1008, "session-or-membership-revoked"));
    }

    /** Removing from {@code connections} first makes the teardown run exactly once per peer. */
    private void disconnect(Peer peer, CloseStatus status) {
        if (!connections.remove(peer.peerId, peer)) {
            return;
        }
        open.decrementAndGet();
        log.info("Media closed source={} room={} code={} reason={}", peer.sourceId, peer.room, status.getCode(),
            status.getReason());
        leave(peer);
        peer.sends.shutdownNow();
        close(peer.socket, status);
    }

    /** Tears the room down: called by the REST layer after it closed the meeting in the database. */
    public void endMeeting(long room) {
        RoomState state = roomStates.remove(room);
        if (state == null) {
            return;
        }
        state.closed = true;
        for (Peer peer : List.copyOf(state.peers)) {
            disconnect(peer, new CloseStatus(4000, "meeting-ended"));
        }
    }

    public void disconnectMember(long room, String username) {
        if (username == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.room == room && peer.username.equals(username)) {
                disconnect(peer, new CloseStatus(1008, "membership-changed"));
            }
        }
    }

    public void disconnectSession(String sessionHash) {
        if (sessionHash == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.sessionHash.equals(sessionHash)) {
                disconnect(peer, new CloseStatus(1008, "session-revoked"));
            }
        }
    }

    public void disconnectAccount(String username) {
        if (username == null) {
            return;
        }
        for (Peer peer : connections.values()) {
            if (peer.username.equals(username)) {
                disconnect(peer, new CloseStatus(1008, "account-session-revoked"));
            }
        }
    }

    /**
     * Fallback for revocations nobody announced (for example a membership removed straight in the database):
     * every {@code app.media.sweep-ms} (default 20 s) all connections are re-checked with three batched
     * queries instead of one transaction per peer. A failing query never revokes anybody.
     */
    @Scheduled(fixedDelayString = "${app.media.sweep-ms:20000}")
    public void sweep() {
        var grants = new ArrayList<MediaAccessQueries.Grant>();
        var peers = new ArrayList<Peer>();
        for (Peer peer : connections.values()) {
            peers.add(peer);
            grants.add(new MediaAccessQueries.Grant(peer.sessionHash, peer.account.id(), peer.room));
        }
        Map<MediaAccessQueries.Grant, MediaAccessQueries.Verdict> verdicts;
        try {
            verdicts = queries.verdicts(grants);
        } catch (SQLException failure) {
            log.warn("Media access sweep skipped: {}", failure.getMessage());
            return;
        }
        for (int i = 0; i < peers.size(); i++) {
            Peer peer = peers.get(i);
            var grant = grants.get(i);
            var verdict = verdicts.get(grant);
            if (verdict == null || verdict == MediaAccessQueries.Verdict.VALID || peer.room != grant.room()) {
                continue;
            }
            if (verdict == MediaAccessQueries.Verdict.MEETING_ENDED) {
                disconnect(peer, new CloseStatus(4000, "meeting-ended"));
            } else {
                disconnect(peer);
            }
        }
    }

    /** Every 5 seconds: end meetings whose owner has been silent for 10 minutes. */
    @Scheduled(fixedDelay = 5000)
    public void closeAbandonedMeetings() {
        try {
            for (long id : meetings.closeAbandonedMeetings(System.currentTimeMillis())) {
                endMeeting(id);
                log.info("Closed abandoned meeting room={}", id);
            }
        } catch (SQLException failure) {
            log.error("Unable to close abandoned meetings", failure);
        }
    }

    /** Snapshot of the cumulative counters (reads are not atomic across fields; fine for monitoring). */
    public Stats stats() {
        int activeRooms = 0;
        for (RoomState state : roomStates.values()) {
            if (!state.peers.isEmpty()) {
                activeRooms++;
            }
        }
        return new Stats(connections.size(), activeRooms, audioRelayed.sum(), audioDropped.sum(),
            screenRelayed.sum(), screenDropped.sum(), maxQueue.get(), maxConnections, maxPerRoom);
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
