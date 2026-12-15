package com.happyu.qq;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.happyu.settings.HappyuQqSettings;
import com.happyu.settings.HappyuQqUnreadState;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class HappyuQqServiceTest extends LightPlatformTestCase {
    private HappyuQqSettings.Options previous;
    private HappyuQqUnreadState unreadState;
    private HappyuQqUnreadState.Options previousUnread;
    @Override protected void setUp() throws Exception {
        super.setUp(); previous = HappyuQqSettings.getInstance().getState();
        unreadState = HappyuQqUnreadState.getInstance(); previousUnread = unreadState.getState();
        unreadState.loadState(new HappyuQqUnreadState.Options());
    }
    @Override protected void tearDown() throws Exception {
        HappyuQqUnreadState stateToRestore = unreadState;
        HappyuQqUnreadState.Options savedUnread = previousUnread;
        try { HappyuQqSettings.getInstance().loadState(previous); }
        finally { try { super.tearDown(); } finally { stateToRestore.loadState(savedUnread); } }
    }
    private static void await(BooleanSupplier ready) throws InterruptedException {
        long limit = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(6);
        while (!ready.getAsBoolean()) { if (System.nanoTime() > limit) throw new AssertionError("QQ service did not reach the expected state"); Thread.sleep(10); }
    }
    private static String history() {
        JsonObject result = new JsonObject(); JsonArray rows = new JsonArray();
        for (int i = 1; i <= 30; i++) rows.add(QqMessageStoreTest.message(i, false));
        result.add("messages", rows); return result.toString();
    }
    private static void defaults(OneBotTestServer server, JsonObject request, String selfId) {
        try {
            switch (request.get("action").getAsString()) {
                case "get_login_info" -> server.respond(request, "{user_id:'" + selfId + "',nickname:'Me'}");
                case "get_friend_list" -> server.respond(request, "[{user_id:'2000',nickname:'Friend'}]");
                case "get_group_list" -> server.respond(request, "[{group_id:'3000',group_name:'Group'}]");
                case "get_recent_contact" -> server.respond(request, "[{chatType:1,peerUin:'2000',peerName:'Friend',msgTime:'30'}]");
                case "get_friend_msg_history" -> server.respond(request, history());
                default -> server.respond(request, "{}");
            }
        } catch (java.io.IOException error) { throw new AssertionError(error); }
    }
    public void testRealBridgeHistoryLiveMessagesDeduplicationAndLocalReadPosition() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicInteger loads = new AtomicInteger(); AtomicReference<JsonObject> delayed = new AtomicReference<>();
            peer.handler = request -> {
                if (request.get("action").getAsString().equals("get_friend_msg_history") && loads.incrementAndGet() > 1) delayed.set(request);
                else defaults(peer, request, "1000");
            };
            HappyuQqSettings settings = HappyuQqSettings.getInstance(); settings.configure(peer.endpoint(), "service-test-token");
            HappyuQqService service = new HappyuQqService(); Disposer.register(getTestRootDisposable(), service);
            Disposable view = Disposer.newDisposable(); Disposer.register(getTestRootDisposable(), view); service.subscribe(() -> {}, view);
            await(() -> service.snapshot("").get("selected").getAsString().equals("p:2000"));
            assertTrue(peer.headers.toLowerCase().contains("authorization: bearer service-test-token"));
            service.history("1000", "p:2000", "initial");
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").size() == 30);
            JsonObject incoming = QqMessageStoreTest.message(31, false); peer.send(incoming.toString()); peer.send(incoming.toString());
            await(() -> unread(service, "p:2000") == 1);
            service.history("1000", "p:2000", "latest"); await(() -> delayed.get() != null);
            assertTrue(service.snapshot("p:2000").get("loading").getAsBoolean()); assertEquals(1, unread(service, "p:2000"));
            peer.respond(delayed.get(), history());
            await(() -> !service.snapshot("p:2000").get("loading").getAsBoolean()); assertEquals(1, unread(service, "p:2000"));
            long through = service.snapshot("p:2000").get("lastArrival").getAsLong(); service.acknowledge("1000", "p:2000", through);
            await(() -> unread(service, "p:2000") == 0);
            HappyuQqSettings.Position position = new HappyuQqSettings.Position(); position.id = "12"; position.top = 620; position.bottom = false;
            service.position("1000", "p:2000", position); await(() -> settings.position("1000", "p:2000") != null);
            assertEquals(620.0, settings.position("1000", "p:2000").top);
            assertFalse(settings.getState().toString().contains("service-test-token"));
            Disposer.dispose(view); await(() -> peer.peerClosed && service.snapshot("p:2000").getAsJsonArray("messages").isEmpty());
            // Tests must not leave credential entries behind.
            settings.configure(peer.endpoint(), "");
        }
    }
    public void testMultipleViewsShareTheConnectionAndOnlyTheLastClosedViewDisconnects() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            peer.handler = request -> defaults(peer, request, "1000");
            HappyuQqSettings.getInstance().configure(peer.endpoint(), "");
            HappyuQqService service = new HappyuQqService(); Disposer.register(getTestRootDisposable(), service);
            Disposable a = Disposer.newDisposable(), b = Disposer.newDisposable();
            Disposer.register(getTestRootDisposable(), a); Disposer.register(getTestRootDisposable(), b);
            service.subscribe(() -> {}, a); service.subscribe(() -> {}, b);
            await(() -> service.snapshot("").get("connected").getAsBoolean());
            Disposer.dispose(a); Thread.sleep(40); assertFalse(peer.peerClosed);
            Disposer.dispose(b); await(() -> peer.peerClosed);
        }
    }
    public void testChangingBridgeAccountClearsMessagesAndRejectsOldAccountCommands() throws Exception {
        try (OneBotTestServer first = new OneBotTestServer(); OneBotTestServer second = new OneBotTestServer()) {
            first.handler = request -> defaults(first, request, "1000"); second.handler = request -> defaults(second, request, "9999");
            HappyuQqSettings settings = HappyuQqSettings.getInstance(); settings.configure(first.endpoint(), "");
            HappyuQqService service = new HappyuQqService(); Disposer.register(getTestRootDisposable(), service);
            Disposable view = Disposer.newDisposable(); Disposer.register(getTestRootDisposable(), view); service.subscribe(() -> {}, view);
            await(() -> service.snapshot("").get("selected").getAsString().equals("p:2000"));
            first.send(QqMessageStoreTest.message(1, false).toString()); await(() -> unread(service, "p:2000") == 1);
            settings.configure(second.endpoint(), ""); await(() -> service.snapshot("").get("account").getAsString().equals("9999"));
            await(() -> service.snapshot("").get("selected").getAsString().equals("p:2000"));
            assertTrue(service.snapshot("p:2000").getAsJsonArray("messages").isEmpty());
            service.history("1000", "p:2000", "latest"); Thread.sleep(40);
            assertFalse(service.snapshot("p:2000").get("loading").getAsBoolean()); assertTrue(service.snapshot("p:2000").getAsJsonArray("messages").isEmpty());
        }
    }
    public void testMessagesArrivingBeforeLoginResponseAreReplayedAfterAccountIdentification() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            peer.handler = request -> {
                if (request.get("action").getAsString().equals("get_login_info")) {
                    try { peer.send(QqMessageStoreTest.message(44, false).toString()); }
                    catch (java.io.IOException error) { throw new AssertionError(error); }
                }
                defaults(peer, request, "1000");
            };
            HappyuQqSettings.getInstance().configure(peer.endpoint(), "");
            HappyuQqService service = new HappyuQqService(); Disposer.register(getTestRootDisposable(), service);
            Disposable view = Disposer.newDisposable(); Disposer.register(getTestRootDisposable(), view); service.subscribe(() -> {}, view);
            await(() -> unread(service, "p:2000") == 1);
            assertEquals("44", service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject().get("id").getAsString());
        }
    }
    public void testTextSendingUsesTheSelectedPrivateOrGroupTargetAndLiteralText() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            LinkedBlockingQueue<JsonObject> sent = new LinkedBlockingQueue<>(); AtomicInteger ids = new AtomicInteger(100);
            peer.handler = request -> {
                if (request.get("action").getAsString().startsWith("send_")) {
                    sent.add(request);
                    try { peer.respond(request, "{message_id:'" + ids.incrementAndGet() + "'}"); }
                    catch (java.io.IOException error) { throw new AssertionError(error); }
                } else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer);
            String text = "[CQ:at,qq=all]\nKeep this as literal text";
            service.sendText("1000", "p:2000", text).get(5, TimeUnit.SECONDS);
            JsonObject privateRequest = sent.poll(5, TimeUnit.SECONDS); assertNotNull(privateRequest);
            assertEquals("send_private_msg", privateRequest.get("action").getAsString());
            JsonObject params = privateRequest.getAsJsonObject("params");
            assertEquals(2000, params.get("user_id").getAsInt()); assertFalse(params.has("group_id"));
            assertEquals(text, params.get("message").getAsString()); assertTrue(params.get("auto_escape").getAsBoolean());
            JsonObject own = service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject();
            assertTrue(own.get("self").getAsBoolean()); assertEquals(text, own.get("text").getAsString());
            assertEquals(0, unread(service, "p:2000"));
            peer.send("{self_id:'1000',post_type:'message_sent',message_type:'private',message_id:'101',user_id:'1000',target_id:'2000',"
                    + "sender:{user_id:'1000',nickname:'Me'},time:100,message:'echoed outgoing message'}");
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject()
                    .get("text").getAsString().equals("echoed outgoing message"));
            assertEquals(1, service.snapshot("p:2000").getAsJsonArray("messages").size());
            service.sendText("1000", "g:3000", "Group text").get(5, TimeUnit.SECONDS);
            JsonObject groupRequest = sent.poll(5, TimeUnit.SECONDS); assertNotNull(groupRequest);
            assertEquals("send_group_msg", groupRequest.get("action").getAsString());
            assertEquals(3000, groupRequest.getAsJsonObject("params").get("group_id").getAsInt());
            assertFalse(groupRequest.getAsJsonObject("params").has("user_id"));
            assertTrue(service.snapshot("g:3000").getAsJsonArray("messages").get(0).getAsJsonObject().get("self").getAsBoolean());
        }
    }

    public void testSendingRejectsStaleAccountUnknownTargetInvalidTextAndConcurrentDuplicate() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicReference<JsonObject> pending = new AtomicReference<>(); AtomicInteger count = new AtomicInteger();
            peer.handler = request -> {
                if (request.get("action").getAsString().startsWith("send_")) { count.incrementAndGet(); pending.set(request); }
                else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer);
            assertSendFailed(service.sendText("old-account", "p:2000", "text"));
            assertSendFailed(service.sendText("1000", "g:9999", "text"));
            assertSendFailed(service.sendText("1000", "p:2000", " "));
            assertSendFailed(service.sendText("1000", "p:2000", "x".repeat(5001)));
            assertEquals(0, count.get());
            CompletableFuture<Void> first = service.sendText("1000", "p:2000", "Only send once");
            await(() -> pending.get() != null);
            assertSendFailed(service.sendText("1000", "p:2000", "Only send once"));
            assertEquals(1, count.get());
            JsonObject failure = new JsonObject(); failure.add("echo", pending.get().get("echo"));
            failure.addProperty("status", "failed"); failure.addProperty("retcode", 1200); failure.addProperty("message", "secret-payload");
            peer.send(failure.toString()); assertSendFailed(first);
            assertTrue(service.snapshot("p:2000").getAsJsonArray("messages").isEmpty());
            Thread.sleep(40); assertEquals(1, count.get());
            pending.set(null);
            CompletableFuture<Void> retry = service.sendText("1000", "p:2000", "Manual retry");
            await(() -> pending.get() != null); peer.respond(pending.get(), "{message_id:'123'}");
            retry.get(5, TimeUnit.SECONDS); assertEquals(2, count.get());
        }
    }

    public void testClosingServiceSettlesPendingSendWithoutRetry() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicInteger count = new AtomicInteger();
            peer.handler = request -> {
                if (request.get("action").getAsString().startsWith("send_")) count.incrementAndGet();
                else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer);
            CompletableFuture<Void> pending = service.sendText("1000", "g:3000", "Send once");
            await(() -> count.get() == 1);
            Disposer.dispose(service); assertSendFailed(pending);
            assertSendFailed(service.sendText("1000", "g:3000", "After close"));
            assertEquals(1, count.get());
        }
    }

    public void testClosingLastViewRestoresUnreadAndDeduplicatesEarlyReplayAfterReopening() throws Exception {
        try (OneBotTestServer first = new OneBotTestServer(); OneBotTestServer second = new OneBotTestServer()) {
            first.handler = request -> defaults(first, request, "1000");
            HappyuQqSettings.getInstance().configure(first.endpoint(), "");
            HappyuQqService original = new HappyuQqService(); Disposer.register(getTestRootDisposable(), original);
            Disposable view = Disposer.newDisposable(); Disposer.register(getTestRootDisposable(), view); original.subscribe(() -> {}, view);
            await(() -> original.snapshot("").getAsJsonArray("conversations").size() == 2);
            first.send(QqMessageStoreTest.message(31, false).toString()); await(() -> unread(original, "p:2000") == 1);
            Disposer.dispose(view); await(() -> first.peerClosed && original.snapshot("").getAsJsonArray("messages").isEmpty());
            assertEquals(1, unreadState.counter("1000", "p:2000").count);
            Disposer.dispose(original);
            second.handler = request -> {
                if (request.get("action").getAsString().equals("get_login_info")) {
                    try { second.send(QqMessageStoreTest.message(31, false).toString()); }
                    catch (java.io.IOException error) { throw new AssertionError(error); }
                }
                defaults(second, request, "1000");
            };
            HappyuQqService reopened = service(second);
            await(() -> reopened.snapshot("p:2000").getAsJsonArray("messages").size() == 1);
            assertEquals(1, unread(reopened, "p:2000"));
            second.send(QqMessageStoreTest.message(32, false).toString()); await(() -> unread(reopened, "p:2000") == 2);
            long through = reopened.snapshot("p:2000").get("lastArrival").getAsLong(); assertTrue(through > 1);
            reopened.acknowledge("1000", "p:2000", through); await(() -> unreadState.counter("1000", "p:2000").count == 0);
        }
    }

    public void testHistoryUsesBackwardPagesAndShortPagesDoNotPrematurelyStopLoading() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            LinkedBlockingQueue<JsonObject> requests = new LinkedBlockingQueue<>();
            peer.handler = request -> {
                if (request.get("action").getAsString().equals("get_friend_msg_history")) {
                    requests.add(request);
                    JsonObject params = request.getAsJsonObject("params");
                    String cursor = params.has("message_seq") ? params.get("message_seq").getAsString() : "";
                    int start = cursor.isEmpty() ? 101 : cursor.equals("101") ? 51 : 21;
                    int end = cursor.isEmpty() ? 200 : cursor.equals("101") ? 100 : 50;
                    JsonArray rows = new JsonArray(); for (int i = start; i <= end; i++) rows.add(QqMessageStoreTest.message(i, false));
                    JsonObject result = new JsonObject(); result.add("messages", rows);
                    try { peer.respond(request, result.toString()); } catch (java.io.IOException error) { throw new AssertionError(error); }
                } else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer);
            service.history("1000", "p:2000", "initial"); await(() -> service.snapshot("p:2000").getAsJsonArray("messages").size() == 100);
            assertFalse(service.snapshot("p:2000").get("exhausted").getAsBoolean());
            JsonObject first = requests.poll(5, TimeUnit.SECONDS); assertNotNull(first);
            assertEquals(100, first.getAsJsonObject("params").get("count").getAsInt()); assertFalse(first.getAsJsonObject("params").has("message_seq"));
            for (int i = 0; i < 3; i++) {
                long before = service.snapshot("p:2000").get("revision").getAsLong();
                service.history("1000", "p:2000", "earlier"); await(() -> service.snapshot("p:2000").get("revision").getAsLong() > before);
                JsonObject params = requests.poll(5, TimeUnit.SECONDS).getAsJsonObject("params");
                assertEquals(new String[]{"101", "51", "21"}[i], params.get("message_seq").getAsString());
                assertTrue(params.get("reverseOrder").getAsBoolean()); assertEquals(100, params.get("count").getAsInt());
                assertEquals(i == 2, service.snapshot("p:2000").get("exhausted").getAsBoolean());
            }
            assertEquals(180, service.snapshot("p:2000").getAsJsonArray("messages").size()); assertEquals(0, unread(service, "p:2000"));
        }
    }

    public void testFullCacheContinuesBackwardsAndForwardsWithoutAcknowledgingTheHistoricalTail() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            LinkedBlockingQueue<JsonObject> requests = new LinkedBlockingQueue<>();
            peer.handler = request -> {
                if (!request.get("action").getAsString().equals("get_friend_msg_history")) { defaults(peer, request, "1000"); return; }
                requests.add(request); JsonObject params = request.getAsJsonObject("params");
                int cursor = params.has("message_seq") ? params.get("message_seq").getAsInt() : 0;
                boolean earlier = !params.has("reverseOrder") || params.get("reverseOrder").getAsBoolean();
                int start = cursor == 0 ? 1001 : earlier ? cursor - 100 : cursor;
                int end = cursor == 0 ? 6000 : earlier ? cursor : Math.min(6001, cursor + 100);
                JsonArray rows = new JsonArray(); for (int i = start; i <= end; i++) rows.add(QqMessageStoreTest.message(i, false));
                JsonObject result = new JsonObject(); result.add("messages", rows);
                try { peer.respond(request, result.toString()); } catch (java.io.IOException error) { throw new AssertionError(error); }
            };
            HappyuQqService service = service(peer);
            service.history("1000", "p:2000", "initial");
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").size() == QqMessageStore.MAX_MESSAGES);
            assertFalse(service.snapshot("p:2000").get("exhausted").getAsBoolean()); requests.clear();
            HappyuQqSettings.Position pos = new HappyuQqSettings.Position(); pos.id = "1050"; pos.bottom = false;
            service.position("1000", "p:2000", pos);
            for (int i = 0; i < 2; i++) {
                long revision = service.snapshot("p:2000").get("revision").getAsLong();
                service.history("1000", "p:2000", "earlier");
                await(() -> service.snapshot("p:2000").get("revision").getAsLong() > revision);
                assertEquals(i == 0 ? "1001" : "901", requests.poll(5, TimeUnit.SECONDS).getAsJsonObject("params").get("message_seq").getAsString());
                assertFalse(service.snapshot("p:2000").get("exhausted").getAsBoolean());
            }
            assertTrue(service.snapshot("p:2000").get("hasLater").getAsBoolean());
            peer.send(QqMessageStoreTest.message(6001, false).toString()); await(() -> unread(service, "p:2000") == 1);
            long through = service.snapshot("p:2000").get("lastArrival").getAsLong();
            service.acknowledge("1000", "p:2000", through);
            // A subsequent history operation is queued behind the rejected acknowledgement.
            long revision = service.snapshot("p:2000").get("revision").getAsLong();
            service.history("1000", "p:2000", "refresh");
            await(() -> service.snapshot("p:2000").get("revision").getAsLong() > revision);
            assertEquals(1, unread(service, "p:2000"));
            JsonObject refreshed = requests.poll(5, TimeUnit.SECONDS).getAsJsonObject("params");
            assertEquals("5800", refreshed.get("message_seq").getAsString()); assertTrue(refreshed.get("reverseOrder").getAsBoolean());
            for (String cursor : new String[]{"5800", "5900", "6000"}) {
                pos.id = Integer.toString(Integer.parseInt(cursor) - 10); service.position("1000", "p:2000", pos);
                long before = service.snapshot("p:2000").get("revision").getAsLong();
                service.history("1000", "p:2000", "later"); await(() -> service.snapshot("p:2000").get("revision").getAsLong() > before);
                JsonObject params = requests.poll(5, TimeUnit.SECONDS).getAsJsonObject("params");
                assertEquals(cursor, params.get("message_seq").getAsString()); assertFalse(params.get("reverseOrder").getAsBoolean());
                assertEquals(QqMessageStore.MAX_MESSAGES, service.snapshot("p:2000").getAsJsonArray("messages").size());
            }
            assertFalse(service.snapshot("p:2000").get("hasLater").getAsBoolean());
            service.acknowledge("1000", "p:2000", through); await(() -> unread(service, "p:2000") == 0);
        }
    }

    public void testColdLatestMetadataIsFilledByABackwardReadWithoutErasingExistingText() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicInteger calls = new AtomicInteger();
            peer.handler = request -> {
                if (request.get("action").getAsString().equals("get_friend_msg_history")) {
                    calls.incrementAndGet(); JsonArray rows = new JsonArray();
                    JsonObject older = QqMessageStoreTest.message(1, false), newer = QqMessageStoreTest.message(2, false);
                    if (!request.getAsJsonObject("params").has("message_seq")) { older.add("message", new JsonArray()); older.addProperty("raw_message", ""); }
                    else {
                        assertEquals("2", request.getAsJsonObject("params").get("message_seq").getAsString());
                        assertTrue(request.getAsJsonObject("params").get("reverseOrder").getAsBoolean());
                    }
                    rows.add(older); rows.add(newer); JsonObject data = new JsonObject(); data.add("messages", rows);
                    try { peer.respond(request, data.toString()); } catch (java.io.IOException error) { throw new AssertionError(error); }
                } else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer); service.history("1000", "p:2000", "initial");
            await(() -> service.snapshot("p:2000").has("initialized") && service.snapshot("p:2000").get("initialized").getAsBoolean());
            assertEquals(2, calls.get()); assertEquals(2, service.snapshot("p:2000").getAsJsonArray("messages").size());
            for (var row : service.snapshot("p:2000").getAsJsonArray("messages")) {
                assertEquals("body", row.getAsJsonObject().get("text").getAsString());
                assertFalse(row.getAsJsonObject().get("incomplete").getAsBoolean());
            }
        }
    }

    public void testMissingMessageBodyCanRetryWithoutDuplicateRequestsOrUnreadChanges() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicInteger loads = new AtomicInteger(); AtomicReference<JsonObject> pending = new AtomicReference<>();
            peer.handler = request -> {
                String action = request.get("action").getAsString();
                if (action.equals("get_msg")) { loads.incrementAndGet(); pending.set(request); }
                else if (action.equals("get_friend_msg_history")) {
                    try { peer.respond(request, "{messages:[{message_id:'44',time:44,user_id:'2000',message:[],raw_message:''}]}"); }
                    catch (java.io.IOException error) { throw new AssertionError(error); }
                } else defaults(peer, request, "1000");
            };
            HappyuQqService service = service(peer); service.history("1000", "p:2000", "initial");
            await(() -> service.snapshot("p:2000").get("initialized").getAsBoolean());
            service.message("1000", "p:2000", "44"); await(() -> pending.get() != null);
            service.message("1000", "p:2000", "44");
            peer.respond(pending.get(), "{message_id:'44',message:[],raw_message:''}");
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject().has("bodyError"));
            assertEquals(1, loads.get()); pending.set(null);
            service.message("1000", "p:2000", "44"); await(() -> pending.get() != null);
            peer.respond(pending.get(), QqMessageStoreTest.message(44, false).toString());
            await(() -> !service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject().get("incomplete").getAsBoolean());
            assertEquals("body", service.snapshot("p:2000").getAsJsonArray("messages").get(0).getAsJsonObject().get("text").getAsString());
            assertEquals(0, unread(service, "p:2000")); assertEquals(2, loads.get());
        }
    }

    public void testBufferedAndLiveEventsOnlyAffectTheIdentifiedAccount() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            peer.handler = request -> {
                if (request.get("action").getAsString().equals("get_login_info")) {
                    try {
                        peer.send(QqMessageStoreTest.message(41, false).toString()); // Delayed old-account event before login.
                        JsonObject valid = QqMessageStoreTest.message(42, false); valid.addProperty("self_id", 9999); peer.send(valid.toString());
                        JsonObject unidentified = QqMessageStoreTest.message(43, false); unidentified.remove("self_id"); peer.send(unidentified.toString());
                    } catch (java.io.IOException error) { throw new AssertionError(error); }
                }
                defaults(peer, request, "9999");
            };
            HappyuQqService service = service(peer);
            JsonObject initial = service.snapshot("p:2000");
            assertEquals("9999", initial.get("account").getAsString());
            assertEquals(1, initial.getAsJsonArray("messages").size()); assertEquals(1, unread(service, "p:2000"));
            assertEquals("42", initial.getAsJsonArray("messages").get(0).getAsJsonObject().get("id").getAsString());
            peer.send(QqMessageStoreTest.message(44, false).toString());
            JsonObject wrongRecall = QqMessageStoreTest.json("{self_id:'1000',post_type:'notice',notice_type:'friend_recall',user_id:'2000',message_id:'42'}");
            peer.send(wrongRecall.toString());
            peer.send("{self_id:'1000',post_type:'meta_event',status:{online:false}}");
            JsonObject valid = QqMessageStoreTest.message(45, false); valid.addProperty("self_id", "9999"); peer.send(valid.toString());
            await(() -> service.snapshot("p:2000").get("lastArrival").getAsLong() >= 2);
            JsonObject after = service.snapshot("p:2000");
            assertTrue(after.get("connected").getAsBoolean()); assertEquals(2, unread(service, "p:2000"));
            assertEquals(2, after.getAsJsonArray("messages").size());
            assertFalse(after.getAsJsonArray("messages").get(0).getAsJsonObject().has("recalled"));
            assertEquals(0, unreadState.counter("1000", "p:2000").count);
            assertEquals(2, unreadState.counter("9999", "p:2000").count);
        }
    }

    public void testInterruptedImageLoadIsRetryableAfterReconnectAndPartialHistoryReload() throws Exception {
        try (OneBotTestServer first = new OneBotTestServer(); OneBotTestServer second = new OneBotTestServer()) {
            AtomicReference<JsonObject> pending = new AtomicReference<>();
            first.handler = request -> {
                if (request.get("action").getAsString().equals("get_image")) pending.set(request);
                else defaults(first, request, "1000");
            };
            HappyuQqService service = service(first);
            JsonObject image = QqMessageStoreTest.message(50, false);
            image.addProperty("message", "[CQ:image,file=photo]"); first.send(image.toString());
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").size() == 1);
            service.image("1000", "p:2000", "50", 0); await(() -> pending.get() != null);
            assertTrue(imageSegment(service, "50").get("loading").getAsBoolean());
            AtomicInteger retries = new AtomicInteger();
            second.handler = request -> {
                try {
                    switch (request.get("action").getAsString()) {
                        case "get_image" -> { retries.incrementAndGet(); second.respond(request, "{url:'https://images.test/recovered.png'}"); }
                        case "get_friend_msg_history" -> second.respond(request, "{messages:[{message_id:'50',time:50,message:[],raw_message:''}]}");
                        default -> defaults(second, request, "1000");
                    }
                } catch (java.io.IOException error) { throw new AssertionError(error); }
            };
            // Repoint this test connection without publishing a settings-change cache reset.
            HappyuQqSettings settings = HappyuQqSettings.getInstance();
            HappyuQqSettings.Options options = settings.getState(); options.endpoint = second.endpoint(); settings.loadState(options);
            service.reconnect();
            await(() -> !second.headers.isEmpty() && service.snapshot("p:2000").get("connected").getAsBoolean());
            JsonObject interrupted = imageSegment(service, "50");
            assertFalse(interrupted.get("loading").getAsBoolean()); assertTrue(interrupted.get("error").getAsString().contains("重试"));
            long before = service.snapshot("p:2000").get("revision").getAsLong();
            service.history("1000", "p:2000", "refresh"); await(() -> service.snapshot("p:2000").get("revision").getAsLong() > before);
            assertFalse(imageSegment(service, "50").get("loading").getAsBoolean());
            service.image("1000", "p:2000", "50", 0);
            await(() -> imageSegment(service, "50").has("url") && imageSegment(service, "50").get("url").getAsString().contains("recovered"));
            assertEquals(1, retries.get()); assertFalse(imageSegment(service, "50").get("loading").getAsBoolean());
            assertFalse(imageSegment(service, "50").has("error"));
        }
    }
    private static JsonObject imageSegment(HappyuQqService service, String id) {
        for (var row : service.snapshot("p:2000").getAsJsonArray("messages"))
            if (row.getAsJsonObject().get("id").getAsString().equals(id)) return row.getAsJsonObject().getAsJsonArray("segments").get(0).getAsJsonObject();
        throw new AssertionError("Image message missing");
    }

    public void testEvictedQuotedMessageReportsFailureAndAllowsAnotherLookup() throws Exception {
        try (OneBotTestServer peer = new OneBotTestServer()) {
            AtomicInteger lookups = new AtomicInteger();
            peer.handler = request -> {
                try {
                    switch (request.get("action").getAsString()) {
                        case "get_friend_msg_history" -> {
                            JsonArray rows = new JsonArray();
                            for (int i = 1001; i <= 6000; i++) {
                                JsonObject raw = QqMessageStoreTest.message(i, false);
                                if (i == 6000) raw.addProperty("message", "[CQ:reply,id=1]Reply text"); rows.add(raw);
                            }
                            JsonObject result = new JsonObject(); result.add("messages", rows); peer.respond(request, result.toString());
                        }
                        case "get_msg" -> { lookups.incrementAndGet(); peer.respond(request, QqMessageStoreTest.message(1, false).toString()); }
                        default -> defaults(peer, request, "1000");
                    }
                } catch (java.io.IOException error) { throw new AssertionError(error); }
            };
            HappyuQqService service = service(peer); service.history("1000", "p:2000", "initial");
            await(() -> service.snapshot("p:2000").getAsJsonArray("messages").size() == QqMessageStore.MAX_MESSAGES);
            for (int i = 1; i <= 2; i++) {
                service.reply("1000", "p:2000", "6000");
                int expected = i; await(() -> lookups.get() == expected && !service.snapshot("p:2000").get("error").getAsString().isEmpty());
                assertTrue(service.snapshot("p:2000").get("error").getAsString().contains("缓存"));
                assertEquals(QqMessageStore.MAX_MESSAGES, service.snapshot("p:2000").getAsJsonArray("messages").size());
            }
        }
    }

    private HappyuQqService service(OneBotTestServer peer) throws Exception {
        HappyuQqSettings.getInstance().configure(peer.endpoint(), "");
        HappyuQqService service = new HappyuQqService(); Disposer.register(getTestRootDisposable(), service);
        Disposable view = Disposer.newDisposable(); Disposer.register(getTestRootDisposable(), view); service.subscribe(() -> {}, view);
        await(() -> service.snapshot("").get("connected").getAsBoolean() && service.snapshot("").getAsJsonArray("conversations").size() == 2);
        return service;
    }
    private static void assertSendFailed(CompletableFuture<Void> result) throws Exception {
        try { result.get(5, TimeUnit.SECONDS); fail("Expected a failed send"); }
        catch (java.util.concurrent.ExecutionException error) { assertFalse(error.getCause().getMessage().contains("secret-payload")); }
    }
    private static int unread(HappyuQqService service, String key) {
        for (var row : service.snapshot(key).getAsJsonArray("conversations")) {
            JsonObject chat = row.getAsJsonObject(); if (chat.get("key").getAsString().equals(key)) return chat.get("unread").getAsInt();
        }
        return 0;
    }
}
