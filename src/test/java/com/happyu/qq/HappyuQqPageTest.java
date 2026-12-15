package com.happyu.qq;

import junit.framework.TestCase;
import org.cef.browser.CefBrowser;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.file.Path;
import java.util.Map;

public final class HappyuQqPageTest extends TestCase {
    public void testJcefLoadHtmlKeepsThePageAddressUsedByNavigationAndInitialization() throws Exception {
        HappyuQqPage page = new HappyuQqPage(Path.of(System.getProperty("java.io.tmpdir"), "QQ 测试目录"));
        CefBrowser browser = (CefBrowser) Proxy.newProxyInstance(CefBrowser.class.getClassLoader(), new Class<?>[]{CefBrowser.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new AssertionError(method.getName());
                });
        // Exercise the actual IDE SDK loadHTML registration, without native JCEF.
        Class<?> factory = Class.forName("com.intellij.ui.jcef.JBCefFileSchemeHandlerFactory");
        Method register = factory.getDeclaredMethod("registerLoadHTMLRequest", CefBrowser.class, String.class, String.class);
        register.setAccessible(true);
        var requests = factory.getDeclaredField("LOADHTML_REQUEST_MAP"); requests.setAccessible(true);
        try {
            String loaded = (String) register.invoke(null, browser, page.html(), page.url());
            assertEquals(page.url(), loaded);
            assertTrue(page.matches(loaded));
            assertTrue(page.matches(URI.create(loaded).toString()));
        } finally { ((Map<?, ?>) requests.get(null)).remove(browser); }
    }

    public void testEachViewHasItsOwnPageAndRejectsOtherDocuments() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"));
        HappyuQqPage page = new HappyuQqPage(directory), other = new HappyuQqPage(directory);
        assertFalse(page.matches(other.url()));
        for (String url : new String[]{null, "", "about:blank", "https://happyu.invalid/qq/", "file:///other.html", "invalid%", page.url() + "?other"}) {
            assertFalse(String.valueOf(url), page.matches(url));
        }
    }
}
