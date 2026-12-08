package com.pbl4.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** Test-side WebSocket client: queues text events and binary packets so tests can wait for specific ones. */
final class WsProbe implements WebSocket.Listener {
    private static final ObjectMapper JSON = new ObjectMapper();

    final BlockingQueue<String> texts = new LinkedBlockingQueue<>();
    final BlockingQueue<byte[]> packets = new LinkedBlockingQueue<>();
    final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
    private final StringBuilder text = new StringBuilder();
    WebSocket socket;
    /** When set (load tests), each complete binary frame is handed here on arrival instead of being queued. */
    volatile java.util.function.Consumer<byte[]> onPacket;

    static WsProbe connect(HttpClient client, int port, String ticket) throws Exception {
        var probe = new WsProbe();
        probe.socket = client.newWebSocketBuilder()
            .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws/classroom?ticket=" + ticket), probe)
            .get(5, TimeUnit.SECONDS);
        return probe;
    }

    @Override
    public void onOpen(WebSocket ws) {
        ws.request(1);
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        text.append(data);
        if (last) {
            texts.add(text.toString());
            text.setLength(0);
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
        byte[] chunk = new byte[data.remaining()];
        data.get(chunk);
        bytes.writeBytes(chunk);
        if (last) {
            var hook = onPacket;
            if (hook != null) {
                hook.accept(bytes.toByteArray());
            } else {
                packets.add(bytes.toByteArray());
            }
            bytes.reset();
        }
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
        closed.complete(status);
        return null;
    }

    @Override
    public void onError(WebSocket ws, Throwable error) {
        closed.complete(-1);
    }

    void send(String message) {
        socket.sendText(message, true).join();
    }

    /** Waits for the next event of the given type, skipping others. */
    JsonNode event(String type) throws Exception {
        for (int i = 0; i < 60; i++) {
            String message = texts.poll(3, TimeUnit.SECONDS);
            assertNotNull(message, "timed out waiting for " + type);
            JsonNode event = JSON.readTree(message);
            if (event.path("type").asText().equals(type)) {
                return event;
            }
        }
        throw new AssertionError(type + " missing");
    }

    /** Waits for the next event of the given type that was caused by the given user, skipping others. */
    JsonNode eventFor(String type, String username) throws Exception {
        for (int i = 0; i < 60; i++) {
            String message = texts.poll(3, TimeUnit.SECONDS);
            assertNotNull(message, "timed out waiting for " + type + " of " + username);
            JsonNode event = JSON.readTree(message);
            if (event.path("type").asText().equals(type) && event.path("username").asText().equals(username)) {
                return event;
            }
        }
        throw new AssertionError(type + " of " + username + " missing");
    }

    void join(long room) throws Exception {
        send("{\"type\":\"join\",\"roomId\":" + room + "}");
        event("joined");
    }
}
