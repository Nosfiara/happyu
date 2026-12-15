package com.happyu.qq;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.happyu.settings.HappyuQqSettings;
import com.happyu.settings.HappyuQqUnreadState;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.util.Disposer;

import java.net.URI;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import static com.happyu.qq.QqMessageStore.*;

/** One application-wide connection, used only while at least one QQ view exists. */
@Service(Service.Level.APP)
public final class HappyuQqService implements Disposable {
    private static final int HISTORY_PAGE_SIZE = 100;
    private final HappyuQqSettings settings = HappyuQqSettings.getInstance();
    private final QqMessageStore store = new QqMessageStore(HappyuQqUnreadState.getInstance());
    private final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "happyu-qq"); thread.setDaemon(true); return thread;
    });
    private final Set<String> images = new HashSet<>();
    private final Set<String> replies = new HashSet<>();
    private final Set<String> messageRequests = new HashSet<>();
    private final Map<String, CompletableFuture<Void>> sends = new HashMap<>();
    private final Set<CompletableFuture<Void>> sendResults = ConcurrentHashMap.newKeySet();
    private final java.util.ArrayDeque<JsonObject> earlyEvents = new java.util.ArrayDeque<>();
    private int earlyCharacters;
    private final OneBotConnection connection = new OneBotConnection(worker, new OneBotConnection.Listener() {
        @Override public void connected() { execute(HappyuQqService.this::bootstrap); }
        @Override public void disconnected() { execute(HappyuQqService.this::lost); }
        @Override public void event(JsonObject event) { execute(() -> receive(event)); }
    });
    private ScheduledFuture<?> retry;
    private long epoch;
    private int failures;
    private boolean connected;
    private boolean bootstrapping;
    private int contactsPending;
    private volatile boolean disposed;
    private String status = "打开 QQ 消息后连接本地桥接服务。";

    public HappyuQqService() {
        ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(HappyuQqSettings.TOPIC,
                () -> execute(() -> { synchronized (store) { store.clear(); } reconnectNow(); }));
    }
    public static HappyuQqService getInstance() { return ApplicationManager.getApplication().getService(HappyuQqService.class); }
    public void subscribe(Runnable listener, Disposable owner) {
        listeners.add(listener);
        Disposer.register(owner, () -> {
            listeners.remove(listener);
            execute(() -> { if (listeners.isEmpty()) { stop(); synchronized (store) { store.clear(); } } });
        });
        execute(() -> { if (!connected && !bootstrapping && retry == null) reconnectNow(); else changed(); });
    }
    public void reconnect() { execute(this::reconnectNow); }
    private void execute(Runnable action) {
        if (disposed) return;
        try { worker.execute(() -> { if (!disposed) action.run(); }); }
        catch (RejectedExecutionException ignored) { /* Application disposal. */ }
    }
    private void changed() { for (Runnable listener : listeners) listener.run(); }
    private void stop() {
        epoch++; connection.close();
        if (retry != null) retry.cancel(false); retry = null;
        synchronized (store) {
            connected = false; bootstrapping = false; contactsPending = 0; status = "QQ 连接已断开。";
            failSends();
            for (Conversation chat : store.conversations.values()) if (chat.loading) {
                chat.loading = false; chat.error = "连接已中断，可重新加载。"; chat.revision++;
            }
            for (Conversation chat : store.conversations.values()) for (JsonObject message : chat.messages.values()) {
                if (message.has("bodyLoading") && message.get("bodyLoading").getAsBoolean()) {
                    message.addProperty("bodyLoading", false); message.addProperty("bodyError", "连接已中断，可重新加载正文。");
                }
                for (JsonElement item : message.getAsJsonArray("segments")) {
                    JsonObject segment = item.getAsJsonObject();
                    if (string(segment, "type").equals("image") && segment.has("loading") && segment.get("loading").getAsBoolean()) {
                        segment.addProperty("loading", false); segment.addProperty("error", "图片加载已中断，请重试。");
                    }
                }
            }
        }
        images.clear(); replies.clear(); messageRequests.clear();
        earlyEvents.clear(); earlyCharacters = 0;
    }
    private void reconnectNow() {
        stop(); if (listeners.isEmpty()) return;
        synchronized (store) { status = "正在连接 QQ…"; bootstrapping = true; }
        changed();
        String endpoint = settings.getState().endpoint;
        try { connection.connect(URI.create(endpoint), settings.readToken(endpoint)); }
        catch (RuntimeException error) { lost(); }
    }
    private void lost() {
        if (listeners.isEmpty() || disposed) return;
        stop();
        int delay = Math.min(30, 1 << Math.min(5, failures++));
        synchronized (store) { status = "无法连接 QQ；请检查桥接端、地址与令牌。" + delay + " 秒后重连，也可点击重连。"; }
        changed(); retry = worker.schedule(this::reconnectNow, delay, TimeUnit.SECONDS);
    }
    private void bootstrap() {
        long generation = epoch;
        connection.request("get_login_info", new JsonObject()).whenCompleteAsync((data, error) -> {
            if (generation != epoch || disposed || listeners.isEmpty()) return;
            synchronized (store) {
                bootstrapping = false;
                if (error != null || !data.isJsonObject() || string(data.getAsJsonObject(), "user_id").isEmpty()) {
                    connected = false; status = "QQ 账号信息尚未就绪，请在桥接端登录后重连。"; changed(); return;
                }
                store.login(data.getAsJsonObject()); connected = true; failures = 0;
                for (JsonObject event : earlyEvents) if (belongsToCurrentAccount(event)) store.event(event);
                earlyEvents.clear(); earlyCharacters = 0;
                for (Conversation chat : store.conversations.values()) chat.error = "";
                status = "已连接 · " + store.selfName;
            }
            changed(); refreshContacts();
        }, worker);
    }
    public void refreshContacts() {
        execute(() -> {
            synchronized (store) { if (!connected || contactsPending > 0) return; contactsPending = 3; }
            long generation = epoch;
            for (String action : new String[]{"get_friend_list", "get_group_list", "get_recent_contact"}) {
                JsonObject params = new JsonObject(); if (action.equals("get_recent_contact")) params.addProperty("count", 100);
                connection.request(action, params).whenCompleteAsync((data, error) -> {
                    if (generation != epoch || disposed) return;
                    synchronized (store) {
                        contactsPending--;
                        if (error == null && data.isJsonArray()) {
                            if (action.equals("get_recent_contact")) store.recent(data.getAsJsonArray());
                            else store.contacts(data.getAsJsonArray(), action.equals("get_group_list"));
                        } else if (!action.equals("get_recent_contact")) status = "已连接，但部分会话未加载；可点击刷新会话重试。";
                    }
                    changed();
                }, worker);
            }
        });
    }
    private void receive(JsonObject event) {
        synchronized (store) {
            if (connected && !belongsToCurrentAccount(event)) return;
            if (string(event, "post_type").equals("meta_event")) {
                JsonObject bridgeStatus = object(event, "status");
                if (bridgeStatus.has("online") && !bridgeStatus.get("online").getAsBoolean()) {
                    connected = false; status = "QQ 已离线，请在桥接端重新登录。";
                } else if (!connected && !bootstrapping) { bootstrapping = true; bootstrap(); }
            } else if (connected) store.event(event);
            else if (!string(event, "self_id").isEmpty()) {
                int size = event.toString().length();
                if (size <= 1_000_000) {
                    earlyEvents.addLast(event); earlyCharacters += size;
                    while (earlyEvents.size() > 100 || earlyCharacters > 1_000_000) earlyCharacters -= earlyEvents.removeFirst().toString().length();
                }
            }
        }
        changed();
    }
    private boolean belongsToCurrentAccount(JsonObject event) {
        return !store.selfId.isEmpty() && store.selfId.equals(string(event, "self_id"));
    }
    public JsonObject snapshot(String selected) {
        synchronized (store) {
            if (selected.isEmpty()) selected = settings.selected(store.selfId);
            JsonObject result = store.snapshot(selected);
            if (contactsPending > 0 && !store.conversations.containsKey(selected)) {
                result.addProperty("selected", ""); result.add("messages", new JsonArray());
            }
            result.addProperty("connected", connected); result.addProperty("status", status);
            HappyuQqSettings.Position position = settings.position(store.selfId, string(result, "selected"));
            if (position != null) result.add("position", new Gson().toJsonTree(position));
            return result;
        }
    }
    public void position(String account, String key, HappyuQqSettings.Position position) {
        execute(() -> {
            synchronized (store) {
                if (!account.equals(store.selfId) || position == null || !store.conversations.containsKey(key)) return;
                settings.remember(store.selfId, key, position); store.anchor(key, position.bottom ? "" : position.id);
            }
        });
    }
    public void acknowledge(String account, String key, long through) {
        execute(() -> { synchronized (store) {
            Conversation chat = store.conversation(key);
            if (!account.equals(store.selfId) || chat == null || chat.hasLater) return;
            store.acknowledge(key, through);
        } changed(); });
    }
    public void history(String account, String key, String kind) {
        execute(() -> {
            Conversation chat; String cursor;
            synchronized (store) {
                chat = store.conversation(key);
                if (!account.equals(store.selfId) || !connected || chat == null || chat.loading
                        || !java.util.Set.of("initial", "earlier", "later", "latest", "refresh").contains(kind)) return;
                // Refresh an older window in place instead of merging a disconnected
                // latest page into it. Only the explicit latest action jumps the gap.
                cursor = kind.equals("earlier") ? store.oldestCursor(key)
                        : kind.equals("later") || chat.initialized && chat.hasLater && !kind.equals("latest")
                        ? store.newestCursor(key) : "";
                chat.loading = true; chat.error = ""; chat.loadKind = kind;
                chat.latestCancelled = false;
                HappyuQqSettings.Position saved = settings.position(store.selfId, key);
                if (chat.anchor.isEmpty() && saved != null && !saved.bottom) chat.anchor = saved.id;
            }
            changed();
            long generation = epoch;
            fetchHistory(chat, cursor, !kind.equals("later"), generation).whenCompleteAsync((rows, error) -> {
                if (generation != epoch || disposed) return;
                synchronized (store) {
                    if (store.conversation(key) != chat) return;
                    chat.loading = false; chat.revision++;
                    if (error != null || rows == null) {
                        chat.error = "消息未加载成功，请重试。请确认桥接端支持 NapCat 历史接口。";
                    } else if (!kind.equals("latest") || !chat.latestCancelled) {
                        store.history(key, rows, kind.equals("earlier") || kind.equals("later") || kind.equals("latest") ? kind : "merge");
                        // Native QQ can return fewer than requested while older pages still exist.
                        if (kind.equals("earlier") || cursor.isEmpty() && !kind.equals("later"))
                            chat.exhausted = rows.isEmpty() || !cursor.isEmpty() && cursor.equals(store.oldestCursor(key));
                        if (kind.equals("later") && chat.hasLater && cursor.equals(store.newestCursor(key)))
                            chat.error = "暂未返回后续消息，可重试或回到最新消息。";
                    }
                }
                changed();
            }, worker);
        });
    }
    private CompletableFuture<JsonArray> fetchHistory(Conversation chat, String cursor, boolean backwards, long generation) {
        JsonObject params = historyParams(chat, cursor, backwards);
        String action = chat.group ? "get_group_msg_history" : "get_friend_msg_history";
        return connection.request(action, params).thenComposeAsync(data -> {
            JsonArray rows = historyRows(data);
            if (!cursor.isEmpty() || generation != epoch || disposed) return CompletableFuture.completedFuture(rows);
            JsonObject newest = null; boolean missing = false;
            for (JsonElement entry : rows) if (entry.isJsonObject()) {
                JsonObject raw = entry.getAsJsonObject(), normalized = QqMessageStore.normalize(raw, store.selfId);
                if (normalized != null && normalized.get("incomplete").getAsBoolean()) missing = true;
                if (normalized != null && (newest == null || QqMessageStore.ORDER.compare(normalized, newest) >= 0)) newest = normalized;
            }
            if (!missing || newest == null) return CompletableFuture.completedFuture(rows);
            // getAioFirstViewLatestMsgs may return old metadata without bodies. Reading
            // backwards from the newest ID asks native QQ to materialize that page.
            String newestCursor = string(newest, "cursor");
            if (newestCursor.isEmpty()) return CompletableFuture.completedFuture(rows);
            return connection.request(action, historyParams(chat, newestCursor, true)).handleAsync((filled, error) -> {
                if (error == null) {
                    try { rows.addAll(historyRows(filled)); } catch (IllegalStateException ignored) { /* Keep the usable first response. */ }
                }
                return rows;
            }, worker);
        }, worker);
    }
    private static JsonObject historyParams(Conversation chat, String cursor, boolean backwards) {
        JsonObject params = new JsonObject(); params.addProperty(chat.group ? "group_id" : "user_id", chat.key.substring(2));
        params.addProperty("count", HISTORY_PAGE_SIZE);
        if (!cursor.isEmpty()) { params.addProperty("message_seq", cursor); params.addProperty("reverseOrder", backwards); }
        return params;
    }
    private static JsonArray historyRows(JsonElement data) {
        JsonElement rows = data != null && data.isJsonObject() ? data.getAsJsonObject().get("messages") : null;
        if (rows == null || !rows.isJsonArray()) throw new IllegalStateException("QQ 历史记录暂不可用。");
        return rows.getAsJsonArray();
    }
    public void message(String account, String key, String id) {
        execute(() -> {
            String identity = key + "/" + id;
            synchronized (store) {
                Conversation chat = store.conversation(key); JsonObject message = chat == null ? null : chat.messages.get(id);
                if (!store.selfId.equals(account) || !connected || message == null || !message.get("incomplete").getAsBoolean()
                        || !messageRequests.add(identity)) return;
                message.addProperty("bodyLoading", true); message.remove("bodyError");
            }
            changed(); long generation = epoch;
            JsonObject params = new JsonObject(); params.addProperty("message_id", id);
            connection.request("get_msg", params).whenCompleteAsync((data, error) -> {
                if (generation != epoch || disposed) return;
                synchronized (store) {
                    messageRequests.remove(identity);
                    Conversation chat = store.conversation(key); JsonObject current = chat == null ? null : chat.messages.get(id);
                    if (current == null) return;
                    current.addProperty("bodyLoading", false);
                    JsonObject raw = data != null && data.isJsonObject() ? data.getAsJsonObject() : new JsonObject();
                    String group = string(raw, "group_id");
                    if (error == null && id.equals(string(raw, "message_id"))
                            && (group.isEmpty() || group.equals("0") || key.equals("g:" + group)) && store.hydrate(key, raw)) {
                        JsonObject filled = chat.messages.get(id); filled.remove("bodyLoading"); filled.remove("bodyError");
                    } else {
                        JsonObject unfilled = chat.messages.get(id);
                        if (unfilled != null && unfilled.get("incomplete").getAsBoolean())
                            unfilled.addProperty("bodyError", "正文暂不可用，可稍后重试或在 QQ 中查看。");
                    }
                }
                changed();
            }, worker);
        });
    }
    public void cancelLatest(String account, String key) {
        execute(() -> { synchronized (store) {
            Conversation chat = store.conversation(key);
            if (account.equals(store.selfId) && chat != null) chat.latestCancelled = true;
        } });
    }
    /** Send only when explicitly submitted by the native composer; never retry a send. */
    public CompletableFuture<Void> sendText(String account, String key, String text) {
        if (text == null || text.isBlank() || text.length() > 5000)
            return CompletableFuture.failedFuture(new IllegalArgumentException("消息不能为空，且最多 5000 个字符。"));
        CompletableFuture<Void> result = new CompletableFuture<>();
        if (disposed) return CompletableFuture.failedFuture(new IllegalStateException("QQ 视图已关闭。"));
        sendResults.add(result);
        result.whenComplete((value, error) -> sendResults.remove(result));
        try {
            worker.execute(() -> {
                if (result.isDone()) return;
                Conversation chat;
                synchronized (store) {
                    chat = store.conversation(key);
                    if (disposed || !connected || !store.selfId.equals(account) || chat == null || listeners.isEmpty()) {
                        result.completeExceptionally(new IllegalStateException("QQ 尚未连接或会话已变更。")); return;
                    }
                    if (sends.containsKey(key)) {
                        result.completeExceptionally(new IllegalStateException("该会话正在发送消息，请稍候。")); return;
                    }
                    sends.put(key, result);
                }
                long generation = epoch;
                JsonObject params = new JsonObject();
                params.addProperty(chat.group ? "group_id" : "user_id", new java.math.BigInteger(key.substring(2)));
                params.addProperty("message", text); params.addProperty("auto_escape", true);
                connection.request(chat.group ? "send_group_msg" : "send_private_msg", params).whenCompleteAsync((data, error) -> {
                    synchronized (store) {
                        if (generation != epoch || disposed || sends.get(key) != result) return;
                        sends.remove(key);
                        String id = data != null && data.isJsonObject() ? string(data.getAsJsonObject(), "message_id") : "";
                        if (error != null || id.isEmpty() || id.length() > 128) {
                            result.completeExceptionally(new IllegalStateException("发送结果未确认，请先检查 QQ 会话再重试。")); return;
                        }
                        if (store.conversation(key) == chat && !chat.messages.containsKey(id)) {
                            JsonObject message = new JsonObject();
                            message.addProperty("post_type", "message_sent"); message.addProperty("message_type", chat.group ? "group" : "private");
                            message.addProperty("message_id", id); message.addProperty("user_id", account);
                            message.addProperty(chat.group ? "group_id" : "target_id", key.substring(2));
                            message.addProperty("time", System.currentTimeMillis() / 1000);
                            JsonObject author = new JsonObject(); author.addProperty("user_id", account); author.addProperty("nickname", store.selfName);
                            message.add("sender", author);
                            JsonObject segment = new JsonObject(), content = new JsonObject();
                            segment.addProperty("type", "text"); content.addProperty("text", text); segment.add("data", content);
                            JsonArray segments = new JsonArray(); segments.add(segment); message.add("message", segments);
                            store.event(message);
                        }
                        result.complete(null);
                    }
                    changed();
                }, worker);
            });
        } catch (RejectedExecutionException error) { result.completeExceptionally(new IllegalStateException("QQ 连接已关闭。")); }
        return result;
    }
    private void failSends() {
        for (CompletableFuture<Void> send : sendResults)
            send.completeExceptionally(new IllegalStateException("发送结果未确认，请先检查 QQ 会话再重试。"));
        sends.clear();
    }
    public void reply(String account, String key, String sourceId) {
        execute(() -> {
            String target;
            synchronized (store) {
                Conversation chat = store.conversation(key); JsonObject source = chat == null ? null : chat.messages.get(sourceId);
                target = source == null ? "" : string(source, "replyId");
                if (!account.equals(store.selfId) || !connected || target.isEmpty() || !replies.add(key + "/" + sourceId)) return;
                chat.error = "";
            }
            changed();
            long generation = epoch;
            JsonObject params = new JsonObject(); params.addProperty("message_id", target);
            connection.request("get_msg", params).whenCompleteAsync((data, error) -> {
                if (generation != epoch || disposed) return;
                synchronized (store) {
                    replies.remove(key + "/" + sourceId);
                    Conversation chat = store.conversation(key); if (chat == null) return;
                    JsonObject raw = data != null && data.isJsonObject() ? data.getAsJsonObject() : new JsonObject();
                    String groupId = string(raw, "group_id");
                    if (error != null || !target.equals(string(raw, "message_id")) || !groupId.isEmpty() && !groupId.equals("0") && !key.equals("g:" + groupId))
                        chat.error = "引用的消息尚不可用，可稍后重试。";
                    else {
                        JsonArray rows = new JsonArray(); rows.add(raw); store.history(key, rows, false);
                        chat.error = chat.messages.containsKey(target) ? "" : "引用的消息超出当前缓存范围，请上滑加载历史后重试。";
                    }
                }
                changed();
            }, worker);
        });
    }
    public boolean authorizeImage(String url) { synchronized (store) { return url.isEmpty() || store.allowsImage(url); } }
    public void image(String account, String key, String messageId, int index) {
        execute(() -> {
            JsonObject segment; String identity = key + "/" + messageId + "/" + index;
            synchronized (store) {
                Conversation chat = store.conversation(key); JsonObject message = chat == null ? null : chat.messages.get(messageId);
                if (!account.equals(store.selfId) || !connected || message == null || index < 0 || index >= message.getAsJsonArray("segments").size()) return;
                segment = message.getAsJsonArray("segments").get(index).getAsJsonObject();
                if (!string(segment, "type").equals("image") || string(segment, "file").isEmpty() || !images.add(identity)) return;
                segment.remove("error"); segment.addProperty("loading", true);
            }
            changed(); long generation = epoch;
            JsonObject params = new JsonObject(); params.addProperty("file", string(segment, "file"));
            connection.request("get_image", params).whenCompleteAsync((data, error) -> {
                if (generation != epoch || disposed) return;
                synchronized (store) {
                    images.remove(identity); segment.addProperty("loading", false);
                    Conversation chat = store.conversation(key);
                    JsonObject message = chat == null ? null : chat.messages.get(messageId);
                    if (message == null || index >= message.getAsJsonArray("segments").size()) return;
                    JsonObject current = message.getAsJsonArray("segments").get(index).getAsJsonObject();
                    if (!string(current, "file").equals(string(segment, "file"))) return;
                    current.addProperty("loading", false);
                    String url = data != null && data.isJsonObject() ? first(safeImage(string(data.getAsJsonObject(), "url")), safeImage(string(data.getAsJsonObject(), "file"))) : "";
                    if (error == null && !url.isEmpty()) { current.addProperty("url", url); current.remove("error"); }
                    else current.addProperty("error", "图片地址不可用，可重试或在 QQ 中查看。");
                }
                changed();
            }, worker);
        });
    }
    @Override public void dispose() {
        disposed = true; listeners.clear(); connection.close();
        if (retry != null) retry.cancel(false);
        worker.shutdownNow(); synchronized (store) { failSends(); store.clear(); earlyEvents.clear(); images.clear(); replies.clear(); messageRequests.clear(); }
    }
}
