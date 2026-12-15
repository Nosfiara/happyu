package com.happyu.qq;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/** An in-memory page served by JCEF's loadHTML handler; no file is written. */
final class HappyuQqPage {
    private static final String SCRIPT = resource("qq-messages.js");
    private static final String PREVIEW = resource("image-preview.js");
    private final URI uri;

    HappyuQqPage(Path directory) {
        // loadHTML rewrites non-file URLs to a random file URL. Supply our own
        // unique file URL so both navigation checks and load callbacks recognize it.
        uri = URI.create(directory.resolve("happyu-qq-" + UUID.randomUUID() + ".html")
                .toAbsolutePath().toUri().toASCIIString());
    }

    String url() { return uri.toASCIIString(); }

    boolean matches(String url) {
        try { return url != null && uri.equals(URI.create(url)); }
        catch (IllegalArgumentException ignored) { return false; }
    }

    String html() {
        return "<!doctype html><meta charset='utf-8'><meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; "
                + "script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src http: https: blob:; base-uri 'none'; form-action 'none'\">"
                + "<title>QQ · happyu</title><body></body>";
    }

    String bootstrap(String bridge) {
        return "(() => { const bridge = (" + bridge + "); try { window.__happyuQq?.dispose(); (" + SCRIPT
                + ")(bridge," + PREVIEW + "); bridge({action:'viewReady'}).catch(() => {});"
                + " } catch (error) { bridge({action:'viewError'}).catch(() => {}); } })();";
    }

    private static String resource(String name) {
        try (InputStream stream = HappyuQqPage.class.getResourceAsStream("/scripts/" + name)) {
            if (stream == null) throw new IllegalStateException("Missing QQ resource: " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) { throw new IllegalStateException("Cannot load QQ resource", error); }
    }
}
