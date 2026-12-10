package ssmp.client.campaign;

import com.fs.starfarer.api.PluginPick;
import com.fs.starfarer.api.campaign.BaseCampaignPlugin;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.BattleAutoresolverPlugin;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import java.util.List;

final class TaskForceCampaignPlugin extends BaseCampaignPlugin {
    static final String PLUGIN_ID = "ssmp_taskforce_campaign_plugin";

    @Override
    public String getId() {
        return PLUGIN_ID;
    }

    @Override
    public boolean isTransient() {
        return true;
    }

    @Override
    public PluginPick<InteractionDialogPlugin> pickInteractionDialogPlugin(SectorEntityToken interactionTarget) {
        if (interactionTarget instanceof CampaignFleetAPI
                && interactionTarget.hasTag(FriendSameSaveController.TAG_SAME_SAVE_REPLICA)) {
            return new PluginPick<>(
                    new SameSaveFleetDialogPlugin((CampaignFleetAPI) interactionTarget),
                    PickPriority.HIGHEST
            );
        }
        return null;
    }

    @Override
    public PluginPick<BattleAutoresolverPlugin> pickBattleAutoresolverPlugin(BattleAPI battle) {
        if (battle == null) return null;
        CampaignFleetAPI tf = findTaskForceInSide(battle.getSideOne());
        if (tf == null) {
            tf = findTaskForceInSide(battle.getSideTwo());
        }
        if (tf == null) return null;

        CampaignFleetAPI enemy = null;
        List<CampaignFleetAPI> other = battle.getOtherSideFor(tf);
        if (other != null) {
            for (CampaignFleetAPI f : other) {
                if (f != null && f.isAlive() && !f.hasTag(FriendSameSaveController.TAG_TASK_FORCE)) {
                    enemy = f;
                    break;
                }
            }
        }
        return new PluginPick<>(new InterceptResolver(battle, tf, enemy), PickPriority.HIGHEST);
    }

    private static CampaignFleetAPI findTaskForceInSide(List<CampaignFleetAPI> side) {
        if (side == null) return null;
        for (CampaignFleetAPI f : side) {
            if (f != null && (f.hasTag(FriendSameSaveController.TAG_TASK_FORCE)
                    || f.hasTag(FriendSameSaveController.TAG_SAME_SAVE_REPLICA))) {
                return f;
            }
        }
        return null;
    }

    private static final class InterceptResolver implements BattleAutoresolverPlugin {
        private final BattleAPI battle;
        private final CampaignFleetAPI taskForce;
        private final CampaignFleetAPI enemy;
        private final FleetEncounterContext ctx = new FleetEncounterContext();

        InterceptResolver(BattleAPI battle, CampaignFleetAPI taskForce, CampaignFleetAPI enemy) {
            this.battle = battle;
            this.taskForce = taskForce;
            this.enemy = enemy;
        }

        @Override
        public void resolve() {
            try {
                battle.finish(BattleAPI.BattleSide.NO_JOIN, false);
            } catch (Throwable ignored) {
            }
            try {
                if (taskForce != null && taskForce.getBattle() == battle) {
                    battle.leave(taskForce, false);
                }
            } catch (Throwable ignored) {
            }
            CampaignShadowManager.onTaskForceInterceptedByEnemy(taskForce, enemy);
        }

        @Override
        public FleetEncounterContextPlugin getContext() {
            return ctx;
        }
    }
}
