package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import java.awt.Color;
import java.util.List;
import java.util.Map;

final class ShadowBattleLauncherDialogPlugin implements InteractionDialogPlugin {
    static final String TAG_DUMMY_BATTLE = "ssmp_dummy_battle";
    private static final String OPT_ENTER = "ENTER_MP_BATTLE";
    private static final String OPT_LATER = "STAY_IN_CAMPAIGN";
    private static final String OPT_ABORT = "ABORT_DETACHED";

    private final CampaignShadowManager manager;
    private final String title;
    private final String detail;
    private final int encounterId;
    private final boolean canAbortDetached;
    private InteractionDialogAPI dialog;
    private CampaignFleetAPI tempDummyA;
    private CampaignFleetAPI tempDummyB;
    private boolean battleLaunched = false;
    private boolean dismissed = false;

    ShadowBattleLauncherDialogPlugin(CampaignShadowManager manager, String title, String detail,
                                     int encounterId, boolean canAbortDetached) {
        this.manager = manager;
        this.title = title != null && !title.isEmpty() ? title : "联机战役战斗";
        this.detail = detail != null ? detail : "";
        this.encounterId = encounterId;
        this.canAbortDetached = canAbortDetached;
    }

    @Override
    public void init(InteractionDialogAPI dialog) {
        this.dialog = dialog;
        TextPanelAPI text = dialog.getTextPanel();
        OptionPanelAPI opts = dialog.getOptionPanel();
        text.clear();
        opts.clearOptions();

        text.addPara("SS-MP 联机战局接入", Color.CYAN);
        text.addPara(title, Color.ORANGE);
        if (!detail.isEmpty()) {
            text.addPara(detail, Color.LIGHT_GRAY);
        }
        opts.addOption("立即切入联机战场", OPT_ENTER);
        opts.addOption("暂不切入（留在大地图）", OPT_LATER);
        if (canAbortDetached) {
            opts.addOption("取消此次拦截交战（解冻舰队）", OPT_ABORT);
        }
    }

    @Override
    public void optionSelected(String optionText, Object optionData) {
        if (optionData == null || dialog == null) return;
        String cmd = String.valueOf(optionData);
        if (OPT_LATER.equals(cmd)) {
            dismissed = true;
            dialog.dismiss();
            return;
        }
        if (OPT_ABORT.equals(cmd)) {
            dismissed = true;
            manager.sendAbortDetachedBattle(encounterId);
            dialog.dismiss();
            return;
        }
        if (OPT_ENTER.equals(cmd)) {
            launchBattle();
        }
    }

    private void launchBattle() {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null) return;
        LocationAPI loc = sector.getCurrentLocation();
        if (loc == null) loc = sector.getPlayerFleet().getContainingLocation();
        if (loc == null) return;

        CampaignFleetAPI dummyA = Global.getFactory().createEmptyFleet(Factions.PLAYER, "联机参战编队", true);
        CampaignFleetAPI dummyB = Global.getFactory().createEmptyFleet(Factions.PIRATES, "联机敌对编队", true);
        addPlaceholderShip(dummyA);
        addPlaceholderShip(dummyB);
        configureTempDummy(dummyA);
        configureTempDummy(dummyB);

        float px = sector.getPlayerFleet().getLocation().x;
        float py = sector.getPlayerFleet().getLocation().y;
        loc.addEntity(dummyA);
        dummyA.setLocation(px, py);
        loc.addEntity(dummyB);
        dummyB.setLocation(px + 60f, py);
        tempDummyA = dummyA;
        tempDummyB = dummyB;

        BattleCreationContext ctx = new BattleCreationContext(dummyA, FleetGoal.ATTACK, dummyB, FleetGoal.ATTACK);
        ctx.objectivesAllowed = false;
        ctx.aiRetreatAllowed = false;

        manager.prepareForShadowBattleClient(encounterId);
        battleLaunched = true;
        try {
            dialog.startBattle(ctx);
        } catch (Throwable ex) {
            battleLaunched = false;
            cleanupTempFleets();
            manager.cancelPendingShadowBattleClient();
            if (ex instanceof RuntimeException) {
                throw (RuntimeException) ex;
            }
            throw new RuntimeException(ex);
        }
    }

    private static void configureTempDummy(CampaignFleetAPI fleet) {
        fleet.addTag(TAG_DUMMY_BATTLE);
        fleet.setHidden(true);
        fleet.setDoNotAdvanceAI(true);
        fleet.setNoAutoDespawn(true);
        fleet.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        fleet.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
    }

    private void cleanupTempFleets() {
        if (tempDummyA != null) {
            if (tempDummyA.getContainingLocation() != null) {
                tempDummyA.getContainingLocation().removeEntity(tempDummyA);
            }
            tempDummyA = null;
        }
        if (tempDummyB != null) {
            if (tempDummyB.getContainingLocation() != null) {
                tempDummyB.getContainingLocation().removeEntity(tempDummyB);
            }
            tempDummyB = null;
        }
    }

    private static void addPlaceholderShip(CampaignFleetAPI fleet) {
        FleetDataAPI fd = fleet.getFleetData();
        List<String> variants = Global.getSettings().getHullIdToVariantListMap().getList("kite_original");
        FleetMemberAPI m = (variants != null && !variants.isEmpty())
                ? Global.getSettings().createFleetMember(FleetMemberType.SHIP, variants.get(0))
                : Global.getSettings().createFleetMember(FleetMemberType.SHIP,
                        Global.getSettings().createEmptyVariant("kite_original_Hull", Global.getSettings().getHullSpec("kite_original")));
        if (m != null) {
            fd.addFleetMember(m);
            fd.ensureHasFlagship();
        }
    }

    @Override
    public void backFromEngagement(EngagementResultAPI result) {
        dismissed = true;
        cleanupTempFleets();
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    @Override
    public void optionMousedOver(String optionText, Object optionData) {}

    @Override
    public void advance(float amount) {
        if (dismissed || battleLaunched || dialog == null || manager == null) return;
        if (manager.isFriendSameSaveActive() && !manager.getSameSaveController().hasActiveInvite(encounterId)) {
            dismissed = true;
            cleanupTempFleets();
            SectorAPI sector = Global.getSector();
            if (sector != null && sector.getCampaignUI() != null) {
                sector.getCampaignUI().addMessage("[SS-MP] 目标战局 #" + encounterId + " 已结束或取消。", Color.ORANGE);
            }
            dialog.dismiss();
        }
    }

    @Override
    public Object getContext() {
        return null;
    }

    @Override
    public Map<String, MemoryAPI> getMemoryMap() {
        return null;
    }
}
