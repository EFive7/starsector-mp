package ssmp.client;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.List;
import ssmp.client.campaign.CampaignShadowManager;

public final class MpCampaignBridgePlugin extends BaseEveryFrameCombatPlugin {
    private CombatEngineAPI engine;
    private boolean eligible = false;
    private boolean shadowClientActive = false;
    private boolean titleMode = false;
    private TitleConfigOverlay titleOverlay;
    private MpCombatClientPlugin delegatedPlugin;

    @Override
    public void init(CombatEngineAPI engine) {
        this.engine = engine;
        this.eligible = engine != null && engine.isInCampaign() && !engine.isInCampaignSim();
        this.titleMode = !this.eligible && engine != null && !engine.isInCampaignSim()
                && Global.getCurrentState() == GameState.TITLE;
        this.titleOverlay = this.titleMode ? new TitleConfigOverlay() : null;
        this.shadowClientActive = false;
        this.delegatedPlugin = null;
        if (this.eligible && CampaignShadowManager.consumePendingShadowBattleClient()) {
            int targetEncId = CampaignShadowManager.consumePendingShadowBattleEncounterId();
            this.shadowClientActive = true;
            this.delegatedPlugin = new MpCombatClientPlugin();
            this.delegatedPlugin.attachShadowClient(engine, targetEncId);
        }
    }

    private boolean ensureTitleOverlayIfTitleState() {
        if (eligible || engine == null || engine.isInCampaign() || engine.isInCampaignSim()) return false;
        if (Global.getCurrentState() != GameState.TITLE) return false;
        if (!titleMode || titleOverlay == null) {
            titleMode = true;
            titleOverlay = new TitleConfigOverlay();
        }
        return true;
    }

    @Override
    public void processInputPreCoreControls(float amount, List<InputEventAPI> events) {
        if (ensureTitleOverlayIfTitleState()) {
            titleOverlay.processInput(amount, events);
            return;
        }
        if (shadowClientActive && delegatedPlugin != null) {
            delegatedPlugin.processInputPreCoreControls(amount, events);
        }
    }

    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        if (ensureTitleOverlayIfTitleState()) {
            titleOverlay.advance(amount);
            return;
        }
        if (!eligible || engine == null || !shadowClientActive || delegatedPlugin == null) return;
        delegatedPlugin.advance(amount, events);
        if (delegatedPlugin.isShadowClientFinished()) {
            shadowClientActive = false;
            delegatedPlugin = null;
        }
    }

    @Override
    public void renderInUICoords(ViewportAPI viewport) {
        if (ensureTitleOverlayIfTitleState()) {
            titleOverlay.render();
            return;
        }
        if (engine == null || engine.isCombatOver()) return;
        if (shadowClientActive && delegatedPlugin != null) {
            delegatedPlugin.renderInUICoords(viewport);
        }
    }
}
