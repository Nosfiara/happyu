package com.happyu.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Only unread counters and deduplication IDs; never message text, names or credentials. */
@Service(Service.Level.APP)
@State(name = "HappyuQqUnread", storages = @Storage(value = "happyu-qq-unread.xml", roamingType = RoamingType.DISABLED))
public final class HappyuQqUnreadState implements PersistentStateComponent<HappyuQqUnreadState.Options> {
    private static final int MAX_ACCOUNTS = 10, MAX_CONVERSATIONS = 1000, MAX_SEEN = 10000;
    private static final Pattern ACCOUNT = Pattern.compile("[1-9][0-9]{0,19}");
    private static final Pattern CONVERSATION = Pattern.compile("[gp]:[1-9][0-9]{0,19}");
    private Options options = new Options();

    public static HappyuQqUnreadState getInstance() { return ApplicationManager.getApplication().getService(HappyuQqUnreadState.class); }
    @Override public synchronized @NotNull Options getState() { return copy(options); }
    @Override public synchronized void loadState(@NotNull Options state) { options = copy(state); }

    public synchronized Account account(String id) {
        Account account = options.accounts.get(id);
        return account == null ? new Account() : copyAccount(account);
    }

    public synchronized Counter counter(String account, String conversation) {
        Account saved = options.accounts.get(account);
        Counter counter = saved == null ? null : saved.conversations.get(conversation);
        return counter == null ? new Counter() : copyCounter(counter);
    }

    /** Mutates only the small changed record; the IDE performs normal settings saves. */
    public synchronized void remember(String account, String conversation, long sequence, int count, boolean atLeast,
                                      long through, String marker) {
        if (!validAccount(account) || !validConversation(conversation)) return;
        Account saved = options.accounts.get(account);
        if (saved == null) { saved = new Account(); options.accounts.put(account, saved); }
        saved.sequence = Math.max(saved.sequence, safeSequence(sequence));
        Counter counter = saved.conversations.get(conversation);
        if (counter == null) { counter = new Counter(); saved.conversations.put(conversation, counter); }
        counter.count = Math.max(0, Math.min(10000, count)); counter.atLeast = atLeast || count > 10000;
        counter.through = Math.max(count > 0 ? 1 : 0, safeSequence(through));
        saved.sequence = Math.max(saved.sequence, counter.through);
        if (validMarker(marker)) saved.seen.add(marker);
        while (saved.seen.size() > MAX_SEEN) saved.seen.remove(saved.seen.iterator().next());
        while (saved.conversations.size() > MAX_CONVERSATIONS) saved.conversations.remove(saved.conversations.keySet().iterator().next());
        while (options.accounts.size() > MAX_ACCOUNTS) options.accounts.remove(options.accounts.keySet().iterator().next());
    }

    private static Options copy(Options source) {
        Options result = new Options();
        if (source.accounts != null) source.accounts.forEach((id, account) -> {
            if (validAccount(id) && account != null && result.accounts.size() < MAX_ACCOUNTS)
                result.accounts.put(id, copyAccount(account));
        });
        return result;
    }
    private static Account copyAccount(Account source) {
        Account result = new Account(); result.sequence = safeSequence(source.sequence);
        if (source.conversations != null) source.conversations.forEach((key, counter) -> {
            if (validConversation(key) && counter != null && result.conversations.size() < MAX_CONVERSATIONS) {
                Counter copy = copyCounter(counter); result.conversations.put(key, copy);
                result.sequence = Math.max(result.sequence, copy.through);
            }
        });
        if (source.seen != null) for (String marker : source.seen) {
            if (validMarker(marker) && result.seen.size() < MAX_SEEN) result.seen.add(marker);
        }
        return result;
    }
    private static Counter copyCounter(Counter source) {
        Counter result = new Counter(); result.count = Math.max(0, Math.min(10000, source.count));
        result.atLeast = source.atLeast || source.count > 10000;
        result.through = Math.max(result.count > 0 ? 1 : 0, safeSequence(source.through));
        return result;
    }
    private static long safeSequence(long value) { return Math.max(0, Math.min(1_000_000_000_000L, value)); }
    private static boolean validAccount(String value) { return value != null && ACCOUNT.matcher(value).matches(); }
    private static boolean validConversation(String value) { return value != null && CONVERSATION.matcher(value).matches(); }
    private static boolean validMarker(String marker) {
        if (marker == null) return false;
        int slash = marker.indexOf('/');
        return slash > 0 && validConversation(marker.substring(0, slash)) && marker.length() > slash + 1 && marker.length() <= slash + 129;
    }
    public static final class Options { public Map<String, Account> accounts = new LinkedHashMap<>(); }
    public static final class Account {
        public long sequence;
        public Map<String, Counter> conversations = new LinkedHashMap<>();
        public Set<String> seen = new LinkedHashSet<>();
    }
    public static final class Counter {
        public int count;
        public boolean atLeast;
        public long through;
    }
}
