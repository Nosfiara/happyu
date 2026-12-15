package com.happyu.qq;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Real loopback WebSocket peer, so authentication, fragmentation and framing are exercised. */
final class OneBotTestServer implements AutoCloseable {
    private final ServerSocket listener = new ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"));
    private final BlockingQueue<JsonObject> frames = new LinkedBlockingQueue<>();
    private volatile Socket socket;
    private volatile OutputStream output;
    volatile String headers = "";
    volatile boolean peerClosed;
    volatile Consumer<JsonObject> handler;
    OneBotTestServer() throws IOException {
        Thread thread = new Thread(() -> {
            try {
                socket = listener.accept(); InputStream input = new BufferedInputStream(socket.getInputStream());
                output = socket.getOutputStream(); ByteArrayOutputStream header = new ByteArrayOutputStream();
                while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
                    int next = input.read(); if (next < 0) return; header.write(next);
                }
                headers = header.toString(StandardCharsets.US_ASCII);
                String key = headers.lines().filter(line -> line.toLowerCase().startsWith("sec-websocket-key:"))
                        .findFirst().orElseThrow().split(":", 2)[1].strip();
                String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                output.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII)); output.flush();
                while (!socket.isClosed()) {
                    int opcode = input.read(); if (opcode < 0) break;
                    int flag = input.read(), length = flag & 127;
                    if (length == 126) length = input.read() * 256 + input.read();
                    if (length == 127) { long size = 0; for (int i = 0; i < 8; i++) size = (size << 8) | input.read(); if (size > 4_000_000) break; length = (int) size; }
                    byte[] mask = (flag & 128) != 0 ? input.readNBytes(4) : new byte[4];
                    byte[] data = input.readNBytes(length); for (int i = 0; i < data.length; i++) data[i] ^= mask[i % 4];
                    if ((opcode & 15) == 8) break;
                    if ((opcode & 15) != 1) continue;
                    JsonObject frame = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
                    frames.add(frame); if (handler != null) handler.accept(frame);
                }
            } catch (Exception ignored) { /* Closing a test peer deliberately interrupts reads. */ }
            finally { peerClosed = true; }
        }, "happyu-onebot-test-peer"); thread.setDaemon(true); thread.start();
    }
    String endpoint() { return "ws://127.0.0.1:" + listener.getLocalPort() + "/"; }
    JsonObject request() throws InterruptedException {
        JsonObject frame = frames.poll(5, TimeUnit.SECONDS); if (frame == null) throw new AssertionError("No OneBot request"); return frame;
    }
    synchronized void send(String text) throws IOException { sendPart(text, 0x81); }
    synchronized void sendPart(String text, int opcode) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8); output.write(opcode);
        if (bytes.length < 126) output.write(bytes.length);
        else if (bytes.length <= 65535) { output.write(126); output.write(bytes.length >> 8); output.write(bytes.length & 255); }
        else { output.write(127); for (int shift = 56; shift >= 0; shift -= 8) output.write((int) ((long) bytes.length >>> shift) & 255); }
        output.write(bytes); output.flush();
    }
    void respond(JsonObject request, String data) throws IOException {
        JsonObject frame = new JsonObject(); frame.addProperty("status", "ok"); frame.addProperty("retcode", 0);
        frame.add("echo", request.get("echo")); frame.add("data", JsonParser.parseString(data)); send(frame.toString());
    }
    @Override public void close() throws IOException { if (socket != null) socket.close(); listener.close(); }
}
