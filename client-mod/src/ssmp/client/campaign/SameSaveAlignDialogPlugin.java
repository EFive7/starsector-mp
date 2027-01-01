package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.awt.Color;
import java.util.Map;
import ssmp.client.MpClientConfig;

final class SameSaveAlignDialogPlugin implements InteractionDialogPlugin {
    private static final String OPT_QUICK_ALIGN = "ALIGN_QUICK";
    private static final String OPT_CMD_LOAD = "ALIGN_CMD_LOAD";
    private static final String OPT_ENABLE_AUTO = "ALIGN_ENABLE_AUTO";
    private static final String OPT_LATER = "ALIGN_LATER";

    private final CampaignShadowManager manager;
    private final int saveKb;
    private final String hostName;
    private final String seedString;
    private final String driftReason;
    private final boolean canQuickLoad;
    private InteractionDialogAPI dialog;

    SameSaveAlignDialogPlugin(
            CampaignShadowManager manager,
            int saveKb,
            String hostName,
            String seedString,
            String driftReason,
            boolean canQuickLoad) {
        this.manager = manager;
        this.saveKb = saveKb;
        this.hostName = hostName != null && !hostName.isEmpty() ? hostName : "专用服务端";
        this.seedString = seedString != null ? seedString : "";
        this.driftReason = driftReason != null ? driftReason : "";
        this.canQuickLoad = canQuickLoad;
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        TextPanelAPI text = dialog.getTextPanel();
        OptionPanelAPI opts = dialog.getOptionPanel();
        text.clear();
        opts.clearOptions();

        text.addPara("SS-MP v0.3 共享存档热对齐引导", Color.CYAN);
        text.addPara("服务端（" + hostName + "）刚刚发布了最新共享存档（" + Math.max(1, saveKb) + " KB），本机后台守护已全自动下载到位！", Color.GREEN);
        if (!driftReason.isEmpty()) {
            text.addPara("检测到世界差异项：" + driftReason + "。日常物价与外交会自动实时同步，当殖民/结构变动时推荐热对齐一次。", Color.ORANGE);
        } else {
            text.addPara("说明：市场库存物价与派系外交日常已实时自动同步；若想将新建殖民地/星域进度同步到服务端最新保存点，可立即热对齐。", Color.GRAY);
        }
        text.addPara("提示：读档完成后本机将全自动无缝重连服务端，无需任何额外操作。", Color.CYAN);

        if (canQuickLoad) {
            opts.addOption("立即热对齐（快速读档，一步到位）", OPT_QUICK_ALIGN);
        }
        opts.addOption("打开读档列表手动选择 [SSMP联机] 存档", OPT_CMD_LOAD);
        opts.addOption("开启全自动热对齐并立即同步（以后后台下完空闲自动读档）", OPT_ENABLE_AUTO);
        opts.addOption("稍后我自己按 F9 / F7 同步", OPT_LATER);
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == null) return;
        String cmd = String.valueOf(optionData);
        SectorAPI sector = Global.getSector();
        CampaignUIAPI ui = sector != null ? sector.getCampaignUI() : null;

        if (OPT_LATER.equals(cmd)) {
            dialog.dismiss();
            if (ui != null) {
                ui.addMessage("[SS-MP] 已暂缓热对齐；随时可按 F7 选择一键热对齐或按 F9 快速读档。", Color.CYAN);
            }
            return;
        }
        if (OPT_ENABLE_AUTO.equals(cmd)) {
            MpClientConfig.saveAutoHotAlign(true);
        }
        manager.prepareBeforeHotAlignLoad(sector);
        SameSaveAutoSyncBridge.armAutoJoinAfterLoad(seedString);
        dialog.dismiss();
        if (ui != null) {
            if ((OPT_QUICK_ALIGN.equals(cmd) || OPT_ENABLE_AUTO.equals(cmd)) && canQuickLoad && manager.canSafeQuickLoadCoopSlot(sector)) {
                ui.quickLoad();
            } else {
                ui.cmdLoad();
            }
        }
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {}

    @Override
    public void advance(float amount) {}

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