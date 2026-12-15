package com.happyu.settings;

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import java.util.Arrays;

public final class HappyuQqConfigurable implements SearchableConfigurable {
    public static final String ID = "com.happyu.settings.qq";
    private JPanel panel;
    private JBTextField endpoint;
    private JPasswordField token;
    private JBCheckBox clearToken;

    @Override public @NotNull String getId() { return ID; }
    @Override public String getDisplayName() { return "happyu QQ"; }
    @Override public JComponent createComponent() {
        if (panel != null) return panel;
        endpoint = new JBTextField(); endpoint.getAccessibleContext().setAccessibleName("OneBot WebSocket address");
        token = new JPasswordField(); token.getAccessibleContext().setAccessibleName("OneBot access token");
        clearToken = new JBCheckBox("清除当前地址保存的令牌");
        panel = FormBuilder.createFormBuilder()
                .addLabeledComponent("OneBot WebSocket 地址：", endpoint)
                .addLabeledComponent("访问令牌（留空保留）：", token)
                .addComponent(clearToken)
                .addComponent(new JBLabel("<html>连接已登录 QQ 的本地 NapCat / OneBot 11 WebSocket 服务端。<br>"
                        + "例如 ws://127.0.0.1:3001/，不是 NapCat WebUI 管理地址。<br>"
                        + "在 happyu 标题栏点击 QQ 打开消息视图；关闭所有 QQ 标签后断开连接。<br>"
                        + "底部交流面板可向选中会话发送文本，不修改 QQ 原客户端的已读状态。<br>"
                        + "令牌按连接地址保存在 IDEA PasswordSafe 中，不写入项目文件。</html>"))
                .addComponentFillVertically(new JPanel(), 0).getPanel();
        reset(); return panel;
    }
    @Override public boolean isModified() {
        if (panel == null) return false;
        char[] password = token.getPassword();
        try { return !endpoint.getText().strip().equals(HappyuQqSettings.getInstance().getState().endpoint) || password.length > 0 || clearToken.isSelected(); }
        finally { Arrays.fill(password, '\0'); }
    }
    @Override public void apply() throws ConfigurationException {
        if (panel == null || !isModified()) return;
        String address;
        try { address = HappyuQqSettings.normalizeEndpoint(endpoint.getText()); }
        catch (IllegalArgumentException error) { throw new ConfigurationException(error.getMessage()); }
        char[] password = token.getPassword();
        try { HappyuQqSettings.getInstance().configure(address, clearToken.isSelected() ? "" : password.length == 0 ? null : new String(password)); }
        catch (RuntimeException error) { throw new ConfigurationException("无法保存 QQ 连接设置，请检查 PasswordSafe。", "happyu QQ"); }
        finally { Arrays.fill(password, '\0'); }
        reset();
    }
    @Override public void reset() {
        if (panel == null) return;
        endpoint.setText(HappyuQqSettings.getInstance().getState().endpoint); token.setText(""); clearToken.setSelected(false);
    }
    @Override public void disposeUIResources() { if (token != null) token.setText(""); panel = null; endpoint = null; token = null; clearToken = null; }
}
