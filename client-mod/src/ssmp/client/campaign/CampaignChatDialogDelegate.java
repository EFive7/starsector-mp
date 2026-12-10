package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CustomDialogDelegate;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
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
import java.util.List;
import java.util.Map;

final class CampaignChatDialogDelegate implements CustomDialogDelegate, CustomUIPanelPlugin {
    interface DoneCallback {
        void onDone();
    }

    private static final String[] QUICK_PHRASES = new String[] {
        "集合备战！",
        "我方遇敌，请求支援！",
        "正在补给改装，稍等",
        "可以推进 / 开战",
        "准备联机接取悬赏",
        "收到，马上到！"
    };

    private static final String BTN_QUICK_PREFIX = "SSMP_CHAT_Q_";

    private final CampaignShadowManager manager;
    private final float panelWidth;
    private final float panelHeight;
    private final DoneCallback callback;
    private TextFieldAPI msgField;
    private LabelAPI feedbackLabel;

    CampaignChatDialogDelegate(CampaignShadowManager manager, float panelWidth, float panelHeight, DoneCallback callback) {
        this.manager = manager;
        this.panelWidth = panelWidth;
        this.panelHeight = panelHeight;
        this.callback = callback;
    }

    @Override
    public void createCustomDialog(CustomPanelAPI panel, CustomDialogCallback dialogCallback) {
        TooltipMakerAPI el = panel.createUIElement(panelWidth - 16f, panelHeight - 16f, true);
        el.addSectionHeading("SS-MP 全服聊天 · 战报记录与快捷战术短语", Alignment.MID, 4f);

        List<CampaignShadowManager.ChatEntry> entries = manager.getChatHistory();
        if (entries.isEmpty()) {
            el.addPara("暂无联机聊天或全服战报记录。", Color.GRAY, 8f);
        } else {
            int start = Math.max(0, entries.size() - 10);
            for (int i = start; i < entries.size(); i++) {
                CampaignShadowManager.ChatEntry e = entries.get(i);
                Color c = e.kind == 1 ? Color.GREEN : (e.kind == 2 ? Color.CYAN : new Color(220, 240, 255));
                String prefix = "[" + e.timeLabel + "] ";
                if (e.kind == 1 || e.kind == 2) {
                    el.addPara(prefix + e.text, c, 3f);
                } else {
                    el.addPara(prefix + e.sender + "：" + e.text, c, 3f);
                }
            }
        }

        float fullW = Math.max(380f, panelWidth - 48f);
        el.addPara("输入消息（支持完整中文输入法，最多 80 字，点击右下角「发送消息」发出）：", 10f);
        msgField = el.addTextField(fullW, 30f, Fonts.DEFAULT_SMALL, 4f);
        msgField.setMaxChars(80);
        msgField.setHandleCtrlV(true);
        if (manager.isFriendSameSaveActive() && manager.getSameSaveController().isDedicatedServerMode()) {
            el.addPara("v0.3 专用服指令：/bounty 悬赏 | /who 在线 | /battles 战局 | /pay 转账 | /respawn 求生", Color.GRAY, 4f);
        }

        el.addPara("一键发送快捷战术短语（点击即刻全服广播）：", 10f);
        float btnW = (fullW - 16f) / 3f;
        for (int row = 0; row < 2; row++) {
            ButtonAPI prev = null;
            for (int col = 0; col < 3; col++) {
                int idx = row * 3 + col;
                ButtonAPI b = el.addButton(QUICK_PHRASES[idx], BTN_QUICK_PREFIX + idx, btnW, 26f, col == 0 ? 6f : 0f);
                if (prev != null) {
                    b.getPosition().rightOfTop(prev, 8f);
                }
                prev = b;
            }
        }

        feedbackLabel = el.addPara("", Color.CYAN, 8f);
        panel.addUIElement(el).inTL(8f, 8f);
    }

    @Override
    public boolean hasCancelButton() {
        return true;
    }

    @Override
    public String getConfirmText() {
        return "发送消息";
    }

    @Override
    public String getCancelText() {
        return "关闭";
    }

    @Override
    public void customDialogConfirm() {
        String text = msgField != null ? msgField.getText().trim() : "";
        if (!text.isEmpty()) {
            manager.sendChatMessage(text);
        }
        if (callback != null) callback.onDone();
    }

    @Override
    public void customDialogCancel() {
        if (callback != null) callback.onDone();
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
        if (buttonData == null) return;
        String key = String.valueOf(buttonData);
        if (key.startsWith(BTN_QUICK_PREFIX)) {
            int idx = parseIntSafe(key.substring(BTN_QUICK_PREFIX.length()), -1);
            if (idx >= 0 && idx < QUICK_PHRASES.length) {
                String phrase = QUICK_PHRASES[idx];
                boolean ok = manager.sendChatMessage(phrase);
                if (feedbackLabel != null) {
                    feedbackLabel.setText(ok ? ("已发送快捷短语：" + phrase) : "当前未连入服务器，发送失败");
                    feedbackLabel.setColor(ok ? Color.GREEN : Color.ORANGE);
                }
            }
        }
    }

    private static int parseIntSafe(String raw, int fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static InteractionDialogPlugin createQuickDialogPlugin(CampaignShadowManager manager) {
        return new QuickChatInteractionPlugin(manager);
    }

    private static final class QuickChatInteractionPlugin implements InteractionDialogPlugin {
        private static final String OPT_INPUT = "CHAT_INPUT";
        private static final String OPT_CLOSE = "CHAT_CLOSE";
        private static final String OPT_Q_PREFIX = "CHAT_QUICK_";

        private final CampaignShadowManager manager;
        private InteractionDialogAPI dialog;
        private int observedChatVer = -1;

        QuickChatInteractionPlugin(CampaignShadowManager manager) {
            this.manager = manager;
        }

        @Override
        public void init(InteractionDialogAPI dialog) {
            this.dialog = dialog;
            refresh();
        }

        private void refresh() {
            if (dialog == null) return;
            observedChatVer = manager.getChatVersion();
            TextPanelAPI text = dialog.getTextPanel();
            OptionPanelAPI opts = dialog.getOptionPanel();
            text.clear();
            opts.clearOptions();

            text.addPara("SS-MP 全服通讯 · 战报与指令频道 [F6]", Color.CYAN);
            if (manager.isFriendSameSaveActive()) {
                text.addPara("常用斜杠指令：/help  /bounty  /who  /battles  /pay <昵称> <金额>  /respawn", Color.GRAY);
            }
            List<CampaignShadowManager.ChatEntry> history = manager.getChatHistory();
            if (history.isEmpty()) {
                text.addPara("暂无联机聊天或全服战报记录。", Color.GRAY);
            } else {
                int start = Math.max(0, history.size() - 14);
                for (int i = start; i < history.size(); i++) {
                    CampaignShadowManager.ChatEntry e = history.get(i);
                    Color c = e.kind == 1 ? Color.GREEN : (e.kind == 2 ? Color.CYAN : Color.WHITE);
                    String line = "[" + e.timeLabel + "] " + ((e.kind == 1 || e.kind == 2) ? e.text : (e.sender + "：" + e.text));
                    text.addPara(line, c);
                }
            }

            opts.addOption("输入自定义中文聊天内容...", OPT_INPUT);
            for (int i = 0; i < QUICK_PHRASES.length; i++) {
                opts.addOption("快捷发送：" + QUICK_PHRASES[i], OPT_Q_PREFIX + i);
            }
            opts.addOption("关闭", OPT_CLOSE);
        }

        @Override
        public void optionSelected(String optionText, Object optionData) {
            if (optionData == null) return;
            String cmd = String.valueOf(optionData);
            if (OPT_CLOSE.equals(cmd)) {
                dialog.dismiss();
                return;
            }
            if (OPT_INPUT.equals(cmd)) {
                float w = 620f;
                float h = 500f;
                dialog.showCustomDialog(w, h, new CampaignChatDialogDelegate(manager, w, h, this::refresh));
                return;
            }
            if (cmd.startsWith(OPT_Q_PREFIX)) {
                int idx = parseIntSafe(cmd.substring(OPT_Q_PREFIX.length()), -1);
                if (idx >= 0 && idx < QUICK_PHRASES.length) {
                    manager.sendChatMessage(QUICK_PHRASES[idx]);
                }
                refresh();
            }
        }

        @Override
        public void optionMousedOver(String optionText, Object optionData) {}

        @Override
        public void advance(float amount) {
            if (dialog != null && manager != null && manager.getChatVersion() != observedChatVer) {
                refresh();
            }
        }

        @Override
        public void backFromEngagement(EngagementResultAPI result) {}

        @Override
        public Object getContext() {
            return null;
        }

        @Override
        public Map<String, MemoryAPI> getMemoryMap() {
            return null;
        }
    }
}