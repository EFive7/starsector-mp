package ssmp.client;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import java.awt.Color;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

public final class TitleConfigOverlay {
    private static final String SMALL = "graphics/fonts/insignia15LTaa.fnt";
    private static final String LARGE = "graphics/fonts/insignia21LTaa.fnt";

    private static final Color TEXT_MAIN = new Color(229, 238, 242);
    private static final Color TEXT_HEADING = new Color(238, 248, 252);
    private static final Color TEXT_MUTED = new Color(165, 198, 212);
    private static final Color TEXT_OK = new Color(102, 245, 165);
    private static final Color TEXT_ERR = new Color(255, 110, 110);
    private static final Color TEXT_ACCENT = new Color(120, 232, 224);

    private static final int[] TRACKED_KEYS = new int[] {
        Keyboard.KEY_F10, Keyboard.KEY_ESCAPE, Keyboard.KEY_TAB, Keyboard.KEY_UP, Keyboard.KEY_DOWN,
        Keyboard.KEY_RETURN, Keyboard.KEY_NUMPADENTER, Keyboard.KEY_BACK, Keyboard.KEY_DELETE,
        Keyboard.KEY_A, Keyboard.KEY_B, Keyboard.KEY_C, Keyboard.KEY_D, Keyboard.KEY_E, Keyboard.KEY_F,
        Keyboard.KEY_G, Keyboard.KEY_H, Keyboard.KEY_I, Keyboard.KEY_J, Keyboard.KEY_K, Keyboard.KEY_L,
        Keyboard.KEY_M, Keyboard.KEY_N, Keyboard.KEY_O, Keyboard.KEY_P, Keyboard.KEY_Q, Keyboard.KEY_R,
        Keyboard.KEY_S, Keyboard.KEY_T, Keyboard.KEY_U, Keyboard.KEY_V, Keyboard.KEY_W, Keyboard.KEY_X,
        Keyboard.KEY_Y, Keyboard.KEY_Z,
        Keyboard.KEY_0, Keyboard.KEY_1, Keyboard.KEY_2, Keyboard.KEY_3, Keyboard.KEY_4,
        Keyboard.KEY_5, Keyboard.KEY_6, Keyboard.KEY_7, Keyboard.KEY_8, Keyboard.KEY_9,
        Keyboard.KEY_NUMPAD0, Keyboard.KEY_NUMPAD1, Keyboard.KEY_NUMPAD2, Keyboard.KEY_NUMPAD3,
        Keyboard.KEY_NUMPAD4, Keyboard.KEY_NUMPAD5, Keyboard.KEY_NUMPAD6, Keyboard.KEY_NUMPAD7,
        Keyboard.KEY_NUMPAD8, Keyboard.KEY_NUMPAD9,
        Keyboard.KEY_PERIOD, Keyboard.KEY_DECIMAL, Keyboard.KEY_MINUS, Keyboard.KEY_SUBTRACT,
        Keyboard.KEY_EQUALS, Keyboard.KEY_SLASH, Keyboard.KEY_COMMA, Keyboard.KEY_APOSTROPHE, Keyboard.KEY_SPACE,
        Keyboard.KEY_SEMICOLON, Keyboard.KEY_COLON, Keyboard.KEY_LBRACKET, Keyboard.KEY_RBRACKET,
        Keyboard.KEY_INSERT
    };

    private final Map<String, LabelAPI> fonts = new HashMap<>();
    private final Map<String, String> truncatedCache = new HashMap<>();
    private boolean expanded = false;
    private String nameText;
    private String hostText;
    private String portText;
    private String certText;
    private String tokenText;
    private boolean autoHotAlign;
    private int activeField = 1;
    private String statusText = "";
    private boolean statusOk = true;
    private float blinkTimer = 0f;
    private boolean sawEventsThisFrame = false;
    private boolean prevRawLmb = false;
    private final boolean[] prevRawKeys = new boolean[256];

    private float pillX, pillY, pillW = 252f, pillH = 48f;
    private float panelX, panelY, panelW = 510f, panelH = 460f;
    private float fieldX, fieldW = 240f, fieldH = 29f;
    private float nameY, ipY, portY, certY, tokenY;
    private float pasteIpX, clrIpX, pasteCertX, clrCertX, pasteTokenX, clrTokenX, smallBtnW = 58f;
    private float toggleX, toggleY, toggleW, toggleH = 30f;
    private float saveX, localX, closeX, btnY, actionW = 148f, btnH = 34f;
    private float headerCloseX, headerCloseY, headerCloseSize = 26f;

    public TitleConfigOverlay() {
        reloadFromConfig();
    }

    public void reloadFromConfig() {
        MpClientConfig cfg = MpClientConfig.load();
        this.nameText = (cfg.playerName != null && !cfg.playerName.isEmpty()) ? cfg.playerName : "Pilot";
        this.hostText = (cfg.serverHost != null && !cfg.serverHost.isEmpty()) ? cfg.serverHost : "127.0.0.1";
        this.portText = String.valueOf((cfg.serverPort >= 1 && cfg.serverPort <= 65535) ? cfg.serverPort : 25565);
        this.certText = cfg.serverCertificateSha256 != null ? cfg.serverCertificateSha256 : "";
        this.tokenText = cfg.accessToken != null ? cfg.accessToken : "";
        this.autoHotAlign = cfg.autoHotAlign;
    }

    private void updateLayout() {
        float sw = Global.getSettings().getScreenWidth();
        float sh = Global.getSettings().getScreenHeight();

        pillW = 252f;
        pillH = 48f;
        pillX = 24f;
        pillY = 52f;

        panelW = Math.min(510f, Math.max(420f, sw - 380f));
        panelH = Math.min(460f, sh - 60f);
        if (panelH < 410f) panelH = Math.min(460f, sh - 24f);
        panelX = 24f;
        panelY = Math.max(40f, Math.min(sh - panelH - 110f, (sh - panelH) * 0.42f));
        if (panelY < 16f) panelY = 16f;

        headerCloseX = panelX + panelW - 36f;
        headerCloseY = panelY + panelH - 36f;

        fieldX = panelX + 114f;
        fieldW = panelW - 114f - 140f;
        if (fieldW < 160f) fieldW = 160f;

        nameY = panelY + panelH - 86f;
        ipY = nameY - 43f;
        portY = ipY - 43f;
        certY = portY - 43f;
        tokenY = certY - 43f;

        pasteIpX = fieldX + fieldW + 8f;
        clrIpX = pasteIpX + smallBtnW + 6f;
        pasteCertX = fieldX + fieldW + 8f;
        clrCertX = pasteCertX + smallBtnW + 6f;
        pasteTokenX = fieldX + fieldW + 8f;
        clrTokenX = pasteTokenX + smallBtnW + 6f;

        toggleX = panelX + 20f;
        toggleY = tokenY - 45f;
        toggleW = panelW - 40f;

        btnY = panelY + 38f;
        float gap = 14f;
        actionW = (panelW - 40f - gap * 2f) / 3f;
        saveX = panelX + 20f;
        localX = saveX + actionW + gap;
        closeX = localX + actionW + gap;
    }

    public void processInput(float dt, List<InputEventAPI> events) {
        if (events == null || events.isEmpty()) return;
        sawEventsThisFrame = true;
        updateLayout();

        for (int i = 0; i < events.size(); i++) {
            InputEventAPI ev = events.get(i);
            if (ev.isConsumed()) continue;

            if (ev.isMouseDownEvent() && ev.isLMBDownEvent()) {
                if (handleMouseClick(ev.getX(), ev.getY())) {
                    ev.consume();
                }
                continue;
            }
            if (expanded && ev.isMouseEvent()) {
                if (hit(ev.getX(), ev.getY(), panelX, panelY, panelW, panelH)) {
                    ev.consume();
                }
                continue;
            }
            if (ev.isKeyDownEvent() && !ev.isRepeat()) {
                int key = ev.getEventValue();
                boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
                boolean shift = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
                if (key == Keyboard.KEY_F10) {
                    toggleExpanded();
                    ev.consume();
                    continue;
                }
                if (expanded) {
                    handleKeyDown(key, ev.getEventChar(), ctrl, shift);
                    ev.consume();
                }
                continue;
            }
            if (expanded && ev.isKeyboardEvent()) {
                ev.consume();
            }
        }
    }

    public void advance(float dt) {
        blinkTimer += (dt > 0f ? dt : 0.016f);
        if (!sawEventsThisFrame) {
            pollRawInputFallback();
        } else {
            syncRawInputSnapshot();
        }
        sawEventsThisFrame = false;
    }

    private void syncRawInputSnapshot() {
        prevRawLmb = Mouse.isButtonDown(0);
        for (int k : TRACKED_KEYS) {
            if (k >= 0 && k < prevRawKeys.length) {
                prevRawKeys[k] = Keyboard.isKeyDown(k);
            }
        }
    }

    private void pollRawInputFallback() {
        updateLayout();
        boolean lmb = Mouse.isButtonDown(0);
        if (lmb && !prevRawLmb) {
            float sw = Global.getSettings().getScreenWidth();
            float sh = Global.getSettings().getScreenHeight();
            float dw = Math.max(1f, Display.getWidth());
            float dh = Math.max(1f, Display.getHeight());
            float mx = Mouse.getX() * (sw / dw);
            float my = Mouse.getY() * (sh / dh);
            handleMouseClick(mx, my);
        }
        prevRawLmb = lmb;

        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        boolean shift = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
        for (int k : TRACKED_KEYS) {
            if (k < 0 || k >= prevRawKeys.length) continue;
            boolean down = Keyboard.isKeyDown(k);
            if (down && !prevRawKeys[k]) {
                if (k == Keyboard.KEY_F10) {
                    toggleExpanded();
                } else if (expanded) {
                    handleKeyDown(k, '\0', ctrl, shift);
                }
            }
            prevRawKeys[k] = down;
        }
    }

    private void toggleExpanded() {
        expanded = !expanded;
        statusText = "";
        if (expanded) {
            reloadFromConfig();
        }
    }

    private boolean handleMouseClick(float mx, float my) {
        if (!expanded) {
            if (hit(mx, my, pillX, pillY, pillW, pillH)) {
                toggleExpanded();
                return true;
            }
            return false;
        }
        if (hit(mx, my, headerCloseX, headerCloseY, headerCloseSize, headerCloseSize)) {
            expanded = false;
            return true;
        }
        if (hit(mx, my, fieldX, nameY, fieldW, fieldH)) {
            activeField = 0;
            return true;
        }
        if (hit(mx, my, fieldX, ipY, fieldW, fieldH)) {
            activeField = 1;
            return true;
        }
        if (hit(mx, my, pasteIpX, ipY, smallBtnW, fieldH)) {
            activeField = 1;
            pasteFromClipboard();
            return true;
        }
        if (hit(mx, my, clrIpX, ipY, smallBtnW, fieldH)) {
            hostText = "";
            activeField = 1;
            statusText = "";
            return true;
        }
        if (hit(mx, my, fieldX, portY, 130f, fieldH)) {
            activeField = 2;
            return true;
        }
        if (hit(mx, my, fieldX, certY, fieldW, fieldH)) {
            activeField = 3;
            return true;
        }
        if (hit(mx, my, pasteCertX, certY, smallBtnW, fieldH)) {
            activeField = 3;
            pasteFromClipboard();
            return true;
        }
        if (hit(mx, my, clrCertX, certY, smallBtnW, fieldH)) {
            certText = "";
            activeField = 3;
            statusText = "";
            return true;
        }
        if (hit(mx, my, fieldX, tokenY, fieldW, fieldH)) {
            activeField = 4;
            return true;
        }
        if (hit(mx, my, pasteTokenX, tokenY, smallBtnW, fieldH)) {
            activeField = 4;
            pasteFromClipboard();
            return true;
        }
        if (hit(mx, my, clrTokenX, tokenY, smallBtnW, fieldH)) {
            tokenText = "";
            activeField = 4;
            statusText = "";
            return true;
        }
        if (hit(mx, my, toggleX, toggleY, toggleW, toggleH)) {
            autoHotAlign = !autoHotAlign;
            statusText = "";
            return true;
        }
        if (hit(mx, my, saveX, btnY, actionW, btnH)) {
            saveCurrentConfig();
            return true;
        }
        if (hit(mx, my, localX, btnY, actionW, btnH)) {
            hostText = "127.0.0.1";
            portText = "25565";
            certText = "";
            statusText = "已填入本机 127.0.0.1:25565（点击保存生效）";
            statusOk = true;
            return true;
        }
        if (hit(mx, my, closeX, btnY, actionW, btnH)) {
            expanded = false;
            return true;
        }
        return hit(mx, my, panelX, panelY, panelW, panelH);
    }

    private void handleKeyDown(int key, char eventChar, boolean ctrl, boolean shift) {
        if (key == Keyboard.KEY_ESCAPE) {
            expanded = false;
            return;
        }
        if ((ctrl && key == Keyboard.KEY_V) || (shift && key == Keyboard.KEY_INSERT)) {
            pasteFromClipboard();
            return;
        }
        if (ctrl && key == Keyboard.KEY_C) {
            copyActiveField();
            return;
        }
        if (ctrl && (key == Keyboard.KEY_BACK || key == Keyboard.KEY_U || key == Keyboard.KEY_X)) {
            if (key == Keyboard.KEY_X) copyActiveField();
            clearActiveField();
            return;
        }
        if (key == Keyboard.KEY_TAB) {
            activeField = shift ? ((activeField + 4) % 5) : ((activeField + 1) % 5);
            return;
        }
        if (key == Keyboard.KEY_UP) {
            activeField = (activeField + 4) % 5;
            return;
        }
        if (key == Keyboard.KEY_DOWN) {
            activeField = (activeField + 1) % 5;
            return;
        }
        if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER) {
            saveCurrentConfig();
            return;
        }
        if (key == Keyboard.KEY_DELETE && ctrl) {
            clearActiveField();
            return;
        }
        if (key == Keyboard.KEY_BACK) {
            backspaceActiveField();
            return;
        }
        if (!ctrl) {
            char ch = eventChar;
            if (Character.isISOControl(ch)) {
                ch = keyToAsciiChar(key, shift);
            }
            if (ch != '\0' && !Character.isISOControl(ch)) {
                appendChar(ch);
            }
        }
    }

    private void appendChar(char ch) {
        if (activeField == 0) {
            if (isValidNameChar(ch) && nameText.length() < 24) {
                nameText += ch;
                statusText = "";
            }
        } else if (activeField == 1) {
            if (isValidHostChar(ch) && hostText.length() < 259) {
                hostText += ch;
                statusText = "";
            }
        } else if (activeField == 2) {
            if (ch >= '0' && ch <= '9' && portText.length() < 5) {
                portText += ch;
                statusText = "";
            }
        } else if (activeField == 3) {
            if (isValidHexOrColon(ch) && certText.length() < 96) {
                certText += Character.toLowerCase(ch);
                statusText = "";
            }
        } else {
            if (isValidNameChar(ch) && tokenText.length() < 64) {
                tokenText += ch;
                statusText = "";
            }
        }
    }

    private void backspaceActiveField() {
        if (activeField == 0 && !nameText.isEmpty()) {
            nameText = nameText.substring(0, nameText.length() - 1);
        } else if (activeField == 1 && !hostText.isEmpty()) {
            hostText = hostText.substring(0, hostText.length() - 1);
        } else if (activeField == 2 && !portText.isEmpty()) {
            portText = portText.substring(0, portText.length() - 1);
        } else if (activeField == 3 && !certText.isEmpty()) {
            certText = certText.substring(0, certText.length() - 1);
        } else if (activeField == 4 && !tokenText.isEmpty()) {
            tokenText = tokenText.substring(0, tokenText.length() - 1);
        }
        statusText = "";
    }

    private void clearActiveField() {
        if (activeField == 0) nameText = "";
        else if (activeField == 1) hostText = "";
        else if (activeField == 2) portText = "";
        else if (activeField == 3) certText = "";
        else tokenText = "";
        statusText = "";
    }

    private void copyActiveField() {
        String val;
        if (activeField == 0) val = nameText;
        else if (activeField == 1) {
            MpClientConfig.ParsedAddress pa = MpClientConfig.parseAddressInput(hostText, portText, certText);
            if (pa.error != null) val = hostText;
            else {
                String h = pa.host.indexOf(':') >= 0 ? "[" + pa.host + "]" : pa.host;
                val = h + ":" + pa.port + (pa.certificate.isEmpty() ? "" : "#" + pa.certificate);
            }
        } else if (activeField == 2) val = portText;
        else if (activeField == 3) val = certText;
        else val = tokenText;
        if (val == null || val.isEmpty()) return;
        try {
            Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (cb != null) cb.setContents(new StringSelection(val), null);
        } catch (Throwable ignored) {}
    }

    private void pasteFromClipboard() {
        String raw = "";
        try {
            Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            Transferable t = cb != null ? cb.getContents(null) : null;
            if (t != null && t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                raw = ((String) t.getTransferData(DataFlavor.stringFlavor)).trim();
            }
        } catch (Throwable ex) {
            statusText = "无法读取剪贴板";
            statusOk = false;
            return;
        }
        if (raw.isEmpty()) {
            statusText = "剪贴板为空";
            statusOk = false;
            return;
        }
        if (activeField == 0) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < raw.length() && sb.length() < 24; i++) {
                char c = raw.charAt(i);
                if (isValidNameChar(c)) sb.append(c);
            }
            if (sb.length() > 0) nameText = sb.toString();
        } else if (activeField == 2 && raw.matches("[0-9]{1,5}")) {
            portText = raw;
        } else if (activeField == 3 && raw.indexOf('.') < 0 && raw.indexOf('#') < 0) {
            String norm = MpClientConfig.normalizeCertificate(raw);
            if (!MpClientConfig.isValidSha256OrEmpty(norm)) {
                statusText = "剪贴板指纹格式无效";
                statusOk = false;
                return;
            }
            certText = norm;
        } else if (activeField == 4) {
            tokenText = MpClientConfig.normalizeAccessToken(raw);
        } else {
            String certDefault = (raw.indexOf('#') < 0 && !raw.equalsIgnoreCase(hostText)) ? "" : certText;
            MpClientConfig.ParsedAddress pa = MpClientConfig.parseAddressInput(raw, portText, certDefault);
            if (pa.error != null) {
                statusText = "剪贴板地址格式无效：" + pa.error;
                statusOk = false;
                return;
            }
            hostText = pa.host;
            portText = String.valueOf(pa.port);
            certText = pa.certificate;
        }
        statusText = "已从剪贴板粘贴";
        statusOk = true;
    }

    private void saveCurrentConfig() {
        MpClientConfig.ParsedAddress pa = MpClientConfig.parseAddressInput(hostText, portText, certText);
        if (pa.error != null) {
            statusText = "错误：" + pa.error;
            statusOk = false;
            return;
        }
        hostText = pa.host;
        portText = String.valueOf(pa.port);
        certText = pa.certificate;
        String safeName = nameText != null ? nameText.trim() : "";
        if (safeName.isEmpty()) safeName = "Pilot";
        nameText = safeName;

        String safeToken = MpClientConfig.normalizeAccessToken(tokenText);
        tokenText = safeToken;

        boolean persisted = MpClientConfig.savePreferences(safeName, pa.host, pa.port, pa.certificate, safeToken, autoHotAlign);
        statusText = persisted ? "已保存配置！游戏与同步工具已立即生效" : "已应用本次会话配置";
        statusOk = true;
    }

    private LabelAPI getLabel(boolean heading) {
        String font = heading ? LARGE : SMALL;
        LabelAPI l = fonts.get(font);
        if (l == null) {
            l = Global.getSettings().createLabel("", font);
            fonts.put(font, l);
        }
        return l;
    }

    private void drawLabelText(String text, float x, float y, float maxWidth, Color color, boolean heading, boolean center) {
        if (text == null || text.isEmpty() || maxWidth <= 8f) return;
        LabelAPI l = getLabel(heading);
        String cacheKey = (heading ? "L:" : "S:") + Math.round(maxWidth) + ":" + text;
        String shown = truncatedCache.get(cacheKey);
        if (shown == null) {
            shown = text;
            if (l.computeTextWidth(shown) > maxWidth) {
                int end = shown.length();
                while (end > 0 && l.computeTextWidth(shown.substring(0, end) + "…") > maxWidth) end--;
                shown = (end > 0 ? shown.substring(0, end) : "") + "…";
            }
            if (truncatedCache.size() > 128) truncatedCache.clear();
            truncatedCache.put(cacheKey, shown);
        }
        float drawX = x;
        if (center) {
            float tw = l.computeTextWidth(shown);
            drawX = x + Math.max(0f, (maxWidth - tw) * 0.5f);
        }
        float boxH = heading ? 26f : 19f;
        l.setText(shown);
        l.setColor(color);
        l.getPosition().setSize(maxWidth, boxH).setLocation(drawX, y);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        l.render(1f);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    private void drawFieldText(String text, float x, float y, float maxWidth, Color color) {
        if (text == null || text.isEmpty() || maxWidth <= 8f) return;
        LabelAPI l = getLabel(false);
        String shown = text;
        if (l.computeTextWidth(shown) > maxWidth) {
            int start = 0;
            while (start < shown.length() && l.computeTextWidth("…" + shown.substring(start)) > maxWidth) start++;
            shown = start < shown.length() ? ("…" + shown.substring(start)) : "";
        }
        l.setText(shown);
        l.setColor(color);
        l.getPosition().setSize(maxWidth, 19f).setLocation(x, y);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        l.render(1f);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    public void render() {
        updateLayout();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        if (!expanded) {
            ServerConnectOverlay.fillRect(pillX, pillY, pillW, pillH, 0.06f, 0.14f, 0.22f, 0.92f);
            ServerConnectOverlay.strokeRect(pillX, pillY, pillW, pillH, 1.8f, 0.35f, 0.85f, 1.0f, 0.95f);
            drawLabelText("SS-MP 联机设置 [F10]", pillX + 12f, pillY + 23f, pillW - 24f, TEXT_HEADING, false, false);
            drawLabelText(hostText + ":" + portText, pillX + 12f, pillY + 5f, pillW - 24f, TEXT_MUTED, false, false);
            GL11.glPopAttrib();
            return;
        }

        ServerConnectOverlay.fillRect(panelX, panelY, panelW, panelH, 0.05f, 0.11f, 0.18f, 0.96f);
        ServerConnectOverlay.fillRect(panelX, panelY + panelH - 44f, panelW, 44f, 0.08f, 0.22f, 0.34f, 0.98f);
        ServerConnectOverlay.strokeRect(panelX, panelY, panelW, panelH, 2.2f, 0.38f, 0.90f, 1.0f, 1.0f);
        drawLabelText("SS-MP v0.3.0 · 联机配置面板", panelX + 16f, panelY + panelH - 34f, panelW - 64f, TEXT_HEADING, true, false);

        drawBtn(headerCloseX, headerCloseY, headerCloseSize, headerCloseSize, "×", 0.42f, 0.16f, 0.18f);

        boolean cursorOn = ((int) (blinkTimer * 2.2f) % 2) == 0;
        drawLabelText("玩家昵称：", panelX + 18f, nameY + 6f, 92f, TEXT_MAIN, false, false);
        drawField(fieldX, nameY, fieldW, fieldH, nameText, activeField == 0, cursorOn);

        drawLabelText("服务器地址：", panelX + 18f, ipY + 6f, 92f, TEXT_MAIN, false, false);
        drawField(fieldX, ipY, fieldW, fieldH, hostText, activeField == 1, cursorOn);
        drawBtn(pasteIpX, ipY, smallBtnW, fieldH, "粘贴", 0.12f, 0.34f, 0.50f);
        drawBtn(clrIpX, ipY, smallBtnW, fieldH, "清空", 0.36f, 0.18f, 0.20f);

        drawLabelText("服务端口：", panelX + 18f, portY + 6f, 92f, TEXT_MAIN, false, false);
        drawField(fieldX, portY, 130f, fieldH, portText, activeField == 2, cursorOn);

        drawLabelText("TLS 指纹：", panelX + 18f, certY + 6f, 92f, TEXT_MAIN, false, false);
        drawField(fieldX, certY, fieldW, fieldH, certText, activeField == 3, cursorOn);
        drawBtn(pasteCertX, certY, smallBtnW, fieldH, "粘贴", 0.12f, 0.34f, 0.50f);
        drawBtn(clrCertX, certY, smallBtnW, fieldH, "清空", 0.36f, 0.18f, 0.20f);

        drawLabelText("房间口令：", panelX + 18f, tokenY + 6f, 92f, TEXT_MAIN, false, false);
        String tokenShown = (tokenText.isEmpty() && activeField != 4) ? "未设密码可留空" : tokenText;
        drawFieldColored(fieldX, tokenY, fieldW, fieldH, tokenShown, activeField == 4, cursorOn,
                (tokenText.isEmpty() && activeField != 4) ? TEXT_MUTED : TEXT_HEADING);
        drawBtn(pasteTokenX, tokenY, smallBtnW, fieldH, "粘贴", 0.12f, 0.34f, 0.50f);
        drawBtn(clrTokenX, tokenY, smallBtnW, fieldH, "清空", 0.36f, 0.18f, 0.20f);

        if (autoHotAlign) {
            drawBtn(toggleX, toggleY, toggleW, toggleH, "后台下完空闲自动热对齐：已开启（推荐）", 0.10f, 0.38f, 0.32f);
        } else {
            drawBtn(toggleX, toggleY, toggleW, toggleH, "后台下完空闲自动热对齐：已关闭（手动确认）", 0.26f, 0.22f, 0.14f);
        }

        if (!statusText.isEmpty()) {
            drawLabelText(statusText, panelX + 20f, btnY + btnH + 10f, panelW - 40f, statusOk ? TEXT_OK : TEXT_ERR, false, false);
        }

        drawBtn(saveX, btnY, actionW, btnH, "保存配置", 0.11f, 0.44f, 0.36f);
        drawBtn(localX, btnY, actionW, btnH, "本机默认", 0.14f, 0.28f, 0.44f);
        drawBtn(closeX, btnY, actionW, btnH, "关闭 [ESC]", 0.32f, 0.18f, 0.20f);

        drawLabelText("F10 展开/收起 | Tab 切框 | Ctrl+V 粘贴 | Enter 保存", panelX + 18f, panelY + 12f, panelW - 36f, TEXT_ACCENT, false, false);
        GL11.glPopAttrib();
    }

    private void drawField(float x, float y, float w, float h, String value, boolean focused, boolean cursorOn) {
        drawFieldColored(x, y, w, h, value, focused, cursorOn, TEXT_HEADING);
    }

    private void drawFieldColored(float x, float y, float w, float h, String value, boolean focused, boolean cursorOn, Color textColor) {
        ServerConnectOverlay.fillRect(x, y, w, h, 0.02f, 0.05f, 0.09f, 0.98f);
        if (focused) {
            ServerConnectOverlay.strokeRect(x, y, w, h, 2f, 0.35f, 0.95f, 1.0f, 1.0f);
        } else {
            ServerConnectOverlay.strokeRect(x, y, w, h, 1f, 0.25f, 0.50f, 0.65f, 0.85f);
        }
        String visibleVal = value != null ? value : "";
        String display = (focused && cursorOn) ? (visibleVal + "|") : visibleVal;
        drawFieldText(display, x + 8f, y + (h - 19f) * 0.5f + 1f, w - 16f, textColor);
    }

    private void drawBtn(float x, float y, float w, float h, String label, float r, float g, float b) {
        ServerConnectOverlay.fillRect(x, y, w, h, r, g, b, 0.94f);
        ServerConnectOverlay.strokeRect(x, y, w, h, 1.5f, 0.45f, 0.85f, 0.98f, 0.95f);
        drawLabelText(label, x + 6f, y + (h - 19f) * 0.5f + 1f, w - 12f, TEXT_HEADING, false, true);
    }

    private static boolean hit(float mx, float my, float x, float y, float w, float h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private static boolean isValidNameChar(char c) {
        return !Character.isISOControl(c) && c != '"' && c != '\\' && c != '\r' && c != '\n';
    }

    private static boolean isValidHostChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || c == '.' || c == '-' || c == '_' || c == ':' || c == '[' || c == ']' || c == '%' || c == '#';
    }

    private static boolean isValidHexOrColon(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F') || c == ':';
    }

    private static char keyToAsciiChar(int key, boolean shift) {
        switch (key) {
            case Keyboard.KEY_A: return shift ? 'A' : 'a';
            case Keyboard.KEY_B: return shift ? 'B' : 'b';
            case Keyboard.KEY_C: return shift ? 'C' : 'c';
            case Keyboard.KEY_D: return shift ? 'D' : 'd';
            case Keyboard.KEY_E: return shift ? 'E' : 'e';
            case Keyboard.KEY_F: return shift ? 'F' : 'f';
            case Keyboard.KEY_G: return shift ? 'G' : 'g';
            case Keyboard.KEY_H: return shift ? 'H' : 'h';
            case Keyboard.KEY_I: return shift ? 'I' : 'i';
            case Keyboard.KEY_J: return shift ? 'J' : 'j';
            case Keyboard.KEY_K: return shift ? 'K' : 'k';
            case Keyboard.KEY_L: return shift ? 'L' : 'l';
            case Keyboard.KEY_M: return shift ? 'M' : 'm';
            case Keyboard.KEY_N: return shift ? 'N' : 'n';
            case Keyboard.KEY_O: return shift ? 'O' : 'o';
            case Keyboard.KEY_P: return shift ? 'P' : 'p';
            case Keyboard.KEY_Q: return shift ? 'Q' : 'q';
            case Keyboard.KEY_R: return shift ? 'R' : 'r';
            case Keyboard.KEY_S: return shift ? 'S' : 's';
            case Keyboard.KEY_T: return shift ? 'T' : 't';
            case Keyboard.KEY_U: return shift ? 'U' : 'u';
            case Keyboard.KEY_V: return shift ? 'V' : 'v';
            case Keyboard.KEY_W: return shift ? 'W' : 'w';
            case Keyboard.KEY_X: return shift ? 'X' : 'x';
            case Keyboard.KEY_Y: return shift ? 'Y' : 'y';
            case Keyboard.KEY_Z: return shift ? 'Z' : 'z';
            case Keyboard.KEY_0: return shift ? ')' : '0';
            case Keyboard.KEY_NUMPAD0: return '0';
            case Keyboard.KEY_1: return shift ? '!' : '1';
            case Keyboard.KEY_NUMPAD1: return '1';
            case Keyboard.KEY_2: return shift ? '@' : '2';
            case Keyboard.KEY_NUMPAD2: return '2';
            case Keyboard.KEY_3: return shift ? '#' : '3';
            case Keyboard.KEY_NUMPAD3: return '3';
            case Keyboard.KEY_4: return shift ? '$' : '4';
            case Keyboard.KEY_NUMPAD4: return '4';
            case Keyboard.KEY_5: return shift ? '%' : '5';
            case Keyboard.KEY_NUMPAD5: return '5';
            case Keyboard.KEY_6: return shift ? '^' : '6';
            case Keyboard.KEY_NUMPAD6: return '6';
            case Keyboard.KEY_7: return shift ? '&' : '7';
            case Keyboard.KEY_NUMPAD7: return '7';
            case Keyboard.KEY_8: return shift ? '*' : '8';
            case Keyboard.KEY_NUMPAD8: return '8';
            case Keyboard.KEY_9: return shift ? '(' : '9';
            case Keyboard.KEY_NUMPAD9: return '9';
            case Keyboard.KEY_PERIOD:
            case Keyboard.KEY_DECIMAL: return '.';
            case Keyboard.KEY_LBRACKET: return '[';
            case Keyboard.KEY_RBRACKET: return ']';
            case Keyboard.KEY_MINUS:
            case Keyboard.KEY_SUBTRACT: return shift ? '_' : '-';
            case Keyboard.KEY_EQUALS: return shift ? '+' : '=';
            case Keyboard.KEY_SLASH: return shift ? '?' : '/';
            case Keyboard.KEY_COMMA: return ',';
            case Keyboard.KEY_APOSTROPHE: return '\'';
            case Keyboard.KEY_SPACE: return ' ';
            case Keyboard.KEY_SEMICOLON:
            case Keyboard.KEY_COLON: return ':';
            default: return '\0';
        }
    }
}
