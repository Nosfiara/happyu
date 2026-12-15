package com.happyu.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** OneBot 11 client with a fixed action allowlist. Credentials never enter page scripts or URLs. */
public final class OneBotConnection implements AutoCloseable {
    static final Set<String> ACTIONS = Set.of("get_login_info", "get_friend_list", "get_group_list",
            "get_recent_contact", "get_friend_msg_history", "get_group_msg_history", "get_msg", "get_image",
            "send_private_msg", "send_group_msg");
    private static final int MAX_FRAME = 4_000_000;
    private final HttpClient http;
    private final ScheduledExecutorService scheduler;
    private final Listener listener;
    private final AtomicLong serial = new AtomicLong();
    private final Map<String, Pending> requests = new ConcurrentHashMap<>();
    private volatile long generation;
    private volatile WebSocket socket;
    private CompletableFuture<WebSocket> opening;
    private CompletableFuture<?> outbound = CompletableFuture.completedFuture(null);

    public OneBotConnection(ScheduledExecutorService scheduler, Listener listener) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build(), scheduler, listener);
    }

    OneBotConnection(HttpClient http, ScheduledExecutorService scheduler, Listener listener) {
        this.http = http;
        this.scheduler = scheduler;
        this.listener = listener;
    }

    public synchronized void connect(URI endpoint, String token) {
        close();
        long epoch = generation;
        WebSocket.Builder builder = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(5));
        if (token != null && !token.isBlank()) builder.header("Authorization", "Bearer " + token);
        AtomicBoolean ended = new AtomicBoolean();
        WebSocket.Listener handler = new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override public void onOpen(WebSocket webSocket) {
                synchronized (OneBotConnection.this) {
                    if (epoch != generation) { webSocket.abort(); return; }
                    socket = webSocket;
                }
                webSocket.request(1);
                listener.connected();
            }

            @Override public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                if (epoch != generation) return null;
                if (text.length() + data.length() > MAX_FRAME) { webSocket.abort(); end(); return null; }
                text.append(data);
                if (last) {
                    try {
                        JsonElement parsed = JsonParser.parseString(text.toString());
                        if (parsed.isJsonObject()) receive(parsed.getAsJsonObject());
                    } catch (RuntimeException ignored) { /* Never log payloads, messages, or credentials. */ }
                    text.setLength(0);
                }
                webSocket.request(1);
                return null;
            }

            @Override public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
                webSocket.request(1);
                return WebSocket.Listener.super.onPing(webSocket, message);
            }

            @Override public CompletionStage<?> onPong(WebSocket webSocket, ByteBuffer message) {
                webSocket.request(1); return null;
            }

            @Override public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                webSocket.request(1); return null;
            }

            @Override public CompletionStage<?> onClose(WebSocket webSocket, int code, String reason) { end(); return null; }
            @Override public void onError(WebSocket webSocket, Throwable error) { end(); }

            private void end() {
                if (epoch != generation || !ended.compareAndSet(false, true)) return;
                synchronized (OneBotConnection.this) {
                    if (epoch != generation) return;
                    socket = null;
                    failPending("QQ 连接已断开。");
                }
                listener.disconnected();
            }
        };
        opening = builder.buildAsync(endpoint, handler);
        opening.whenComplete((ws, error) -> {
            if (error != null && epoch == generation && ended.compareAndSet(false, true)) listener.disconnected();
        });
    }

    public synchronized CompletableFuture<JsonElement> request(String action, JsonObject params) {
        if (!ACTIONS.contains(action)) return CompletableFuture.failedFuture(new IllegalArgumentException("Unsupported QQ action"));
        WebSocket target = socket;
        if (target == null) return CompletableFuture.failedFuture(new IllegalStateException("QQ 尚未连接。"));
        if (requests.size() >= 32) return CompletableFuture.failedFuture(new IllegalStateException("QQ 请求较多，请稍后重试。"));
        String echo = "happyu-" + generation + "-" + serial.incrementAndGet();
        CompletableFuture<JsonElement> future = new CompletableFuture<>();
        ScheduledFuture<?> timeout = scheduler.schedule(() -> future.completeExceptionally(
                new IllegalStateException("QQ 请求超时，可重试。")), 10, TimeUnit.SECONDS);
        requests.put(echo, new Pending(future, timeout));
        future.whenComplete((value, error) -> { requests.remove(echo); timeout.cancel(false); });
        JsonObject frame = new JsonObject();
        frame.addProperty("action", action); frame.add("params", params); frame.addProperty("echo", echo);
        long epoch = generation;
        outbound = outbound.handle((value, error) -> null).thenCompose(ignored -> {
            if (epoch != generation || target != socket || future.isDone()) return CompletableFuture.completedFuture(null);
            return target.sendText(frame.toString(), true);
        }).whenComplete((value, error) -> {
            if (error != null) future.completeExceptionally(new IllegalStateException("QQ 请求发送失败。"));
        });
        return future;
    }

    private void receive(JsonObject frame) {
        JsonElement echo = frame.get("echo");
        if (echo != null && echo.isJsonPrimitive()) {
            Pending pending = requests.get(echo.getAsString());
            if (pending == null) return;
            int code = frame.has("retcode") ? frame.get("retcode").getAsInt() : -1;
            if (code == 0 && (!frame.has("status") || "ok".equals(frame.get("status").getAsString())))
                pending.future.complete(frame.has("data") ? frame.get("data") : com.google.gson.JsonNull.INSTANCE);
            else pending.future.completeExceptionally(new IllegalStateException("QQ 接口未成功返回（" + code + "），请重试或检查桥接端支持情况。"));
        } else if (frame.has("post_type")) listener.event(frame);
    }

    private void failPending(String error) {
        for (Pending pending : requests.values()) pending.future.completeExceptionally(new IllegalStateException(error));
        requests.clear();
    }

    @Override public synchronized void close() {
        generation++;
        WebSocket old = socket; socket = null;
        if (old != null) old.abort();
        if (opening != null) opening.cancel(true);
        opening = null;
        failPending("QQ 连接已关闭。");
        outbound = CompletableFuture.completedFuture(null);
    }

    private record Pending(CompletableFuture<JsonElement> future, ScheduledFuture<?> timeout) {}
    public interface Listener {
        void connected();
        void disconnected();
        void event(JsonObject event);
    }
}
