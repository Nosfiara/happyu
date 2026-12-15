package com.happyu.qq;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.happyu.browser.HappyuBrowserClient;
import com.happyu.settings.HappyuQqConfigurable;
import com.happyu.settings.HappyuQqSettings;
import com.happyu.settings.HappyuSettings;
import com.happyu.ui.HappyuAgentPanel;
import com.intellij.ide.ui.LafManagerListener;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.jcef.JBCefApp;
import com.intellij.ui.jcef.JBCefBrowser;
import com.intellij.ui.jcef.JBCefBrowserBase;
import com.intellij.ui.jcef.JBCefJSQuery;
import com.intellij.util.ui.UIUtil;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLifeSpanHandlerAdapter;
import org.cef.handler.CefLoadHandlerAdapter;
import org.cef.handler.CefRequestHandlerAdapter;
import org.cef.network.CefRequest;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.event.HierarchyEvent;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.concurrent.CompletableFuture;

import static com.happyu.qq.QqMessageStore.string;

public final class HappyuQqPanel implements Disposable {
    private final HappyuQqPage page = new HappyuQqPage(Path.of(PathManager.getTempPath()));
    private final Project project;
    private final Consumer<String> openUrl;
    private final JPanel component = new JPanel(new BorderLayout());
    private final JPanel pageContent = new JPanel(new BorderLayout());
    private final Timer updates = new Timer(100, event -> push());
    private final JPanel pageNotice = new JPanel(new BorderLayout(8, 0));
    private final JBLabel pageStatus = new JBLabel();
    private final Timer pageTimeout = new Timer(10000, event -> showPageNotice("QQ 界面加载超时，请重试加载。"));
    private final HappyuQqService service = HappyuQqService.getInstance();
    private String selected = "";
    private long sequence;
    private boolean active;
    private volatile boolean disposed;
    private boolean ready;
    private boolean showing;
    private JBCefBrowser browser;
    private HappyuAgentPanel agentPanel;
    private String composerAccount = "", composerKey = "", composerName = "";
    private boolean composerConnected;

    public HappyuQqPanel(Project project, Consumer<String> openUrl) {
        this.project = project; this.openUrl = openUrl;
        updates.setRepeats(false);
        pageTimeout.setRepeats(false);
        pageNotice.add(pageStatus, BorderLayout.CENTER);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        JButton retry = new JButton("重试加载"); retry.addActionListener(event -> loadPage()); actions.add(retry);
        JButton settings = new JButton("QQ 连接设置"); settings.addActionListener(event -> settings()); actions.add(settings);
        pageNotice.add(actions, BorderLayout.EAST);
        component.add(pageContent, BorderLayout.CENTER);
        pageContent.add(new JBLabel("选择 QQ 标签以打开消息。", SwingUtilities.CENTER), BorderLayout.CENTER);
        component.addHierarchyListener(event -> { if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) schedulePush(); });
        ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(LafManagerListener.TOPIC,
                source -> onUi(() -> { applyTheme(); schedulePush(); }));
        project.getMessageBus().connect(this).subscribe(HappyuSettings.TOPIC, () -> onUi(this::updateAgentPanelVisibility));
        updateAgentPanelVisibility();
        applyTheme();
    }
    public JComponent getComponent() { return component; }
    public void setActive(boolean active) {
        this.active = active; if (!active) updateSendTarget();
        if (active) ensureBrowserCreated(); schedulePush();
    }
    public void ensureBrowserCreated() {
        if (disposed || browser != null) return;
        if (!JBCefApp.isSupported()) {
            pageContent.removeAll();
            pageContent.add(new JBLabel("当前运行环境不支持 JCEF，无法显示 QQ 消息。", SwingUtilities.CENTER), BorderLayout.CENTER);
            JButton settings = new JButton("QQ 连接设置"); settings.addActionListener(event -> settings()); pageContent.add(settings, BorderLayout.SOUTH);
            component.revalidate(); component.repaint(); return;
        }
        browser = project.getService(HappyuBrowserClient.class).createBrowser("about:blank");
        browser.setOpenLinksInExternalBrowser(false);
        JBCefJSQuery query = JBCefJSQuery.create((JBCefBrowserBase) browser);
        Disposer.register(browser, query);
        query.addHandler(value -> {
            if (disposed || value.length() > 50000) return new JBCefJSQuery.Response(null, 1, "QQ view is unavailable");
            try {
                JsonObject request = JsonParser.parseString(value).getAsJsonObject();
                if (string(request, "action").equals("preview")) return service.authorizeImage(string(request, "url"))
                        ? new JBCefJSQuery.Response("") : new JBCefJSQuery.Response(null, 1, "Image is unavailable");
                SwingUtilities.invokeLater(() -> { if (!disposed && !project.isDisposed()) command(request); });
                return new JBCefJSQuery.Response("");
            } catch (RuntimeException error) { return new JBCefJSQuery.Response(null, 1, "Invalid QQ request"); }
        });
        var cef = browser.getCefBrowser(); var client = browser.getJBCefClient();
        CefRequestHandlerAdapter requests = new CefRequestHandlerAdapter() {
            @Override public boolean onBeforeBrowse(CefBrowser source, CefFrame frame, CefRequest request, boolean userGesture, boolean redirect) {
                String url = request.getURL();
                if (page.matches(url) || url.equals("about:blank")) return false;
                if (userGesture) open(url); return true;
            }
            @Override public boolean onOpenURLFromTab(CefBrowser source, CefFrame frame, String url, boolean userGesture) {
                if (userGesture) open(url); return true;
            }
        };
        CefLifeSpanHandlerAdapter popups = new CefLifeSpanHandlerAdapter() {
            @Override public boolean onBeforePopup(CefBrowser source, CefFrame frame, String url, String name) { open(url); return true; }
        };
        CefLoadHandlerAdapter load = new CefLoadHandlerAdapter() {
            @Override public void onLoadEnd(CefBrowser source, CefFrame frame, int code) {
                if (frame == null || !frame.isMain() || !page.matches(frame.getURL())) return;
                SwingUtilities.invokeLater(() -> {
                    if (disposed) return;
                    String bridge = "request => new Promise((resolve, reject) => { " + query.inject("JSON.stringify(request)", "resolve",
                            "function(code, message) { reject(new Error(message)); }") + " })";
                    execute(page.bootstrap(bridge));
                });
            }
        };
        client.addRequestHandler(requests, cef); client.addLifeSpanHandler(popups, cef); client.addLoadHandler(load, cef);
        Disposer.register(browser, () -> {
            client.removeRequestHandler(requests, cef); client.removeLifeSpanHandler(popups, cef); client.removeLoadHandler(load, cef);
        });
        pageContent.removeAll(); pageContent.add(browser.getComponent(), BorderLayout.CENTER);
        pageContent.add(pageNotice, BorderLayout.SOUTH); component.revalidate(); component.repaint();
        service.subscribe(this::schedulePush, this);
        loadPage();
    }
    private void updateAgentPanelVisibility() {
        if (disposed) return;
        boolean visible = project.getService(HappyuSettings.class).getState().agentPanelVisible;
        if (agentPanel == null && visible) {
            agentPanel = new HappyuAgentPanel(() -> project.getService(HappyuSettings.class).setAgentPanelVisible(false), this::sendText);
            component.add(agentPanel, BorderLayout.SOUTH);
            updateComposer(service.snapshot(selected));
        }
        if (agentPanel != null) {
            agentPanel.setVisible(visible);
            component.revalidate(); component.repaint();
            if (visible) schedulePush();
        }
    }
    private void updateComposer(JsonObject model) {
        composerAccount = string(model, "account"); composerKey = string(model, "selected"); composerName = "";
        composerConnected = model.has("connected") && model.get("connected").getAsBoolean();
        for (var row : model.getAsJsonArray("conversations")) {
            JsonObject chat = row.getAsJsonObject();
            if (composerKey.equals(string(chat, "key"))) {
                composerName = (chat.get("group").getAsBoolean() ? "群 · " : "私聊 · ") + string(chat, "name"); break;
            }
        }
        updateSendTarget();
    }
    private void updateSendTarget() {
        if (agentPanel == null) return;
        String identity = composerAccount.isEmpty() || composerKey.isEmpty() ? "" : composerAccount + "/" + composerKey;
        agentPanel.setSendTarget(identity, composerName, composerConnected && !composerName.isEmpty()
                && ready && active && component.isShowing());
    }
    private CompletableFuture<Void> sendText(String text) {
        if (disposed || !ready || !active || !component.isShowing() || !selected.equals(composerKey))
            return CompletableFuture.failedFuture(new IllegalStateException("当前会话尚不可发送，请重新选择会话。"));
        return service.sendText(composerAccount, composerKey, text);
    }
    private void applyTheme() {
        component.setBackground(UIUtil.getPanelBackground());
        pageContent.setBackground(UIUtil.getPanelBackground());
        pageNotice.setBackground(UIUtil.getPanelBackground());
        if (agentPanel != null) agentPanel.applyTheme();
    }
    private void onUi(Runnable action) {
        Runnable guarded = () -> { if (!disposed && !project.isDisposed()) action.run(); };
        if (SwingUtilities.isEventDispatchThread()) guarded.run(); else SwingUtilities.invokeLater(guarded);
    }
    private void loadPage() {
        if (disposed || browser == null) return;
        ready = false;
        updateSendTarget();
        showPageNotice("正在加载 QQ 消息界面…");
        pageTimeout.restart();
        browser.loadHTML(page.html(), page.url());
    }
    private void showPageNotice(String message) {
        if (disposed) return;
        pageStatus.setText(message); pageNotice.setVisible(true); component.revalidate(); component.repaint();
    }
    private void command(JsonObject request) {
        String action = string(request, "action"), key = string(request, "key");
        switch (action) {
            case "viewReady" -> {
                pageTimeout.stop(); ready = true; pageNotice.setVisible(false);
                component.revalidate(); component.repaint(); schedulePush();
            }
            case "viewError" -> {
                pageTimeout.stop(); ready = false; updateSendTarget(); showPageNotice("QQ 界面初始化失败，请重试加载。");
            }
            case "settings" -> settings();
            case "reconnect" -> service.reconnect();
            case "contacts" -> service.refreshContacts();
            case "open" -> open(string(request, "url"));
            default -> {
                JsonObject snapshot = service.snapshot(selected);
                if (!string(snapshot, "account").equals(string(request, "account"))) return;
                String account = string(snapshot, "account");
                switch (action) {
                    case "select" -> { selected = key; updateComposer(service.snapshot(selected)); schedulePush(); }
                    case "history" -> {
                        String kind = string(request, "kind");
                        if (java.util.Set.of("initial", "earlier", "later", "latest", "refresh").contains(kind)) service.history(account, key, kind);
                    }
                    case "position" -> {
                        if (request.has("position")) service.position(account, key, new Gson().fromJson(request.get("position"), HappyuQqSettings.Position.class));
                    }
                    case "ack" -> { if (active && component.isShowing()) service.acknowledge(account, key, QqMessageStore.number(request, "through")); }
                    case "reply" -> service.reply(account, key, string(request, "id"));
                    case "message" -> service.message(account, key, string(request, "id"));
                    case "cancelLatest" -> service.cancelLatest(account, key);
                    case "image" -> service.image(account, key, string(request, "id"), (int) QqMessageStore.number(request, "index"));
                }
            }
        }
    }
    private void settings() { ShowSettingsUtil.getInstance().showSettingsDialog(project, HappyuQqConfigurable.class); }
    private void open(String value) {
        String url = QqMessageStore.safeLink(value); if (url.isEmpty()) return;
        SwingUtilities.invokeLater(() -> { if (!disposed && !project.isDisposed()) openUrl.accept(url); });
    }
    private void schedulePush() {
        if (disposed) return;
        SwingUtilities.invokeLater(() -> {
            if (!disposed && (showing || active && component.isShowing()) && !updates.isRunning()) updates.start();
        });
    }
    private void push() {
        if (disposed || !ready) return;
        if (!active || !component.isShowing()) {
            updateSendTarget();
            if (showing) execute("window.__happyuQq?.setActive(false);");
            showing = false; return;
        }
        showing = true;
        JsonObject model = service.snapshot(selected); selected = string(model, "selected");
        updateComposer(model);
        model.addProperty("sequence", ++sequence); model.addProperty("active", active && component.isShowing());
        JsonObject theme = new JsonObject();
        Color background = UIUtil.getPanelBackground(), foreground = UIUtil.getLabelForeground();
        theme.addProperty("bg", css(background)); theme.addProperty("fg", css(foreground));
        theme.addProperty("muted", css(UIUtil.getContextHelpForeground())); theme.addProperty("link", css(new JBColor(0x1750A6, 0x6CA8FF)));
        theme.addProperty("border", css(JBColor.border())); theme.addProperty("card", css(UIUtil.getTextFieldBackground()));
        model.add("theme", theme); execute("window.__happyuQq?.update(" + model + ");");
    }
    private void execute(String script) { if (browser != null && !disposed) browser.getCefBrowser().executeJavaScript(script, page.url(), 0); }
    private static String css(Color color) { return "#%02x%02x%02x".formatted(color.getRed(), color.getGreen(), color.getBlue()); }
    @Override public void dispose() {
        if (disposed) return;
        execute("window.__happyuQq?.dispose();"); disposed = true; updates.stop(); pageTimeout.stop(); ready = false;
        if (browser != null) { Disposer.dispose(browser); browser = null; }
        component.removeAll();
    }
}
