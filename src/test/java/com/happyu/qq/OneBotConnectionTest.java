package com.happyu.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import junit.framework.TestCase;

import java.net.URI;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class OneBotConnectionTest extends TestCase {
    public void testAuthenticationEchoFragmentationAndActionAllowlist() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (OneBotTestServer peer = new OneBotTestServer()) {
            CountDownLatch connected = new CountDownLatch(1), event = new CountDownLatch(1);
            try (OneBotConnection client = new OneBotConnection(executor, new OneBotConnection.Listener() {
                @Override public void connected() { connected.countDown(); }
                @Override public void disconnected() {}
                @Override public void event(JsonObject value) { if (value.get("message_id").getAsString().equals("9007199254740993")) event.countDown(); }
            })) {
                client.connect(URI.create(peer.endpoint()), "test-secret"); assertTrue(connected.await(5, TimeUnit.SECONDS));
                assertTrue(peer.headers.toLowerCase().contains("authorization: bearer test-secret"));
                assertTrue(peer.headers.startsWith("GET / HTTP/1.1"));
                CompletableFuture<JsonElement> first = client.request("get_login_info", new JsonObject());
                CompletableFuture<JsonElement> second = client.request("get_group_list", new JsonObject());
                JsonObject a = peer.request(), b = peer.request(); assertFalse(a.get("echo").equals(b.get("echo")));
                peer.respond(b, "[{group_id:'3',group_name:'Group'}]"); peer.respond(a, "{user_id:'1'}");
                assertEquals("1", first.get(5, TimeUnit.SECONDS).getAsJsonObject().get("user_id").getAsString());
                assertEquals(1, second.get(5, TimeUnit.SECONDS).getAsJsonArray().size());
                peer.sendPart("{\"post_type\":\"message\",", 0x01);
                peer.sendPart("\"message_id\":\"9007199254740993\"}", 0x80);
                assertTrue(event.await(5, TimeUnit.SECONDS));
                assertTrue(client.request("send_msg", new JsonObject()).isCompletedExceptionally());
                assertTrue(client.request("mark_group_msg_as_read", new JsonObject()).isCompletedExceptionally());
                assertTrue(client.request("delete_msg", new JsonObject()).isCompletedExceptionally());
                assertTrue(client.request("set_group_kick", new JsonObject()).isCompletedExceptionally());
            }
        } finally { executor.shutdownNow(); }
    }
    public void testClosingFailsPendingRequestsAndDoesNotReconnectOrNotifyAsPeerFailure() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (OneBotTestServer peer = new OneBotTestServer()) {
            CountDownLatch connected = new CountDownLatch(1); AtomicInteger lost = new AtomicInteger();
            try (OneBotConnection client = new OneBotConnection(executor, new OneBotConnection.Listener() {
                @Override public void connected() { connected.countDown(); }
                @Override public void disconnected() { lost.incrementAndGet(); }
                @Override public void event(JsonObject value) {}
            })) {
                client.connect(URI.create(peer.endpoint()), ""); assertTrue(connected.await(5, TimeUnit.SECONDS));
                CompletableFuture<JsonElement> future = client.request("get_msg", new JsonObject()); peer.request(); client.close();
                assertTrue(future.isCompletedExceptionally()); assertEquals(0, lost.get());
            }
        } finally { executor.shutdownNow(); }
    }
    public void testFailedActionIsReturnedWithoutExposingServerPayload() throws Exception {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor();
        try (OneBotTestServer peer = new OneBotTestServer()) {
            CountDownLatch connected = new CountDownLatch(1);
            try (OneBotConnection client = new OneBotConnection(executor, new OneBotConnection.Listener() {
                @Override public void connected() { connected.countDown(); }
                @Override public void disconnected() {}
                @Override public void event(JsonObject value) {}
            })) {
                client.connect(URI.create(peer.endpoint()), ""); assertTrue(connected.await(5, TimeUnit.SECONDS));
                CompletableFuture<JsonElement> future = client.request("get_msg", new JsonObject()); JsonObject request = peer.request();
                peer.send("{\"echo\":" + request.get("echo") + ",\"status\":\"failed\",\"retcode\":1404,\"message\":\"secret-message\"}");
                try { future.get(5, TimeUnit.SECONDS); fail("Expected failure"); }
                catch (java.util.concurrent.ExecutionException error) { assertFalse(error.getCause().getMessage().contains("secret-message")); }
            }
        } finally { executor.shutdownNow(); }
    }
}
