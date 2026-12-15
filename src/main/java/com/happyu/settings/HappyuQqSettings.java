package com.happyu.settings;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.NotNull;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

@Service(Service.Level.APP)
@State(name = "HappyuQq", storages = @Storage(value = "happyu-qq.xml", roamingType = RoamingType.DISABLED))
public final class HappyuQqSettings implements PersistentStateComponent<HappyuQqSettings.Options> {
    public static final String DEFAULT_ENDPOINT = "ws://127.0.0.1:3001/";
    public static final Topic<Listener> TOPIC = Topic.create("happyu QQ connection", Listener.class);
    private Options options = new Options();

    public static HappyuQqSettings getInstance() { return ApplicationManager.getApplication().getService(HappyuQqSettings.class); }
    @Override public synchronized @NotNull Options getState() { return copy(options); }
    @Override public synchronized void loadState(@NotNull Options state) { options = copy(state); }

    public static String normalizeEndpoint(String input) {
        try {
            URI uri = URI.create(input.strip());
            if (!("ws".equalsIgnoreCase(uri.getScheme()) || "wss".equalsIgnoreCase(uri.getScheme())) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getFragment() != null
                    || uri.getPort() > 65535 || uri.getPort() == 0) throw new IllegalArgumentException();
            return new URI(uri.getScheme().toLowerCase(java.util.Locale.ROOT), null, uri.getHost(), uri.getPort(),
                    uri.getPath() == null || uri.getPath().isEmpty() ? "/" : uri.getPath(), null, null).toString();
        } catch (Exception error) { throw new IllegalArgumentException("请输入 ws:// 或 wss:// 地址；令牌请单独填写，不能放在地址中。"); }
    }

    private static CredentialAttributes credentials(String endpoint) { return new CredentialAttributes("happyu QQ OneBot: " + endpoint); }
    public String readToken(String endpoint) { return PasswordSafe.getInstance().getPassword(credentials(endpoint)); }

    /** A null token leaves the credential for this endpoint unchanged. No token is serialized in options. */
    public void configure(String endpoint, String token) {
        endpoint = normalizeEndpoint(endpoint);
        if (token != null) PasswordSafe.getInstance().setPassword(credentials(endpoint), token.isEmpty() ? null : token);
        synchronized (this) { options.endpoint = endpoint; }
        ApplicationManager.getApplication().getMessageBus().syncPublisher(TOPIC).connectionChanged();
    }

    public synchronized void remember(String account, String conversation, Position position) {
        if (account.isEmpty() || conversation.isEmpty()) return;
        String key = account + "/" + conversation;
        options.positions.remove(key); options.positions.put(key, copyPosition(position));
        options.selected.put(account, conversation);
        while (options.positions.size() > 100) options.positions.remove(options.positions.keySet().iterator().next());
        while (options.selected.size() > 10) options.selected.remove(options.selected.keySet().iterator().next());
    }

    public synchronized Position position(String account, String conversation) {
        Position position = options.positions.get(account + "/" + conversation);
        return position == null ? null : copyPosition(position);
    }
    public synchronized String selected(String account) { return options.selected.getOrDefault(account, ""); }

    private static Options copy(Options source) {
        Options result = new Options();
        try { result.endpoint = normalizeEndpoint(source.endpoint); } catch (IllegalArgumentException ignored) { /* Use the default for corrupt settings. */ }
        if (source.positions != null) source.positions.forEach((key, p) -> {
            if (key != null && key.length() < 256 && p != null && result.positions.size() < 100) result.positions.put(key, copyPosition(p));
        });
        if (source.selected != null) source.selected.forEach((key, value) -> {
            if (key != null && value != null && key.length() < 128 && value.length() < 128 && result.selected.size() < 10) result.selected.put(key, value);
        });
        return result;
    }
    private static Position copyPosition(Position source) {
        Position result = new Position();
        result.id = source.id == null ? "" : source.id.substring(0, Math.min(128, source.id.length()));
        result.offset = Double.isFinite(source.offset) ? Math.max(-10000, Math.min(10000, source.offset)) : 0;
        result.top = Double.isFinite(source.top) ? Math.max(0, source.top) : 0;
        result.bottom = source.bottom;
        return result;
    }
    public interface Listener { void connectionChanged(); }
    public static final class Options {
        public String endpoint = DEFAULT_ENDPOINT;
        public Map<String, Position> positions = new LinkedHashMap<>();
        public Map<String, String> selected = new LinkedHashMap<>();
    }
    public static final class Position {
        public String id = "";
        public double offset;
        public double top;
        public boolean bottom = true;
    }
}
