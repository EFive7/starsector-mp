package ssmp.client;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.datatransfer.Transferable;
import java.util.List;
import org.lwjgl.Sys;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

public final class ServerConnectOverlay {
    private static final int MAX_ADDRESS_LENGTH = 259;
    public interface ConnectCallback {
        void onConnect(String playerName, String host, int port);
        void onDisconnect();
    }

    private boolean visible = true;
    private boolean canDisconnect = false;
    private String nameText;
    private String hostText;
    private String portText;
    private String pinnedHost, certificate;
    private int activeField = 1;
    private String errorText = "";
    private float blinkTimer = 0f;

    private float panelX, panelY, panelW = 620f, panelH = 355f;
    private float nameX, nameY, nameW = 310f, nameH = 34f;
    private float ipX, ipY, ipW = 310f, ipH = 34f;
    private float pasteBtnX, pasteBtnW = 68f;
    private float clrBtnX, clrBtnW = 54f;
    private float portX, portY, portW = 160f, portH = 34f;
    private float btnX, btnY, btnW = 248f, btnH = 42f;
    private float discBtnX, discBtnW = 248f;

    public ServerConnectOverlay(MpClientConfig initialConfig) {
        this.nameText = (initialConfig.playerName != null && !initialConfig.playerName.isEmpty())
                ? initialConfig.playerName : "Pilot";
        this.hostText = (initialConfig.serverHost != null && !initialConfig.serverHost.isEmpty())
                ? initialConfig.serverHost : "127.0.0.1";
        this.portText = String.valueOf(initialConfig.serverPort > 0 ? initialConfig.serverPort : 25565);
        certificate = initialConfig.serverCertificateSha256 != null ? initialConfig.serverCertificateSha256 : "";
        splitHostPortIfPresent();
        pinnedHost = hostText;
    }

    String certificateFor(String host) { return host.equalsIgnoreCase(pinnedHost) ? certificate : ""; }

    public boolean isVisible() {
        return visible;
    }

    public void show() {
        this.visible = true;
        this.errorText = "";
    }

    public void hide() {
        this.visible = false;
    }

    public void setCanDisconnect(boolean canDisconnect) {
        this.canDisconnect = canDisconnect;
    }

    private void updateLayout() {
        float sw = Global.getSettings().getScreenWidth();
        float sh = Global.getSettings().getScreenHeight();
        panelX = (sw - panelW) * 0.5f;
        panelY = (sh - panelH) * 0.5f;

        nameX = panelX + 150f;
        nameY = panelY + panelH - 112f;

        ipX = panelX + 150f;
        ipY = panelY + panelH - 162f;
        pasteBtnX = ipX + ipW + 8f;
        clrBtnX = pasteBtnX + pasteBtnW + 6f;

        portX = panelX + 150f;
        portY = panelY + panelH - 212f;

        btnY = panelY + 50f;
        if (canDisconnect) {
            btnW = 256f;
            btnX = panelX + 36f;
            discBtnW = 256f;
            discBtnX = panelX + panelW - 36f - discBtnW;
        } else {
            btnW = 256f;
            btnX = panelX + (panelW - btnW) * 0.5f;
        }
    }

    public void processInput(float dt, List<InputEventAPI> events, ConnectCallback callback) {
        if (!visible || events == null) return;
        updateLayout();
        blinkTimer += (dt > 0f ? dt : 0.016f);

        for (int i = 0; i < events.size(); i++) {
            InputEventAPI ev = events.get(i);
            if (ev.isConsumed()) continue;

            if (ev.isKeyboardEvent() && ev.getEventValue() == Keyboard.KEY_ESCAPE) {
                if (canDisconnect) ev.consume();
                continue;
            }

            if (ev.isMouseDownEvent() && ev.isLMBDownEvent()) {
                float mx = ev.getX();
                float my = ev.getY();
                if (hit(mx, my, nameX, nameY, nameW, nameH)) {
                    activeField = 0;
                } else if (hit(mx, my, ipX, ipY, ipW, ipH)) {
                    activeField = 1;
                } else if (hit(mx, my, pasteBtnX, ipY, pasteBtnW, ipH)) {
                    activeField = 1;
                    pasteFromClipboard(true);
                } else if (hit(mx, my, clrBtnX, ipY, clrBtnW, ipH)) {
                    activeField = 1;
                    clearActiveField();
                } else if (hit(mx, my, portX, portY, portW, portH)) {
                    activeField = 2;
                } else if (hit(mx, my, btnX, btnY, btnW, btnH)) {
                    tryConnect(callback);
                } else if (canDisconnect && hit(mx, my, discBtnX, btnY, discBtnW, btnH)) {
                    if (callback != null) {
                        callback.onDisconnect();
                    }
                }
                ev.consume();
                continue;
            }

            if (ev.isKeyDownEvent()) {
                int key = ev.getEventValue();
                boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
                boolean shift = Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);

                if (ctrl && key == Keyboard.KEY_V) {
                    pasteFromClipboard(false);
                    ev.consume();
                    continue;
                }
                if (shift && key == Keyboard.KEY_INSERT) {
                    pasteFromClipboard(false);
                    ev.consume();
                    continue;
                }
                if (ctrl && key == Keyboard.KEY_C) {
                    copyActiveFieldToClipboard();
                    ev.consume();
                    continue;
                }
                if (ctrl && (key == Keyboard.KEY_BACK || key == Keyboard.KEY_U || key == Keyboard.KEY_X)) {
                    if (key == Keyboard.KEY_X) {
                        copyActiveFieldToClipboard();
                    }
                    clearActiveField();
                    ev.consume();
                    continue;
                }

                if (key == Keyboard.KEY_TAB) {
                    activeField = shift ? ((activeField + 2) % 3) : ((activeField + 1) % 3);
                } else if (key == Keyboard.KEY_UP) {
                    activeField = (activeField + 2) % 3;
                } else if (key == Keyboard.KEY_DOWN) {
                    activeField = (activeField + 1) % 3;
                } else if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER) {
                    tryConnect(callback);
                } else if (canDisconnect && key == Keyboard.KEY_END) {
                    if (callback != null) {
                        callback.onDisconnect();
                    }
                } else if (key == Keyboard.KEY_DELETE) {
                    clearActiveField();
                } else if (key == Keyboard.KEY_BACK) {
                    if (activeField == 0 && nameText.length() > 0) {
                        nameText = nameText.substring(0, nameText.length() - 1);
                    } else if (activeField == 1 && hostText.length() > 0) {
                        hostText = hostText.substring(0, hostText.length() - 1);
                    } else if (activeField == 2 && portText.length() > 0) {
                        portText = portText.substring(0, portText.length() - 1);
                    }
                    errorText = "";
                } else if (!ctrl) {
                    char ch = ev.getEventChar();
                    if (ch <= 32 || ch >= 127) {
                        ch = keyToAsciiChar(key, shift);
                    }
                    if (ch > 32 && ch < 127) {
                        appendCharToActiveField(ch);
                    }
                }
                ev.consume();
                continue;
            }

            if (ev.isKeyboardEvent() || ev.isMouseEvent()) {
                ev.consume();
            }
        }
    }

    private void appendCharToActiveField(char ch) {
        if (activeField == 0) {
            if (isValidNameChar(ch) && nameText.length() < 20) {
                nameText += ch;
                errorText = "";
            }
        } else if (activeField == 1) {
            if (isValidHostChar(ch) && hostText.length() < MAX_ADDRESS_LENGTH) {
                hostText += ch;
                errorText = "";
            }
        } else {
            if (ch >= '0' && ch <= '9' && portText.length() < 20) {
                portText += ch;
                errorText = "";
            }
        }
    }

    private void clearActiveField() {
        if (activeField == 0) {
            nameText = "";
        } else if (activeField == 1) {
            hostText = "";
        } else if (activeField == 2) {
            portText = "";
        }
        errorText = "";
    }

    private void copyActiveFieldToClipboard() {
        String val;
        if (activeField == 0) {
            val = nameText;
        } else if (activeField == 1) {
            if (!splitHostPortIfPresent()) return;
            String host = hostText.indexOf(':') >= 0 ? "[" + hostText + "]" : hostText;
            val = portText.isEmpty() ? host : host + ":" + portText;
            if (!certificateFor(hostText).isEmpty()) val += "#" + certificate;
        } else {
            val = portText;
        }
        if (val == null || val.isEmpty()) return;
        try {
            Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (cb != null) {
                cb.setContents(new StringSelection(val), null);
            }
        } catch (Throwable ignored) {}
    }

    private static String readSystemClipboard() {
        try {
            String s = Sys.getClipboard();
            if (s != null && !s.isEmpty()) return s;
        } catch (Throwable ignored) {}
        try {
            Clipboard cb = Toolkit.getDefaultToolkit().getSystemClipboard();
            if (cb != null) {
                Transferable t = cb.getContents(null);
                if (t != null && t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                    Object data = t.getTransferData(DataFlavor.stringFlavor);
                    if (data instanceof String) return (String) data;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private void pasteFromClipboard(boolean forceHostField) {
        pasteText(readSystemClipboard(), forceHostField);
    }

    private void pasteText(String raw, boolean forceHostField) {
        if (raw == null) return;
        String clean = raw.trim();
        if (clean.isEmpty()) return;

        int schemeIdx = clean.indexOf("://");
        if (schemeIdx >= 0) {
            clean = clean.substring(schemeIdx + 3).trim();
        }
        String extractedPin = null;
        int hashIdx = clean.lastIndexOf('#');
        if (hashIdx >= 0) {
            extractedPin = clean.substring(hashIdx + 1).trim();
            clean = clean.substring(0, hashIdx).trim();
        }
        int slashIdx = clean.indexOf('/');
        if (slashIdx >= 0) {
            clean = clean.substring(0, slashIdx).trim();
        }

        int targetField = forceHostField ? 1 : activeField;
        if (targetField == 0) {
            String f = filterNameString(clean);
            if (!f.isEmpty()) {
                nameText = f;
                errorText = "";
            }
        } else if (targetField == 1 || clean.indexOf(':') >= 0) {
            String pin = null;
            if (extractedPin != null) {
                String normalizedPin = extractedPin.replace(":", "").trim();
                if (!normalizedPin.matches("[0-9a-fA-F]{64}")) {
                    errorText = "INVALID SHA-256 FINGERPRINT";
                    return;
                }
                pin = normalizedPin;
            }
            hostText = clean.length() <= MAX_ADDRESS_LENGTH ? clean : "";
            errorText = !hostText.isEmpty() && splitHostPortIfPresent() ? "" : "ERROR: INVALID SERVER ADDRESS";
            if (errorText.isEmpty() && pin != null) { pinnedHost = hostText; certificate = pin; }
        } else if (targetField == 2) {
            portText = clean.length() <= 5 ? clean : "";
            errorText = decimalPort(portText) ? "" : "ERROR: INVALID PORT NUMBER";
        }
    }

    private boolean splitHostPortIfPresent() {
        String address = hostText.trim();
        if (address.length() > MAX_ADDRESS_LENGTH) return false;
        String host = address;
        String port = null;
        int firstColon = address.indexOf(':');
        if (address.startsWith("[")) {
            int end = address.indexOf(']');
            if (end < 2 || firstColon < 1 || firstColon >= end) return false;
            host = address.substring(1, end);
            if (end + 1 < address.length()) {
                if (address.charAt(end + 1) != ':') return false;
                port = address.substring(end + 2);
            }
        } else if (firstColon >= 0 && firstColon == address.lastIndexOf(':')) {
            host = address.substring(0, firstColon);
            port = address.substring(firstColon + 1);
        }
        if (host.isEmpty() || host.length() > 253 || (port != null && !decimalPort(port))) return false;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c == '[' || c == ']' || !isValidHostChar(c)) return false;
        }
        hostText = host;
        if (port != null) portText = port;
        return true;
    }

    private static String filterNameString(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length() && sb.length() < 20; i++) {
            char c = s.charAt(i);
            if (isValidNameChar(c)) sb.append(c);
        }
        return sb.toString();
    }

    private static boolean decimalPort(String value) {
        if (value.isEmpty() || value.length() > 5) return false;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        }
        return true;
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
            case Keyboard.KEY_0:
            case Keyboard.KEY_NUMPAD0: return '0';
            case Keyboard.KEY_1:
            case Keyboard.KEY_NUMPAD1: return '1';
            case Keyboard.KEY_2:
            case Keyboard.KEY_NUMPAD2: return '2';
            case Keyboard.KEY_3:
            case Keyboard.KEY_NUMPAD3: return '3';
            case Keyboard.KEY_4:
            case Keyboard.KEY_NUMPAD4: return '4';
            case Keyboard.KEY_5:
            case Keyboard.KEY_NUMPAD5: return '5';
            case Keyboard.KEY_6:
            case Keyboard.KEY_NUMPAD6: return '6';
            case Keyboard.KEY_7:
            case Keyboard.KEY_NUMPAD7: return '7';
            case Keyboard.KEY_8:
            case Keyboard.KEY_NUMPAD8: return '8';
            case Keyboard.KEY_9:
            case Keyboard.KEY_NUMPAD9: return '9';
            case Keyboard.KEY_PERIOD:
            case Keyboard.KEY_DECIMAL: return '.';
            case Keyboard.KEY_LBRACKET: return '[';
            case Keyboard.KEY_RBRACKET: return ']';
            case Keyboard.KEY_MINUS:
            case Keyboard.KEY_SUBTRACT: return shift ? '_' : '-';
            case Keyboard.KEY_SEMICOLON:
            case Keyboard.KEY_COLON: return ':';
            default: return '\0';
        }
    }

    private void tryConnect(ConnectCallback callback) {
        if (!splitHostPortIfPresent()) {
            errorText = "ERROR: INVALID SERVER ADDRESS";
            activeField = 1;
            return;
        }
        String n = nameText.trim();
        if (n.isEmpty()) n = "Pilot";
        String h = hostText.trim();
        if (!decimalPort(portText)) {
            errorText = "ERROR: INVALID PORT NUMBER";
            activeField = 2;
            return;
        }
        int p = Integer.parseInt(portText);
        if (p < 1 || p > 65535) {
            errorText = "ERROR: PORT MUST BE 1 - 65535";
            activeField = 2;
            return;
        }
        errorText = "";
        visible = false;
        if (callback != null) {
            callback.onConnect(n, h, p);
        }
    }

    private static boolean isValidNameChar(char c) {
        return !Character.isISOControl(c) && c != '"' && c != '\\' && c != '\r' && c != '\n';
    }

    private static boolean isValidHostChar(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || c == '.' || c == '-' || c == '_' || c == ':' || c == '[' || c == ']' || c == '%';
    }

    private static boolean hit(float mx, float my, float x, float y, float w, float h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    public void render() {
        if (!visible) return;
        updateLayout();

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        float sw = Global.getSettings().getScreenWidth();
        float sh = Global.getSettings().getScreenHeight();

        fillRect(0f, 0f, sw, sh, 0.01f, 0.03f, 0.06f, 0.72f);

        fillRect(panelX, panelY, panelW, panelH, 0.05f, 0.12f, 0.19f, 0.97f);
        fillRect(panelX, panelY + panelH - 52f, panelW, 52f, 0.08f, 0.24f, 0.36f, 0.98f);
        strokeRect(panelX, panelY, panelW, panelH, 2.5f, 0.40f, 0.92f, 1.0f, 1.0f);

        drawText("STARSECTOR MP - TCP SERVER CONNECT", panelX + 24f, panelY + panelH - 36f, 2.4f, 0.85f, 0.98f, 1.0f, 1.0f);

        boolean cursorOn = ((int) (blinkTimer * 2.2f) % 2) == 0;

        drawText("PLAYER:", panelX + 24f, nameY + 10f, 2.0f, 0.75f, 0.90f, 0.98f, 1.0f);
        drawInputBox(nameX, nameY, nameW, nameH, nameText, activeField == 0, cursorOn);

        drawText("SERVER IP:", panelX + 24f, ipY + 10f, 2.0f, 0.75f, 0.90f, 0.98f, 1.0f);
        drawInputBox(ipX, ipY, ipW, ipH, hostText, activeField == 1, cursorOn);
        drawSmallButton(pasteBtnX, ipY, pasteBtnW, ipH, "PASTE", 0.12f, 0.36f, 0.52f);
        drawSmallButton(clrBtnX, ipY, clrBtnW, ipH, "CLR", 0.38f, 0.18f, 0.20f);

        drawText("PORT:", panelX + 24f, portY + 10f, 2.0f, 0.75f, 0.90f, 0.98f, 1.0f);
        drawInputBox(portX, portY, portW, portH, portText, activeField == 2, cursorOn);


        if (!errorText.isEmpty()) {
            drawText(errorText, panelX + 24f, btnY + btnH + 14f, 1.8f, 1.0f, 0.38f, 0.38f, 1.0f);
        }

        fillRect(btnX, btnY, btnW, btnH, 0.10f, 0.45f, 0.36f, 0.95f);
        strokeRect(btnX, btnY, btnW, btnH, 2f, 0.35f, 1.0f, 0.75f, 1.0f);
        drawText("CONNECT (ENTER)", btnX + 28f, btnY + 14f, 2.1f, 0.95f, 1.0f, 0.96f, 1.0f);

        if (canDisconnect) {
            fillRect(discBtnX, btnY, discBtnW, btnH, 0.48f, 0.14f, 0.16f, 0.95f);
            strokeRect(discBtnX, btnY, discBtnW, btnH, 2f, 1.0f, 0.42f, 0.42f, 1.0f);
            drawText("DISCONNECT (END)", discBtnX + 22f, btnY + 14f, 2.1f, 1.0f, 0.92f, 0.92f, 1.0f);
        }

        drawText("CTRL+V: PASTE | CTRL+C: COPY | DEL: CLEAR | TAB: FIELD | F10: CLOSE", panelX + 20f, panelY + 16f, 1.4f, 0.55f, 0.78f, 0.90f, 0.95f);

        GL11.glPopAttrib();
    }

    private void drawInputBox(float x, float y, float w, float h, String value, boolean focused, boolean cursorOn) {
        fillRect(x, y, w, h, 0.02f, 0.05f, 0.09f, 0.98f);
        if (focused) {
            strokeRect(x, y, w, h, 2f, 0.35f, 0.95f, 1.0f, 1.0f);
        } else {
            strokeRect(x, y, w, h, 1f, 0.25f, 0.50f, 0.65f, 0.85f);
        }
        String visibleVal = (value != null) ? value : "";
        int maxChars = Math.max(8, (int) ((w - 20f) / 11.4f));
        if (visibleVal.length() > maxChars) {
            visibleVal = visibleVal.substring(visibleVal.length() - maxChars);
        }
        String display = (focused && cursorOn) ? (visibleVal + "_") : visibleVal;
        drawText(display, x + 10f, y + 10f, 1.9f, 0.95f, 0.98f, 1.0f, 1.0f);
    }

    private void drawSmallButton(float x, float y, float w, float h, String label, float r, float g, float b) {
        fillRect(x, y, w, h, r, g, b, 0.94f);
        strokeRect(x, y, w, h, 1.5f, 0.45f, 0.85f, 0.98f, 0.95f);
        drawText(label, x + 9f, y + 11f, 1.7f, 0.96f, 0.99f, 1.0f, 1.0f);
    }

    static void fillRect(float x, float y, float w, float h, float r, float g, float b, float a) {
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + w, y);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x, y + h);
        GL11.glEnd();
    }

    static void strokeRect(float x, float y, float w, float h, float lineWidth, float r, float g, float b, float a) {
        GL11.glLineWidth(lineWidth);
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_LINE_LOOP);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x + w, y);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x, y + h);
        GL11.glEnd();
    }

    static void drawText(String text, float x, float y, float scale, float r, float g, float b, float a) {
        if (text == null || text.isEmpty()) return;
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        float cursorX = x;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int[] rows = glyph(c);
            for (int row = 0; row < 7; row++) {
                int bits = rows[row];
                if (bits == 0) continue;
                float py = y + (6 - row) * scale;
                for (int col = 0; col < 5; col++) {
                    if ((bits & (1 << (4 - col))) != 0) {
                        float px = cursorX + col * scale;
                        GL11.glVertex2f(px, py);
                        GL11.glVertex2f(px + scale, py);
                        GL11.glVertex2f(px + scale, py + scale);
                        GL11.glVertex2f(px, py + scale);
                    }
                }
            }
            cursorX += 6f * scale;
        }
        GL11.glEnd();
    }

    private static final int[] BLANK = {0, 0, 0, 0, 0, 0, 0};

    private static int[] glyph(char c) {
        switch (c) {
            case '0': return new int[]{0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110};
            case '1': return new int[]{0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110};
            case '2': return new int[]{0b01110, 0b10001, 0b00001, 0b00110, 0b01000, 0b10000, 0b11111};
            case '3': return new int[]{0b11110, 0b00001, 0b00001, 0b01110, 0b00001, 0b00001, 0b11110};
            case '4': return new int[]{0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010};
            case '5': return new int[]{0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110};
            case '6': return new int[]{0b01110, 0b10000, 0b11110, 0b10001, 0b10001, 0b10001, 0b01110};
            case '7': return new int[]{0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000};
            case '8': return new int[]{0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110};
            case '9': return new int[]{0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00001, 0b01110};
            case 'A': return new int[]{0b01110, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001};
            case 'B': return new int[]{0b11110, 0b10001, 0b10001, 0b11110, 0b10001, 0b10001, 0b11110};
            case 'C': return new int[]{0b01110, 0b10001, 0b10000, 0b10000, 0b10000, 0b10001, 0b01110};
            case 'D': return new int[]{0b11100, 0b10010, 0b10001, 0b10001, 0b10001, 0b10010, 0b11100};
            case 'E': return new int[]{0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b11111};
            case 'F': return new int[]{0b11111, 0b10000, 0b10000, 0b11110, 0b10000, 0b10000, 0b10000};
            case 'G': return new int[]{0b01110, 0b10001, 0b10000, 0b10111, 0b10001, 0b10001, 0b01110};
            case 'H': return new int[]{0b10001, 0b10001, 0b10001, 0b11111, 0b10001, 0b10001, 0b10001};
            case 'I': return new int[]{0b01110, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110};
            case 'J': return new int[]{0b00111, 0b00010, 0b00010, 0b00010, 0b10010, 0b10010, 0b01100};
            case 'K': return new int[]{0b10001, 0b10010, 0b10100, 0b11000, 0b10100, 0b10010, 0b10001};
            case 'L': return new int[]{0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b10000, 0b11111};
            case 'M': return new int[]{0b10001, 0b11011, 0b10101, 0b10101, 0b10001, 0b10001, 0b10001};
            case 'N': return new int[]{0b10001, 0b11001, 0b10101, 0b10011, 0b10001, 0b10001, 0b10001};
            case 'O': return new int[]{0b01110, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110};
            case 'P': return new int[]{0b11110, 0b10001, 0b10001, 0b11110, 0b10000, 0b10000, 0b10000};
            case 'Q': return new int[]{0b01110, 0b10001, 0b10001, 0b10001, 0b10101, 0b10010, 0b01101};
            case 'R': return new int[]{0b11110, 0b10001, 0b10001, 0b11110, 0b10100, 0b10010, 0b10001};
            case 'S': return new int[]{0b01111, 0b10000, 0b10000, 0b01110, 0b00001, 0b00001, 0b11110};
            case 'T': return new int[]{0b11111, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100};
            case 'U': return new int[]{0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01110};
            case 'V': return new int[]{0b10001, 0b10001, 0b10001, 0b10001, 0b10001, 0b01010, 0b00100};
            case 'W': return new int[]{0b10001, 0b10001, 0b10001, 0b10101, 0b10101, 0b11011, 0b10001};
            case 'X': return new int[]{0b10001, 0b10001, 0b01010, 0b00100, 0b01010, 0b10001, 0b10001};
            case 'Y': return new int[]{0b10001, 0b10001, 0b01010, 0b00100, 0b00100, 0b00100, 0b00100};
            case 'Z': return new int[]{0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b10000, 0b11111};
            case 'a': return new int[]{0b00000, 0b00000, 0b01110, 0b00001, 0b01111, 0b10001, 0b01111};
            case 'b': return new int[]{0b10000, 0b10000, 0b11110, 0b10001, 0b10001, 0b10001, 0b11110};
            case 'c': return new int[]{0b00000, 0b00000, 0b01110, 0b10001, 0b10000, 0b10001, 0b01110};
            case 'd': return new int[]{0b00001, 0b00001, 0b01111, 0b10001, 0b10001, 0b10001, 0b01111};
            case 'e': return new int[]{0b00000, 0b00000, 0b01110, 0b10001, 0b11111, 0b10000, 0b01110};
            case 'f': return new int[]{0b00110, 0b01001, 0b01000, 0b11100, 0b01000, 0b01000, 0b01000};
            case 'g': return new int[]{0b00000, 0b01111, 0b10001, 0b10001, 0b01111, 0b00001, 0b01110};
            case 'h': return new int[]{0b10000, 0b10000, 0b11110, 0b10001, 0b10001, 0b10001, 0b10001};
            case 'i': return new int[]{0b00100, 0b00000, 0b01100, 0b00100, 0b00100, 0b00100, 0b01110};
            case 'j': return new int[]{0b00010, 0b00000, 0b00110, 0b00010, 0b00010, 0b10010, 0b01100};
            case 'k': return new int[]{0b10000, 0b10000, 0b10010, 0b10100, 0b11000, 0b10100, 0b10010};
            case 'l': return new int[]{0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110};
            case 'm': return new int[]{0b00000, 0b00000, 0b11010, 0b10101, 0b10101, 0b10001, 0b10001};
            case 'n': return new int[]{0b00000, 0b00000, 0b11110, 0b10001, 0b10001, 0b10001, 0b10001};
            case 'o': return new int[]{0b00000, 0b00000, 0b01110, 0b10001, 0b10001, 0b10001, 0b01110};
            case 'p': return new int[]{0b00000, 0b11110, 0b10001, 0b10001, 0b11110, 0b10000, 0b10000};
            case 'q': return new int[]{0b00000, 0b01111, 0b10001, 0b10001, 0b01111, 0b00001, 0b00001};
            case 'r': return new int[]{0b00000, 0b00000, 0b10110, 0b11001, 0b10000, 0b10000, 0b10000};
            case 's': return new int[]{0b00000, 0b00000, 0b01111, 0b10000, 0b01110, 0b00001, 0b11110};
            case 't': return new int[]{0b01000, 0b01000, 0b11100, 0b01000, 0b01000, 0b01001, 0b00110};
            case 'u': return new int[]{0b00000, 0b00000, 0b10001, 0b10001, 0b10001, 0b10001, 0b01111};
            case 'v': return new int[]{0b00000, 0b00000, 0b10001, 0b10001, 0b10001, 0b01010, 0b00100};
            case 'w': return new int[]{0b00000, 0b00000, 0b10001, 0b10001, 0b10101, 0b10101, 0b01010};
            case 'x': return new int[]{0b00000, 0b00000, 0b10001, 0b01010, 0b00100, 0b01010, 0b10001};
            case 'y': return new int[]{0b00000, 0b10001, 0b10001, 0b10001, 0b01111, 0b00001, 0b01110};
            case 'z': return new int[]{0b00000, 0b00000, 0b11111, 0b00010, 0b00100, 0b01000, 0b11111};
            case '.': return new int[]{0b00000, 0b00000, 0b00000, 0b00000, 0b00000, 0b01100, 0b01100};
            case ':': return new int[]{0b00000, 0b01100, 0b01100, 0b00000, 0b01100, 0b01100, 0b00000};
            case '-': return new int[]{0b00000, 0b00000, 0b00000, 0b11111, 0b00000, 0b00000, 0b00000};
            case '+': return new int[]{0b00000, 0b00100, 0b00100, 0b11111, 0b00100, 0b00100, 0b00000};
            case '_': return new int[]{0b00000, 0b00000, 0b00000, 0b00000, 0b00000, 0b00000, 0b11111};
            case '(': return new int[]{0b00010, 0b00100, 0b01000, 0b01000, 0b01000, 0b00100, 0b00010};
            case ')': return new int[]{0b01000, 0b00100, 0b00010, 0b00010, 0b00010, 0b00100, 0b01000};
            case '|': return new int[]{0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00100};
            case '/': return new int[]{0b00001, 0b00010, 0b00010, 0b00100, 0b01000, 0b01000, 0b10000};
            case '[': return new int[]{0b01110, 0b01000, 0b01000, 0b01000, 0b01000, 0b01000, 0b01110};
            case ']': return new int[]{0b01110, 0b00010, 0b00010, 0b00010, 0b00010, 0b00010, 0b01110};
            case '!': return new int[]{0b00100, 0b00100, 0b00100, 0b00100, 0b00100, 0b00000, 0b00100};
            case '#': return new int[]{0b01010, 0b11111, 0b01010, 0b01010, 0b11111, 0b01010, 0b00000};
            case '=': return new int[]{0b00000, 0b00000, 0b11111, 0b00000, 0b11111, 0b00000, 0b00000};
            case '&': return new int[]{0b01100, 0b10010, 0b10100, 0b01000, 0b10101, 0b10010, 0b01101};
            default:  return BLANK;
        }
    }
}
