package com.happyu.qq;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.happyu.settings.HappyuQqUnreadState;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Bounded, account-scoped memory cache. All access is serialized by the QQ service. */
final class QqMessageStore {
    static final int MAX_MESSAGES = 5000;
    static final int MAX_CHARACTERS = 5_000_000;
    static final int MAX_TOTAL_MESSAGES = 10000;
    static final int MAX_TOTAL_CHARACTERS = 10_000_000;
    private static final Pattern CQ = Pattern.compile("\\[CQ:([a-zA-Z_]+)((?:,[^\\]]*)?)\\]");
    static final Comparator<JsonObject> ORDER = Comparator.comparingLong((JsonObject m) -> number(m, "time"))
            .thenComparingLong(m -> number(m, "order"))
            .thenComparing(m -> string(m, "id"), QqMessageStore::compareIds);
    final Map<String, Conversation> conversations = new LinkedHashMap<>();
    private final LinkedHashSet<String> seen = new LinkedHashSet<>();
    private final HappyuQqUnreadState unreadState;
    String selfId = "";
    String selfName = "";
    private long arrival;
    private long access;

    QqMessageStore() { this(null); }
    QqMessageStore(HappyuQqUnreadState unreadState) { this.unreadState = unreadState; }

    void clear() { conversations.clear(); seen.clear(); selfId = ""; selfName = ""; arrival = 0; access = 0; }
    void login(JsonObject login) {
        String id = string(login, "user_id");
        boolean restore = !selfId.equals(id);
        if (!selfId.isEmpty() && !selfId.equals(id)) clear();
        selfId = id; selfName = string(login, "nickname");
        if (restore && unreadState != null) {
            HappyuQqUnreadState.Account saved = unreadState.account(id);
            arrival = Math.max(arrival, saved.sequence); seen.addAll(saved.seen);
        }
    }
    static String key(boolean group, String id) { return id.matches("[1-9][0-9]{0,19}") ? (group ? "g:" : "p:") + id : ""; }
    Conversation conversation(String key) { return conversations.get(key); }
    private Conversation ensure(String key, String name) {
        if (key.isEmpty()) return null;
        Conversation chat = conversations.computeIfAbsent(key, identity -> {
            Conversation created = new Conversation(identity);
            if (unreadState != null) {
                HappyuQqUnreadState.Counter saved = unreadState.counter(selfId, identity);
                created.restoredUnread = saved.count; created.restoredThrough = saved.through;
                created.lastArrival = saved.through; created.unreadAtLeast = saved.atLeast;
            }
            return created;
        });
        if (name != null && !name.isBlank()) chat.name = name.substring(0, Math.min(256, name.length()));
        while (conversations.size() > 1000) {
            String remove = conversations.values().stream().filter(c -> c != chat)
                    .min(Comparator.comparingLong(c -> c.access)).orElseThrow().key;
            conversations.remove(remove);
        }
        return chat;
    }
    void contacts(JsonArray contacts, boolean group) {
        for (JsonElement row : contacts) if (row.isJsonObject()) {
            JsonObject data = row.getAsJsonObject();
            ensure(key(group, string(data, group ? "group_id" : "user_id")), group ? string(data, "group_name")
                    : first(string(data, "remark"), string(data, "nickname")));
        }
    }
    void recent(JsonArray contacts) {
        for (JsonElement item : contacts) if (item.isJsonObject()) {
            JsonObject data = item.getAsJsonObject();
            long type = number(data, "chatType");
            if (type != 1 && type != 2) continue;
            String key = key(type == 2, string(data, "peerUin"));
            Conversation chat = ensure(key, first(string(data, "remark"), string(data, "peerName")));
            if (chat == null) continue;
            chat.lastTime = Math.max(chat.lastTime, number(data, "msgTime"));
            if (data.has("lastestMsg") && data.get("lastestMsg").isJsonObject()) {
                merge(chat, data.getAsJsonObject("lastestMsg"), false); trim(chat, false);
            }
        }
        trimGlobal("");
    }
    void event(JsonObject event) {
        String type = string(event, "post_type");
        if (type.equals("notice")) {
            if (List.of("group_recall", "friend_recall").contains(string(event, "notice_type"))) {
                String id = string(event, "message_id");
                String key = key(event.has("group_id"), string(event, event.has("group_id") ? "group_id" : "user_id"));
                Conversation chat = conversations.get(key);
                JsonObject old = chat == null ? null : chat.messages.get(id);
                if (old != null) { old.addProperty("recalled", true); old.addProperty("incomplete", false); old.addProperty("text", "[消息已撤回]"); old.add("segments", new JsonArray()); trim(chat, false); }
            }
            return;
        }
        if (!(type.equals("message") || type.equals("message_sent"))) return;
        boolean group = string(event, "message_type").equals("group");
        String peer = string(event, group ? "group_id" : "user_id");
        if (!group && (peer.equals(selfId) || type.equals("message_sent"))) peer = first(string(event, "target_id"), peer);
        String key = key(group, peer);
        JsonObject sender = object(event, "sender");
        Conversation chat = ensure(key, group ? string(event, "group_name")
                : !conversations.containsKey(key) && !string(event, "user_id").equals(selfId) ? first(string(sender, "card"), string(sender, "nickname")) : "");
        if (chat == null) return;
        // While reading an older window, record live arrivals without creating a
        // disconnected latest-message island at its end. Forward paging fills the gap.
        JsonObject tail = edge(chat, false);
        boolean behind = chat.hasLater;
        merge(chat, event, true);
        JsonObject received = chat.messages.get(string(event, "message_id"));
        if (behind && tail != null && received != null && ORDER.compare(received, tail) > 0)
            chat.messages.remove(string(received, "id"));
        trim(chat, false); trimGlobal(chat.key);
    }
    int history(String key, JsonArray rows, boolean latest) {
        return history(key, rows, latest ? "latest" : "merge");
    }
    int history(String key, JsonArray rows, String direction) {
        Conversation chat = conversations.get(key); if (chat == null) return 0;
        boolean replace = direction.equals("latest") && chat.hasLater;
        LinkedHashSet<String> returned = new LinkedHashSet<>();
        int added = 0;
        for (JsonElement row : rows) if (row.isJsonObject()) {
            JsonObject raw = row.getAsJsonObject();
            returned.add(string(raw, "message_id"));
            if (!chat.messages.containsKey(string(raw, "message_id"))) added++;
            merge(chat, raw, false);
        }
        if (replace && !returned.isEmpty()) {
            chat.messages.keySet().retainAll(returned);
            chat.exhausted = false;
        }
        chat.initialized = true; chat.access = ++access;
        trim(chat, direction); trimGlobal(key); return added;
    }
    private void merge(Conversation chat, JsonObject raw, boolean incoming) {
        JsonObject message = normalize(raw, selfId);
        if (message == null) return;
        String id = string(message, "id");
        String seenKey = chat.key + "/" + id;
        boolean known = seen.contains(seenKey);
        seen.add(seenKey);
        while (seen.size() > 10000) seen.remove(seen.iterator().next());
        JsonObject previous = chat.messages.get(id);
        if (previous != null) {
            if (previous.has("recalled") && previous.get("recalled").getAsBoolean()
                    || message.get("incomplete").getAsBoolean() && !previous.get("incomplete").getAsBoolean()) {
                message = previous.deepCopy();
            } else {
                if (number(message, "time") == 0) message.addProperty("time", number(previous, "time"));
                if (number(message, "order") == 0) message.addProperty("order", number(previous, "order"));
                if (string(message, "senderId").isEmpty()) {
                    message.addProperty("senderId", string(previous, "senderId"));
                    message.addProperty("author", string(previous, "author"));
                    message.addProperty("self", previous.get("self").getAsBoolean());
                }
            }
        }
        long seq = previous == null ? 0 : number(previous, "arrival");
        if (incoming && !known && !message.get("self").getAsBoolean()) {
            seq = ++arrival; chat.unread.add(seq); chat.lastArrival = seq;
            while (chat.restoredUnread + chat.unread.size() > 10000) {
                if (chat.restoredUnread > 0) chat.restoredUnread--; else chat.unread.pollFirst();
                chat.unreadAtLeast = true;
            }
        }
        message.addProperty("arrival", seq); chat.messages.put(id, message);
        if (chat.newestKnown == null || ORDER.compare(message, chat.newestKnown) > 0) {
            chat.newestKnown = new JsonObject();
            for (String field : List.of("id", "time", "order")) chat.newestKnown.add(field, message.get(field));
        }
        chat.lastTime = Math.max(chat.lastTime, number(message, "time"));
        rememberUnread(chat, seenKey);
    }
    void acknowledge(String key, long through) {
        Conversation chat = conversations.get(key); if (chat == null) return;
        chat.unread.headSet(Math.max(0, through), true).clear();
        if (through >= chat.restoredThrough) chat.restoredUnread = 0;
        if (through >= chat.lastArrival) chat.unreadAtLeast = false;
        rememberUnread(chat, "");
    }
    private void rememberUnread(Conversation chat, String marker) {
        if (unreadState != null) unreadState.remember(selfId, chat.key, arrival,
                chat.restoredUnread + chat.unread.size(), chat.unreadAtLeast, chat.lastArrival, marker);
    }
    String oldestCursor(String key) {
        Conversation chat = conversations.get(key);
        return cursor(chat == null ? null : edge(chat, true));
    }
    String newestCursor(String key) {
        Conversation chat = conversations.get(key);
        return cursor(chat == null ? null : edge(chat, false));
    }
    private static String cursor(JsonObject message) {
        return message == null ? "" : first(string(message, "cursor"), string(message, "id"));
    }
    private static JsonObject edge(Conversation chat, boolean oldest) {
        return (oldest ? chat.messages.values().stream().min(ORDER) : chat.messages.values().stream().max(ORDER)).orElse(null);
    }
    boolean hydrate(String key, JsonObject raw) {
        Conversation chat = conversations.get(key); if (chat == null) return false;
        merge(chat, raw, false); trim(chat, false); trimGlobal(key);
        JsonObject message = chat.messages.get(string(raw, "message_id"));
        return message != null && !message.get("incomplete").getAsBoolean();
    }
    void anchor(String key, String id) {
        Conversation chat = conversations.get(key); if (chat != null) { chat.anchor = id; chat.access = ++access; }
    }
    private void trim(Conversation chat, boolean latest) {
        trim(chat, latest ? "latest" : "merge");
    }
    private void trim(Conversation chat, String direction) {
        List<JsonObject> sorted = new ArrayList<>(chat.messages.values()); sorted.sort(ORDER);
        JsonObject head = sorted.isEmpty() ? null : sorted.get(0);
        int index = 0;
        for (int i = 0; i < sorted.size(); i++) if (string(sorted.get(i), "id").equals(chat.anchor)) { index = i; break; }
        boolean earlier = direction.equals("earlier");
        boolean newer = direction.equals("later") || direction.equals("latest");
        int start = earlier ? 0 : newer || chat.anchor.isEmpty() ? Math.max(0, sorted.size() - MAX_MESSAGES)
                : Math.max(0, Math.min(index - 100, sorted.size() - MAX_MESSAGES));
        sorted = new ArrayList<>(sorted.subList(start, Math.min(sorted.size(), start + MAX_MESSAGES)));
        int chars = sorted.stream().mapToInt(m -> m.toString().length()).sum();
        while (chars > MAX_CHARACTERS && sorted.size() > 1) {
            int remove = !earlier && (newer || chat.anchor.isEmpty()
                    || string(sorted.get(sorted.size() - 1), "id").equals(chat.anchor)) ? 0 : sorted.size() - 1;
            chars -= sorted.remove(remove).toString().length();
        }
        chat.messages.clear(); for (JsonObject message : sorted) chat.messages.put(string(message, "id"), message);
        chat.characters = chars;
        if (head != null && !chat.messages.containsKey(string(head, "id"))) chat.exhausted = false;
        JsonObject tail = sorted.isEmpty() ? null : sorted.get(sorted.size() - 1);
        chat.hasLater = chat.newestKnown != null && (tail == null || ORDER.compare(tail, chat.newestKnown) < 0);
    }
    private void trimGlobal(String keep) {
        int total = conversations.values().stream().mapToInt(c -> c.messages.size()).sum();
        int characters = conversations.values().stream().mapToInt(c -> c.characters).sum();
        List<Conversation> ordered = conversations.values().stream().filter(c -> !c.key.equals(keep))
                .sorted(Comparator.comparingLong(c -> c.access)).toList();
        for (Conversation chat : ordered) {
            if (total <= MAX_TOTAL_MESSAGES && characters <= MAX_TOTAL_CHARACTERS) break;
            total -= chat.messages.size(); characters -= chat.characters;
            chat.messages.clear(); chat.characters = 0; chat.initialized = false; chat.exhausted = false; chat.hasLater = false;
        }
    }
    JsonObject snapshot(String selected) {
        JsonObject result = new JsonObject();
        result.addProperty("account", selfId); result.addProperty("accountName", selfName);
        result.addProperty("maxMessages", MAX_MESSAGES);
        JsonArray contacts = new JsonArray();
        for (Conversation chat : conversations.values().stream().sorted(Comparator
                .comparingLong((Conversation c) -> c.lastTime).reversed().thenComparing(c -> c.name)).toList()) {
            JsonObject c = new JsonObject(); c.addProperty("key", chat.key); c.addProperty("name", chat.name);
            c.addProperty("group", chat.group); c.addProperty("unread", chat.restoredUnread + chat.unread.size()); c.addProperty("atLeast", chat.unreadAtLeast);
            contacts.add(c);
        }
        result.add("conversations", contacts);
        String chosen = conversations.containsKey(selected) ? selected : contacts.isEmpty() ? "" : string(contacts.get(0).getAsJsonObject(), "key");
        result.addProperty("selected", chosen);
        Conversation chat = conversations.get(chosen);
        JsonArray messages = new JsonArray();
        if (chat != null) {
            for (JsonObject message : chat.messages.values()) messages.add(message.deepCopy());
            result.addProperty("loading", chat.loading); result.addProperty("loadKind", chat.loadKind); result.addProperty("error", chat.error);
            result.addProperty("initialized", chat.initialized); result.addProperty("exhausted", chat.exhausted);
            result.addProperty("revision", chat.revision); result.addProperty("lastArrival", chat.lastArrival);
            result.addProperty("hasLater", chat.hasLater);
        }
        result.add("messages", messages); return result;
    }
    boolean allowsImage(String url) {
        if (safeImage(url).isEmpty()) return false;
        return conversations.values().stream().flatMap(c -> c.messages.values().stream()).anyMatch(m -> {
            for (JsonElement segment : m.getAsJsonArray("segments")) if (url.equals(string(segment.getAsJsonObject(), "url"))) return true;
            return false;
        });
    }
    static JsonObject normalize(JsonObject raw, String selfId) {
        String id = string(raw, "message_id"); if (id.isBlank() || id.length() > 128) return null;
        JsonObject result = new JsonObject(); result.addProperty("id", id); result.addProperty("time", number(raw, "time"));
        result.addProperty("cursor", limit(first(string(raw, "message_seq"), id), 128));
        result.addProperty("order", number(raw, "real_seq"));
        String senderId = string(raw, "user_id"); JsonObject sender = object(raw, "sender");
        senderId = first(string(sender, "user_id"), senderId);
        result.addProperty("senderId", senderId); result.addProperty("author", limit(first(string(sender, "card"), string(sender, "nickname"), senderId, "未知成员"), 256));
        result.addProperty("self", string(raw, "post_type").equals("message_sent") || !selfId.isEmpty() && selfId.equals(senderId));
        JsonArray rawSegments = rawSegments(raw);
        JsonArray segments = new JsonArray(); StringBuilder text = new StringBuilder();
        for (JsonElement element : rawSegments) {
            if (!element.isJsonObject() || segments.size() >= 64 || text.length() >= 30000) break;
            JsonObject rawSegment = element.getAsJsonObject(); String type = string(rawSegment, "type"); JsonObject data = object(rawSegment, "data");
            JsonObject segment = new JsonObject(); segment.addProperty("type", type);
            String label;
            switch (type) {
                case "text" -> { label = limit(string(data, "text"), 30000 - text.length()); if (label.isEmpty()) continue; segment.addProperty("text", label); }
                case "image" -> {
                    label = "[图片]"; segment.addProperty("name", limit(first(string(data, "summary"), "图片"), 128));
                    segment.addProperty("url", first(safeImage(string(data, "url")), safeImage(string(data, "file"))));
                    segment.addProperty("file", limit(string(data, "file"), 1024));
                }
                case "reply" -> { label = ""; result.addProperty("replyId", limit(string(data, "id"), 128)); continue; }
                case "at" -> { label = "@" + (string(data, "qq").equals("all") ? "全体成员" : limit(string(data, "qq"), 128)); segment.addProperty("text", label); }
                case "face" -> { label = "[表情 " + limit(string(data, "id"), 32) + "]"; segment.addProperty("text", label); }
                case "file" -> { label = "[文件] " + limit(first(string(data, "name"), string(data, "file")), 256); segment.addProperty("text", label); }
                case "record" -> { label = "[语音]"; segment.addProperty("text", label); }
                case "video" -> { label = "[视频]"; segment.addProperty("text", label); }
                case "forward" -> { label = "[合并转发消息]"; segment.addProperty("text", label); }
                case "json", "xml" -> { label = "[卡片消息]"; segment.addProperty("text", label); }
                default -> { label = "[非文本消息]"; segment.addProperty("text", label); }
            }
            text.append(label); segments.add(segment);
        }
        result.add("segments", segments); result.addProperty("text", text.toString());
        result.addProperty("incomplete", segments.isEmpty() && string(result, "replyId").isEmpty()); return result;
    }
    private static JsonArray rawSegments(JsonObject raw) {
        JsonElement source = raw.get("message");
        if (source != null && source.isJsonArray()) {
            JsonArray array = source.getAsJsonArray();
            boolean meaningful = false;
            for (JsonElement entry : array) if (entry.isJsonObject()) {
                JsonObject segment = entry.getAsJsonObject();
                if (!string(segment, "type").isEmpty() && (!string(segment, "type").equals("text")
                        || !string(object(segment, "data"), "text").isEmpty())) { meaningful = true; break; }
            }
            if (meaningful) return array;
        } else if (source != null && source.isJsonPrimitive() && source.getAsJsonPrimitive().isString() && !source.getAsString().isEmpty()) {
            return cq(source.getAsString());
        }
        return cq(string(raw, "raw_message"));
    }
    static JsonArray cq(String text) {
        JsonArray result = new JsonArray(); Matcher matcher = CQ.matcher(limit(text, 50000)); int cursor = 0;
        while (matcher.find() && result.size() < 64) {
            if (matcher.start() > cursor) result.add(segment("text", "text", decode(text.substring(cursor, matcher.start()))));
            JsonObject entry = new JsonObject(); entry.addProperty("type", matcher.group(1)); JsonObject data = new JsonObject();
            for (String pair : matcher.group(2).split(",")) {
                int separator = pair.indexOf('='); if (separator > 0) data.addProperty(pair.substring(0, separator), decode(pair.substring(separator + 1)));
            }
            entry.add("data", data); result.add(entry); cursor = matcher.end();
        }
        if (cursor < text.length() && result.size() < 64) result.add(segment("text", "text", decode(limit(text.substring(cursor), 30000))));
        return result;
    }
    private static JsonObject segment(String type, String key, String value) {
        JsonObject result = new JsonObject(), data = new JsonObject(); result.addProperty("type", type); data.addProperty(key, value); result.add("data", data); return result;
    }
    private static String decode(String value) { return value.replace("&#91;", "[").replace("&#93;", "]").replace("&#44;", ",").replace("&amp;", "&"); }
    static String safeImage(String value) { return safeWebUrl(value, false); }
    static String safeLink(String value) { return safeWebUrl(value, true); }
    private static String safeWebUrl(String value, boolean fragment) {
        if (value.length() > 8192) return "";
        try {
            URI uri = URI.create(value);
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null || uri.getUserInfo() != null) return "";
            String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            int port = uri.getPort();
            return scheme + "://" + uri.getHost().toLowerCase(java.util.Locale.ROOT)
                    + (port < 0 || port == (scheme.equals("https") ? 443 : 80) ? "" : ":" + port)
                    + (uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath())
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())
                    + (!fragment || uri.getRawFragment() == null ? "" : "#" + uri.getRawFragment());
        }
        catch (IllegalArgumentException error) { return ""; }
    }
    static JsonObject object(JsonObject value, String name) { JsonElement field = value.get(name); return field != null && field.isJsonObject() ? field.getAsJsonObject() : new JsonObject(); }
    static String string(JsonObject value, String name) { JsonElement field = value.get(name); return field != null && field.isJsonPrimitive() ? field.getAsString() : ""; }
    static long number(JsonObject value, String name) { try { return Long.parseLong(string(value, name)); } catch (NumberFormatException ignored) { return 0; } }
    static String first(String... values) { for (String value : values) if (!value.isBlank()) return value; return ""; }
    private static String limit(String value, int length) { return value.substring(0, Math.min(length, value.length())); }
    private static int compareIds(String a, String b) {
        try { return new java.math.BigInteger(a).compareTo(new java.math.BigInteger(b)); }
        catch (NumberFormatException ignored) { return a.compareTo(b); }
    }
    static final class Conversation {
        final String key;
        final boolean group;
        String name;
        final Map<String, JsonObject> messages = new LinkedHashMap<>();
        final TreeSet<Long> unread = new TreeSet<>();
        String anchor = "";
        boolean unreadAtLeast;
        boolean initialized;
        boolean loading;
        boolean exhausted;
        boolean hasLater;
        JsonObject newestKnown;
        boolean latestCancelled;
        String loadKind = "";
        String error = "";
        int characters;
        long revision;
        long lastTime;
        long lastArrival;
        int restoredUnread;
        long restoredThrough;
        long access;
        Conversation(String key) { this.key = key; group = key.startsWith("g:"); name = (group ? "群 " : "QQ ") + key.substring(2); }
    }
}
