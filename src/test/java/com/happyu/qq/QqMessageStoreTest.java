package com.happyu.qq;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import junit.framework.TestCase;
import com.happyu.settings.HappyuQqUnreadState;

public final class QqMessageStoreTest extends TestCase {
    private QqMessageStore store;
    @Override protected void setUp() {
        store = new QqMessageStore(); store.login(json("{user_id:'1000',nickname:'Me'}"));
        store.contacts(JsonParser.parseString("[{user_id:'2000',nickname:'Friend',remark:'Alias'}]").getAsJsonArray(), false);
        store.contacts(JsonParser.parseString("[{group_id:'3000',group_name:'Group'}]").getAsJsonArray(), true);
    }
    static JsonObject json(String text) { return JsonParser.parseString(text).getAsJsonObject(); }
    static JsonObject message(long id, boolean group) {
        JsonObject result = json("{post_type:'message',message_type:'private',user_id:'2000',sender:{user_id:'2000',nickname:'Friend'},message:[{type:'text',data:{text:'body'}}]}");
        result.addProperty("self_id", "1000");
        result.addProperty("message_id", Long.toString(id)); result.addProperty("time", id);
        if (group) { result.addProperty("message_type", "group"); result.addProperty("group_id", "3000"); }
        return result;
    }
    public void testSegmentsCqAndLongIdsStayTextAndNeverBecomeHtml() {
        JsonObject raw = message(9_007_199_254_740_993L, false);
        raw.addProperty("message", "&lt;img&gt;[CQ:reply,id=9007199254740994][CQ:at,qq=all][CQ:image,file=abc,url=https://example.com/i?a=1&#44;2][CQ:face,id=14]");
        JsonObject result = QqMessageStore.normalize(raw, "1000");
        assertEquals("9007199254740993", result.get("id").getAsString());
        assertEquals("9007199254740994", result.get("replyId").getAsString());
        assertTrue(result.get("text").getAsString().contains("@全体成员"));
        assertEquals("https://example.com/i?a=1,2", result.getAsJsonArray("segments").get(2).getAsJsonObject().get("url").getAsString());
        assertEquals("", QqMessageStore.safeImage("file:///C:/secret"));
        assertEquals("", QqMessageStore.safeImage("javascript:alert(1)"));
        assertEquals("", QqMessageStore.safeImage("https://name:secret@example.com/i"));
    }
    public void testHistoryEventsEditsAndPartialAcknowledgementsDoNotDoubleCount() {
        JsonArray history = new JsonArray(); history.add(message(1, false)); store.history("p:2000", history, false);
        store.event(message(1, false)); store.event(message(2, false)); store.event(message(2, false)); store.event(message(3, false));
        assertEquals(2, store.conversation("p:2000").unread.size());
        store.acknowledge("p:2000", 1);
        assertEquals(1, store.conversation("p:2000").unread.size());
        assertEquals(3, store.conversation("p:2000").messages.size());
        store.acknowledge("p:2000", 2); assertTrue(store.conversation("p:2000").unread.isEmpty());
    }
    public void testOwnPrivateMessagesUseTargetAndNeverIncreaseUnread() {
        JsonObject raw = message(1, false); raw.addProperty("post_type", "message_sent"); raw.addProperty("user_id", "1000");
        raw.addProperty("target_id", "2000"); raw.getAsJsonObject("sender").addProperty("user_id", "1000");
        store.event(raw);
        assertEquals(1, store.conversation("p:2000").messages.size());
        assertTrue(store.conversation("p:2000").messages.get("1").get("self").getAsBoolean());
        assertTrue(store.conversation("p:2000").unread.isEmpty());
    }
    public void testEvictionCannotMakeAnIncomingMessageNewAgainAndLatestCanOverrideHistoricalWindow() {
        JsonArray rows = new JsonArray(); for (int i = 1; i <= QqMessageStore.MAX_MESSAGES; i++) rows.add(message(i, false));
        store.history("p:2000", rows, false); store.anchor("p:2000", "100");
        long next = QqMessageStore.MAX_MESSAGES + 1L; store.event(message(next, false));
        assertEquals(QqMessageStore.MAX_MESSAGES, store.conversation("p:2000").messages.size());
        assertFalse(store.conversation("p:2000").messages.containsKey(Long.toString(next)));
        store.event(message(next, false)); assertEquals(1, store.conversation("p:2000").unread.size());
        JsonArray latest = new JsonArray(); latest.add(message(next + 1000, false)); store.history("p:2000", latest, true);
        assertTrue(store.conversation("p:2000").messages.containsKey(Long.toString(next + 1000)));
        assertEquals(1, store.conversation("p:2000").unread.size());
    }
    public void testAccountsAreIsolatedAndSnapshotsAreDetached() {
        store.event(message(1, true)); JsonObject snapshot = store.snapshot("g:3000");
        snapshot.getAsJsonArray("messages").get(0).getAsJsonObject().addProperty("text", "changed");
        assertEquals("body", store.conversation("g:3000").messages.get("1").get("text").getAsString());
        store.login(json("{user_id:'9999',nickname:'Other'}"));
        assertTrue(store.conversations.isEmpty()); assertEquals("9999", store.selfId);
    }
    public void testHistoryWindowMovesInBothDirectionsPastCapacityAndKeepsLiveArrivalsOutsideTheGap() {
        JsonArray rows = new JsonArray();
        for (int i = 1001; i <= 6000; i++) rows.add(message(i, false));
        store.history("p:2000", rows, true); store.anchor("p:2000", "1050");
        for (int end = 1000; end >= 800; end -= 100) {
            JsonArray page = new JsonArray(); for (int i = end - 99; i <= end; i++) page.add(message(i, false));
            store.history("p:2000", page, "earlier");
            assertEquals(Integer.toString(end - 99), store.oldestCursor("p:2000"));
            assertTrue(store.conversation("p:2000").messages.containsKey("1050"));
            assertEquals(QqMessageStore.MAX_MESSAGES, store.conversation("p:2000").messages.size());
            assertTrue(store.snapshot("p:2000").get("hasLater").getAsBoolean());
        }
        store.event(message(6001, false)); store.event(message(6001, false));
        assertEquals("5700", store.newestCursor("p:2000")); assertEquals(1, unread(store));
        for (int start = 5701; start <= 6001; start += 100) {
            store.anchor("p:2000", Integer.toString(start - 10));
            store.conversation("p:2000").exhausted = true;
            JsonArray page = new JsonArray(); for (int i = start; i <= Math.min(start + 99, 6001); i++) page.add(message(i, false));
            store.history("p:2000", page, "later");
            assertFalse(store.conversation("p:2000").exhausted);
            assertTrue(store.conversation("p:2000").messages.containsKey(Integer.toString(start - 10)));
            assertEquals(QqMessageStore.MAX_MESSAGES, store.conversation("p:2000").messages.size());
        }
        assertFalse(store.conversation("p:2000").hasLater); assertEquals("6001", store.newestCursor("p:2000"));
        assertEquals(1, unread(store));
    }
    public void testCharacterBudgetAlsoMovesWithHistoryAndLatestDropsDisconnectedOldWindows() {
        JsonArray rows = new JsonArray();
        for (int i = 101; i <= 200; i++) {
            JsonObject raw = message(i, false); raw.addProperty("message", "x".repeat(30000)); rows.add(raw);
        }
        store.history("p:2000", rows, true);
        String oldHead = store.oldestCursor("p:2000"); store.anchor("p:2000", oldHead);
        JsonArray page = new JsonArray();
        for (int i = 1; i <= 10; i++) { JsonObject raw = message(i, false); raw.addProperty("message", "x".repeat(30000)); page.add(raw); }
        store.history("p:2000", page, "earlier");
        assertEquals("1", store.oldestCursor("p:2000"));
        assertTrue(store.conversation("p:2000").messages.containsKey(oldHead));
        assertTrue(store.conversation("p:2000").characters <= QqMessageStore.MAX_CHARACTERS);
        assertTrue(store.conversation("p:2000").hasLater);
        JsonArray latest = new JsonArray(); latest.add(message(201, false)); latest.add(message(202, false));
        store.history("p:2000", latest, true);
        assertEquals(2, store.conversation("p:2000").messages.size());
        assertFalse(store.conversation("p:2000").hasLater);
    }
    public void testRecallRemovesBodyAndImageAuthorizationIsRestrictedToCachedMessageUrls() {
        JsonObject image = message(1, true);
        image.add("message", JsonParser.parseString("[{type:'image',data:{url:'https://example.com/image',file:'image.png'}}]"));
        store.event(image); assertTrue(store.allowsImage("https://example.com/image")); assertFalse(store.allowsImage("https://example.com/other"));
        store.event(json("{post_type:'notice',notice_type:'group_recall',group_id:'3000',message_id:'1'}"));
        assertEquals("[消息已撤回]", store.conversation("g:3000").messages.get("1").get("text").getAsString());
        assertFalse(store.allowsImage("https://example.com/image"));
    }
    public void testRecentContactsMatchGroupsAndPrivateConversations() {
        JsonArray rows = JsonParser.parseString("[{chatType:2,peerUin:'3000',peerName:'Group',msgTime:'42'},"
                + "{chatType:1,peerUin:'2000',peerName:'Friend',remark:'Alias',msgTime:'99'}, {chatType:99,peerUin:'123'}]").getAsJsonArray();
        store.recent(rows); JsonObject snapshot = store.snapshot("");
        assertEquals("p:2000", snapshot.get("selected").getAsString());
        assertEquals(2, snapshot.getAsJsonArray("conversations").size());
        assertEquals("Alias", store.conversation("p:2000").name);
    }
    public void testGlobalHistoryAndMessageTextAreBounded() {
        JsonArray text = new JsonArray(); text.add(json("{type:'text',data:{text:'" + "x".repeat(40000) + "'}}"));
        for (int chat = 2000; chat < 2006; chat++) {
            store.contacts(JsonParser.parseString("[{user_id:'" + chat + "',nickname:'Friend'}]").getAsJsonArray(), false);
            JsonArray rows = new JsonArray();
            for (int i = 0; i < 200; i++) { JsonObject message = message(i, false); message.add("message", text); rows.add(message); }
            store.history("p:" + chat, rows, true);
        }
        assertTrue(store.conversations.values().stream().mapToInt(c -> c.characters).sum() <= QqMessageStore.MAX_TOTAL_CHARACTERS);
        assertTrue(store.conversations.values().stream().allMatch(c -> c.characters <= QqMessageStore.MAX_CHARACTERS));
    }

    public void testEmptyHistoryRowsDoNotEraseCachedTextMetadataOrRecalledMessages() {
        JsonObject original = message(10, false); store.event(original);
        JsonArray partial = new JsonArray(); partial.add(json("{message_id:'10',message:[],raw_message:''}"));
        store.history("p:2000", partial, false);
        JsonObject cached = store.conversation("p:2000").messages.get("10");
        assertEquals("body", cached.get("text").getAsString()); assertEquals(10, cached.get("time").getAsLong());
        assertEquals("Friend", cached.get("author").getAsString()); assertEquals(1, unread(store));
        store.event(json("{post_type:'notice',notice_type:'friend_recall',user_id:'2000',message_id:'10'}"));
        JsonArray stale = new JsonArray(); stale.add(original); store.history("p:2000", stale, false);
        assertTrue(store.conversation("p:2000").messages.get("10").get("recalled").getAsBoolean());
        assertEquals("[消息已撤回]", store.conversation("p:2000").messages.get("10").get("text").getAsString());
    }

    public void testEmptyMessageArraysUseRawTextAndTrulyMissingBodiesCanBeHydrated() {
        JsonObject raw = message(1, false); raw.add("message", new JsonArray()); raw.addProperty("raw_message", "Actual history text");
        assertEquals("Actual history text", QqMessageStore.normalize(raw, "1000").get("text").getAsString());
        raw.add("message", JsonParser.parseString("[{type:'text',data:{text:''}}]"));
        assertEquals("Actual history text", QqMessageStore.normalize(raw, "1000").get("text").getAsString());
        raw.addProperty("raw_message", ""); JsonArray rows = new JsonArray(); rows.add(raw); store.history("p:2000", rows, false);
        assertTrue(store.conversation("p:2000").messages.get("1").get("incomplete").getAsBoolean());
        assertTrue(store.hydrate("p:2000", message(1, false)));
        assertEquals("body", store.conversation("p:2000").messages.get("1").get("text").getAsString());
        assertEquals(0, unread(store));
    }

    public void testHistoryCursorUsesNativeSequenceWhenMessagesShareATimestamp() {
        JsonObject earlier = message(200, false), later = message(100, false);
        earlier.addProperty("time", 42); later.addProperty("time", 42);
        earlier.addProperty("real_seq", 10); later.addProperty("real_seq", 11);
        earlier.addProperty("message_seq", "90071992547409931234");
        JsonArray rows = new JsonArray(); rows.add(later); rows.add(earlier); store.history("p:2000", rows, false);
        assertEquals("90071992547409931234", store.oldestCursor("p:2000"));
        assertEquals("200", store.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject().get("id").getAsString());
    }

    public void testRestoredUnreadSurvivesEmptyCacheAndReplayedMessagesWithoutDoubleCounting() {
        HappyuQqUnreadState state = new HappyuQqUnreadState();
        QqMessageStore first = persistedStore(state, "1000");
        first.event(message(1, false)); first.event(message(2, false));
        QqMessageStore second = persistedStore(state, "1000");
        assertTrue(second.conversation("p:2000").messages.isEmpty()); assertEquals(2, unread(second));
        second.event(message(1, false)); second.event(message(2, false)); assertEquals(2, unread(second));
        second.event(message(3, false)); assertEquals(3, unread(second));
        assertEquals(3, second.conversation("p:2000").lastArrival);
        second.acknowledge("p:2000", 2); assertEquals(1, unread(second));
        QqMessageStore third = persistedStore(state, "1000"); assertEquals(1, unread(third));
        third.event(message(4, false)); third.acknowledge("p:2000", 3); assertEquals(1, unread(third));
        third.acknowledge("p:2000", 4); assertEquals(0, unread(third));
        QqMessageStore fourth = persistedStore(state, "1000"); fourth.event(message(4, false)); assertEquals(0, unread(fourth));
        fourth.event(message(5, false)); assertEquals(5, fourth.conversation("p:2000").lastArrival);
    }

    public void testReadHistoryAndOwnMessagesDoNotChangeRestoredUnreadAndAccountsStaySeparate() {
        HappyuQqUnreadState state = new HappyuQqUnreadState();
        QqMessageStore first = persistedStore(state, "1000"); first.event(message(1, false));
        QqMessageStore second = persistedStore(state, "1000");
        JsonArray history = new JsonArray(); history.add(message(1, false)); history.add(message(2, false));
        second.history("p:2000", history, true); assertEquals(1, unread(second));
        JsonObject own = message(3, false); own.addProperty("post_type", "message_sent"); own.addProperty("target_id", "2000");
        own.addProperty("user_id", "1000"); own.getAsJsonObject("sender").addProperty("user_id", "1000");
        second.event(own); assertEquals(1, unread(second));
        QqMessageStore other = persistedStore(state, "9999"); assertEquals(0, unread(other));
        other.event(message(4, false)); assertEquals(1, unread(other));
        assertEquals(1, unread(persistedStore(state, "1000")));
        second.acknowledge("p:2000", second.conversation("p:2000").lastArrival);
        assertEquals(0, unread(persistedStore(state, "1000"))); assertEquals(1, unread(persistedStore(state, "9999")));
    }

    public void testRestoredUnreadLimitRetainsTheAtLeastFlagUntilAcknowledged() {
        HappyuQqUnreadState state = new HappyuQqUnreadState(); state.remember("1000", "p:2000", 100, 10000, false, 100, "");
        QqMessageStore restored = persistedStore(state, "1000"); restored.event(message(101, false));
        assertEquals(10000, unread(restored)); assertTrue(restored.conversation("p:2000").unreadAtLeast);
        restored.acknowledge("p:2000", 101); assertEquals(0, unread(restored));
        assertFalse(restored.conversation("p:2000").unreadAtLeast);
    }

    private static QqMessageStore persistedStore(HappyuQqUnreadState state, String account) {
        QqMessageStore store = new QqMessageStore(state); store.login(json("{user_id:'" + account + "',nickname:'Me'}"));
        store.contacts(JsonParser.parseString("[{user_id:'2000',nickname:'Friend'}]").getAsJsonArray(), false);
        store.contacts(JsonParser.parseString("[{group_id:'3000',group_name:'Group'}]").getAsJsonArray(), true);
        return store;
    }
    private static int unread(QqMessageStore store) {
        for (var row : store.snapshot("p:2000").getAsJsonArray("conversations"))
            if (row.getAsJsonObject().get("key").getAsString().equals("p:2000")) return row.getAsJsonObject().get("unread").getAsInt();
        throw new AssertionError("Private conversation missing");
    }
}
