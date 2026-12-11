package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import java.awt.Color;
import java.util.Map;
import ssmp.protocol.ShadowCampaignState;

final class SameSaveFleetDialogPlugin implements InteractionDialogPlugin {
    private static final String OPT_ENGAGE = "OPT_ENGAGE";
    private static final String OPT_FORCE_ATTACK_ASK = "OPT_FORCE_ATTACK_ASK";
    private static final String OPT_FORCE_ATTACK_CONFIRM = "OPT_FORCE_ATTACK_CONFIRM";
    private static final String OPT_FORCE_ATTACK_BACK = "OPT_FORCE_ATTACK_BACK";
    private static final String OPT_FOLLOW = "OPT_FOLLOW";
    private static final String OPT_CLOSE = "OPT_CLOSE";

    private final CampaignFleetAPI targetFleet;
    private final String hostFleetId;
    private final int role;
    private final boolean hostile;
    private boolean confirmingForceAttack = false;
    private InteractionDialogAPI dialog;

    SameSaveFleetDialogPlugin(CampaignFleetAPI targetFleet) {
        this.targetFleet = targetFleet;
        MemoryAPI mem = targetFleet.getMemoryWithoutUpdate();
        String hid = mem.getString(FriendSameSaveController.MEM_REPLICA_HOST_ID);
        this.hostFleetId = hid != null ? hid : "";
        int r = ShadowCampaignState.ROLE_NPC;
        if (mem.contains(FriendSameSaveController.MEM_REPLICA_ROLE)) {
            r = mem.getInt(FriendSameSaveController.MEM_REPLICA_ROLE);
        }
        this.role = r;
        this.hostile = mem.getBoolean(FriendSameSaveController.MEM_REPLICA_HOSTILE);
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        SectorAPI sector = Global.getSector();
        if (sector != null && sector.getPlayerFleet() != null && dialog.getVisualPanel() != null) {
            dialog.getVisualPanel().showFleetInfo(null, sector.getPlayerFleet(), null, targetFleet);
        }
        renderMenu();
    }

    private void renderMenu() {
        if (dialog == null) return;
        TextPanelAPI text = dialog.getTextPanel();
        OptionPanelAPI opts = dialog.getOptionPanel();
        text.clear();
        opts.clearOptions();

        String fname = targetFleet.getName() != null ? targetFleet.getName() : "舰队";
        String factionName = (targetFleet.getFaction() != null && targetFleet.getFaction().getDisplayName() != null)
                ? targetFleet.getFaction().getDisplayName() : "";
        text.addPara("SS-MP v0.3 联机舰队遭遇", Color.CYAN);
        if (role == ShadowCampaignState.ROLE_ALLY_TF) {
            text.addPara("这是联机队友的特遣队：" + fname, Color.CYAN);
            text.addPara("你可以设定自动航线跟随队友伴飞，或在队友发起拦截后按 F7 协同参战。", Color.LIGHT_GRAY);
            opts.addOption("自动设定航线跟随该队友", OPT_FOLLOW);
        } else if (hostile) {
            text.addPara("发现敌对舰队：" + fname, Color.ORANGE);
            text.addPara("发起拦截后，将由服务端权威启动多人实时独立战场（战利品、星币与悬赏均按归属自动结算）。", Color.LIGHT_GRAY);
            opts.addOption("发起多人实时拦截战斗", OPT_ENGAGE);
        } else if (!CampaignShadowManager.isServerAllowAttackNeutral()) {
            text.addPara("遇到友方/中立舰队：" + fname + "（位置与状态由专用服务端实时同步）。", Color.LIGHT_GRAY);
            text.addPara("（服务端当前已关闭主动攻击友好/中立舰队）", Color.GRAY);
        } else if (confirmingForceAttack) {
            String factionTag = factionName.isEmpty() ? "" : ("（所属势力：" + factionName + "）");
            text.addPara("警告：强行攻击 " + fname + factionTag + " 属于主动宣战行为！", Color.RED);
            text.addPara("开火后将由服务端立即下调全服玩家与该势力的外交关系并转为敌对，且可能招致该势力巡逻队追击。", Color.ORANGE);
            opts.addOption("确认宣战并立即发起拦截战斗", OPT_FORCE_ATTACK_CONFIRM);
            opts.addOption("取消并返回", OPT_FORCE_ATTACK_BACK);
            return;
        } else {
            text.addPara("遇到友方/中立舰队：" + fname + "（位置与状态由专用服务端实时同步）。", Color.LIGHT_GRAY);
            opts.addOption("【警告】强行攻击该友好/中立舰队（将转为敌对）", OPT_FORCE_ATTACK_ASK);
        }
        opts.addOption("脱离接触 / 关闭", OPT_CLOSE);
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == null || dialog == null) return;
        String cmd = String.valueOf(optionData);
        if (OPT_ENGAGE.equals(cmd)) {
            dialog.dismiss();
            CampaignShadowManager.engageSameSaveReplica(hostFleetId, false);
            return;
        }
        if (OPT_FORCE_ATTACK_ASK.equals(cmd)) {
            confirmingForceAttack = true;
            renderMenu();
            return;
        }
        if (OPT_FORCE_ATTACK_BACK.equals(cmd)) {
            confirmingForceAttack = false;
            renderMenu();
            return;
        }
        if (OPT_FORCE_ATTACK_CONFIRM.equals(cmd)) {
            dialog.dismiss();
            CampaignShadowManager.engageSameSaveReplica(hostFleetId, true);
            return;
        }
        if (OPT_FOLLOW.equals(cmd)) {
            SectorAPI sector = Global.getSector();
            if (sector != null && sector.getCampaignUI() != null && targetFleet != null) {
                sector.getCampaignUI().layInCourseForNextStep(targetFleet);
            }
            dialog.dismiss();
            return;
        }
        if (OPT_CLOSE.equals(cmd)) {
            dialog.dismiss();
        }
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {}

    @Override
    public void advance(float amount) {}

    @Override
    public Object getContext() {
        return null;
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return null;
    }

    @Override
    public void backFromEngagement(EngagementResultAPI result) {}
}
