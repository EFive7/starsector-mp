package ssmp.client.campaign;

import com.fs.starfarer.api.campaign.CustomDialogDelegate;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.Fonts;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TextFieldAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.util.List;
import ssmp.client.MpClientConfig;

final class MpSettingsDialogDelegate implements CustomDialogDelegate, CustomUIPanelPlugin {
    interface ResultCallback {
        void onDone(boolean saved, String feedback);
    }

    private static final String BTN_PASTE_CONN = "SSMP_CFG_PASTE";
    private static final String BTN_LOCALHOST = "SSMP_CFG_LOCALHOST";
    private static final String BTN_CLEAR_CERT = "SSMP_CFG_CLEAR_CERT";

    private final float panelWidth;
    private final float panelHeight;
    private final ResultCallback callback;

    private TextFieldAPI nameField;
    private TextFieldAPI hostField;
    private TextFieldAPI portField;
    private TextFieldAPI certField;
    private TextFieldAPI tokenField;
    private ButtonAPI autoHotAlignCheck;
    private LabelAPI feedbackLabel;

    MpSettingsDialogDelegate(float panelWidth, float panelHeight, ResultCallback callback) {
        this.panelWidth = panelWidth;
        this.panelHeight = panelHeight;
        this.callback = callback;
    }

    @Override
    public void createCustomDialog(CustomPanelAPI panel, CustomDialogCallback dialogCallback) {
        MpClientConfig cfg = MpClientConfig.load();
        TooltipMakerAPI el = panel.createUIElement(panelWidth - 16f, panelHeight - 16f, true);

        el.addSectionHeading("SS-MP 联机配置面板（保存后立即生效，同步工具自动读取）", Alignment.MID, 4f);

        float fullW = Math.max(360f, panelWidth - 48f);

        el.addPara("玩家昵称（联机各方请勿重名）：", 8f);
        nameField = el.addTextField(fullW, 28f, Fonts.DEFAULT_SMALL, 4f);
        nameField.setMaxChars(24);
        nameField.setHandleCtrlV(true);
        nameField.setText(cfg.playerName != null && !cfg.playerName.isEmpty() ? cfg.playerName : "Pilot");

        el.addPara("服务器地址（支持直接粘贴 IP:端口#指纹 或域名）：", 8f);
        hostField = el.addTextField(fullW, 28f, Fonts.DEFAULT_SMALL, 4f);
        hostField.setMaxChars(259);
        hostField.setHandleCtrlV(true);
        hostField.setText(cfg.serverHost != null && !cfg.serverHost.isEmpty() ? cfg.serverHost : "127.0.0.1");

        el.addPara("服务器 TCP 端口（默认 25565）：", 8f);
        portField = el.addTextField(160f, 28f, Fonts.DEFAULT_SMALL, 4f);
        portField.setMaxChars(6);
        portField.setHandleCtrlV(true);
        portField.setText(String.valueOf(cfg.serverPort >= 1 && cfg.serverPort <= 65535 ? cfg.serverPort : 25565));

        el.addPara("TLS 证书 SHA-256 指纹（远程联机必填；本机 127.0.0.1 可留空）：", 8f);
        certField = el.addTextField(fullW, 28f, Fonts.DEFAULT_SMALL, 4f);
        certField.setMaxChars(96);
        certField.setHandleCtrlV(true);
        certField.setText(cfg.serverCertificateSha256 != null ? cfg.serverCertificateSha256 : "");

        el.addPara("房间口令（可选，需与服务端 access-token 一致，未设密码留空）：", 8f);
        tokenField = el.addTextField(fullW, 28f, Fonts.DEFAULT_SMALL, 4f);
        tokenField.setMaxChars(64);
        tokenField.setHandleCtrlV(true);
        tokenField.setText(cfg.accessToken != null ? cfg.accessToken : "");

        ButtonAPI pasteBtn = el.addButton("从剪贴板粘贴地址#指纹", BTN_PASTE_CONN, 175f, 26f, 8f);
        ButtonAPI localBtn = el.addButton("重置为本机 127.0.0.1", BTN_LOCALHOST, 155f, 26f, 0f);
        localBtn.getPosition().rightOfTop(pasteBtn, 8f);
        ButtonAPI clearCertBtn = el.addButton("清空指纹", BTN_CLEAR_CERT, 92f, 26f, 0f);
        clearCertBtn.getPosition().rightOfTop(localBtn, 8f);

        autoHotAlignCheck = el.addCheckbox(
                fullW,
                24f,
                "后台下载新存档且处于空闲状态时自动热对齐（无需每次弹窗确认）",
                "SSMP_CFG_HOT_ALIGN_CHECK",
                Fonts.DEFAULT_SMALL,
                Color.CYAN,
                ButtonAPI.UICheckboxSize.SMALL,
                10f
        );
        autoHotAlignCheck.setChecked(cfg.autoHotAlign);

        el.addPara("说明：保存后自动写入 saves/common/ssmp_client_prefs.json.data；若当前已连线，地址/昵称变更将在下次重连生效。", Color.GRAY, 8f);
        feedbackLabel = el.addPara("", Color.CYAN, 6f);

        panel.addUIElement(el).inTL(8f, 8f);
    }

    @Override
    public boolean hasCancelButton() {
        return true;
    }

    @Override
    public String getConfirmText() {
        return "保存配置";
    }

    @Override
    public String getCancelText() {
        return "取消";
    }

    @Override
    public void customDialogConfirm() {
        String rawName = nameField != null ? nameField.getText() : "Pilot";
        String rawHost = hostField != null ? hostField.getText() : "127.0.0.1";
        String rawPort = portField != null ? portField.getText() : "25565";
        String rawCert = certField != null ? certField.getText() : "";
        String rawToken = tokenField != null ? tokenField.getText() : "";
        boolean autoAlign = autoHotAlignCheck != null && autoHotAlignCheck.isChecked();

        MpClientConfig.ParsedAddress pa = MpClientConfig.parseAddressInput(rawHost, rawPort, rawCert);
        if (pa.error != null) {
            if (callback != null) {
                callback.onDone(false, "配置未保存：" + pa.error);
            }
            return;
        }
        String safeName = rawName != null ? rawName.trim() : "";
        if (safeName.isEmpty()) safeName = "Pilot";
        boolean persisted = MpClientConfig.savePreferences(safeName, pa.host, pa.port, pa.certificate, rawToken, autoAlign);
        String msg = persisted
                ? ("已保存并应用配置：" + safeName + " @ " + pa.host + ":" + pa.port)
                : ("已应用本次会话配置（未写入 common 目录）：" + safeName + " @ " + pa.host + ":" + pa.port);
        if (callback != null) {
            callback.onDone(true, msg);
        }
    }

    @Override
    public void customDialogCancel() {
        if (callback != null) {
            callback.onDone(false, "");
        }
    }

    @Override
    public CustomUIPanelPlugin getCustomPanelPlugin() {
        return this;
    }

    @Override
    public void positionChanged(PositionAPI position) {}

    @Override
    public void renderBelow(float alphaMult) {}

    @Override
    public void render(float alphaMult) {}

    @Override
    public void advance(float amount) {}

    @Override
    public void processInput(List<InputEventAPI> events) {}

    @Override
    public void buttonPressed(Object buttonData) {
        if (BTN_LOCALHOST.equals(buttonData)) {
            if (hostField != null) hostField.setText("127.0.0.1");
            if (portField != null) portField.setText("25565");
            if (certField != null) certField.setText("");
            setFeedback("已填入本机 127.0.0.1:25565（点击「保存配置」生效）", Color.CYAN);
            return;
        }
        if (BTN_CLEAR_CERT.equals(buttonData)) {
            if (certField != null) certField.setText("");
            setFeedback("已清空 TLS 指纹框（点击「保存配置」生效）", Color.CYAN);
            return;
        }
        if (BTN_PASTE_CONN.equals(buttonData)) {
            String raw = readClipboardString();
            if (raw.isEmpty()) {
                setFeedback("剪贴板为空或无法读取文本", Color.ORANGE);
                return;
            }
            String curHost = hostField != null ? hostField.getText().trim() : "";
            String curPort = portField != null ? portField.getText() : "25565";
            String curCert = (raw.indexOf('#') < 0 && !raw.equalsIgnoreCase(curHost))
                    ? ""
                    : (certField != null ? certField.getText() : "");
            MpClientConfig.ParsedAddress pa = MpClientConfig.parseAddressInput(raw, curPort, curCert);
            if (pa.error != null) {
                setFeedback("剪贴板内容无效：" + pa.error, Color.ORANGE);
                return;
            }
            if (hostField != null) hostField.setText(pa.host);
            if (portField != null) portField.setText(String.valueOf(pa.port));
            if (certField != null) certField.setText(pa.certificate);
            setFeedback("已从剪贴板解析地址：" + pa.host + ":" + pa.port, Color.GREEN);
        }
    }

    private void setFeedback(String text, Color color) {
        if (feedbackLabel != null) {
            feedbackLabel.setText(text);
            feedbackLabel.setColor(color);
        }
    }

    private static String readClipboardString() {
        try {
            Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            Transferable t = cb != null ? cb.getContents(null) : null;
            if (t != null && t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                String val = (String) t.getTransferData(DataFlavor.stringFlavor);
                return val != null ? val.trim() : "";
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
