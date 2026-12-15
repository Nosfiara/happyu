package com.happyu.settings;

import com.intellij.openapi.components.State;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;

public final class HappyuQqUnreadStateTest extends LightPlatformTestCase {
    public void testUnreadCountersAndDeduplicationIdsRoundTripWithoutMessageBodies() {
        HappyuQqUnreadState state = new HappyuQqUnreadState();
        state.remember("1000", "g:3000", 42, 3, false, 42, "g:3000/90071992547409931234");
        state.remember("9999", "g:3000", 9, 1, true, 9, "g:3000/other");
        var xml = XmlSerializer.serialize(state.getState());
        String text = JDOMUtil.writeElement(xml);
        assertFalse(text.contains("messageText")); assertFalse(text.contains("password")); assertFalse(text.contains("token"));
        HappyuQqUnreadState restored = new HappyuQqUnreadState();
        restored.loadState(XmlSerializer.deserialize(xml, HappyuQqUnreadState.Options.class));
        assertEquals(3, restored.counter("1000", "g:3000").count);
        assertEquals(1, restored.counter("9999", "g:3000").count);
        assertEquals(42, restored.account("1000").sequence);
        assertTrue(restored.account("1000").seen.contains("g:3000/90071992547409931234"));
        assertTrue(restored.counter("9999", "g:3000").atLeast);
        assertEquals("happyu-qq-unread.xml", HappyuQqUnreadState.class.getAnnotation(State.class).storages()[0].value());
        restored.account("1000").seen.clear(); restored.getState().accounts.clear();
        assertEquals(3, restored.counter("1000", "g:3000").count);
        assertEquals(1, restored.account("1000").seen.size());
    }

    public void testPersistenceIsBoundedAndInvalidSettingsAreSanitized() {
        HappyuQqUnreadState state = new HappyuQqUnreadState();
        for (int i = 1; i <= 10010; i++) state.remember("1000", "p:2000", i, 2, false, i, "p:2000/" + i);
        assertEquals(10000, state.account("1000").seen.size());
        assertFalse(state.account("1000").seen.contains("p:2000/1"));
        assertTrue(state.account("1000").seen.contains("p:2000/10010"));
        for (int i = 1; i <= 1010; i++) state.remember("1000", "g:" + i, 10010, 1, false, 1, "");
        assertEquals(1000, state.account("1000").conversations.size());
        for (int i = 1; i <= 11; i++) state.remember(Integer.toString(i), "g:1", 1, 1, false, 1, "");
        assertEquals(10, state.getState().accounts.size());
        HappyuQqUnreadState.Options broken = new HappyuQqUnreadState.Options();
        HappyuQqUnreadState.Account account = new HappyuQqUnreadState.Account();
        HappyuQqUnreadState.Counter counter = new HappyuQqUnreadState.Counter();
        counter.count = Integer.MAX_VALUE; counter.through = Long.MIN_VALUE;
        account.sequence = Long.MAX_VALUE; account.conversations.put("g:1", counter); account.conversations.put("bad", counter);
        account.seen.add("bad"); account.seen.add("g:1/id"); broken.accounts.put("1000", account); broken.accounts.put("bad-account", account);
        state.loadState(broken);
        assertEquals(1, state.getState().accounts.size()); assertEquals(1, state.account("1000").conversations.size());
        assertEquals(10000, state.counter("1000", "g:1").count); assertTrue(state.counter("1000", "g:1").atLeast);
        assertTrue(state.counter("1000", "g:1").through > 0);
        assertTrue(state.account("1000").sequence < Long.MAX_VALUE); assertEquals(1, state.account("1000").seen.size());
    }
}
