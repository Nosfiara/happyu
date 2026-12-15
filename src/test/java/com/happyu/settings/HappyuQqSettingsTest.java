package com.happyu.settings;

import com.intellij.openapi.components.State;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;

public final class HappyuQqSettingsTest extends LightPlatformTestCase {
    public void testApplicationStorageNeverSerializesCredentialsAndPositionsAreAccountScoped() {
        HappyuQqSettings settings = new HappyuQqSettings();
        HappyuQqSettings.Position a = new HappyuQqSettings.Position(); a.id = "90071992547409931234"; a.top = 620; a.bottom = false;
        settings.remember("111", "g:333", a); a.top = 1000;
        HappyuQqSettings.Position b = new HappyuQqSettings.Position(); b.id = "other"; settings.remember("222", "g:333", b);
        var xml = XmlSerializer.serialize(settings.getState());
        assertFalse(xml.toString().contains("password")); assertFalse(xml.toString().contains("token"));
        settings.loadState(XmlSerializer.deserialize(xml, HappyuQqSettings.Options.class));
        assertEquals(620.0, settings.position("111", "g:333").top);
        assertEquals("other", settings.position("222", "g:333").id);
        assertEquals("g:333", settings.selected("111"));
        assertEquals("happyu-qq.xml", HappyuQqSettings.class.getAnnotation(State.class).storages()[0].value());
    }
    public void testEndpointNormalizationRejectsEmbeddedSecretsAndNonWebsocketSchemes() {
        assertEquals("ws://127.0.0.1:3001/", HappyuQqSettings.normalizeEndpoint(" ws://127.0.0.1:3001 "));
        assertEquals("wss://example.com/onebot", HappyuQqSettings.normalizeEndpoint("wss://example.com/onebot"));
        for (String value : new String[]{"https://localhost/", "ws://name:secret@localhost/", "ws://localhost/?access_token=secret", "ws://localhost/#secret", "ws://localhost:99999/"}) {
            try { HappyuQqSettings.normalizeEndpoint(value); fail(value); } catch (IllegalArgumentException expected) { /* Invalid settings. */ }
        }
    }
    public void testPositionPersistenceIsBoundedAndSanitizesInvalidCoordinates() {
        HappyuQqSettings settings = new HappyuQqSettings();
        for (int i = 0; i < 120; i++) { HappyuQqSettings.Position p = new HappyuQqSettings.Position(); p.offset = Double.NaN; p.top = -12; settings.remember("1", "g:" + i, p); }
        assertEquals(100, settings.getState().positions.size()); assertNull(settings.position("1", "g:0"));
        assertEquals(0.0, settings.position("1", "g:119").offset); assertEquals(0.0, settings.position("1", "g:119").top);
        HappyuQqSettings.Options copy = settings.getState(); copy.positions.clear(); assertEquals(100, settings.getState().positions.size());
    }
}
