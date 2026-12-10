package ssmp.client;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;
import ssmp.client.campaign.CampaignShadowManager;

public final class MpClientModPlugin extends BaseModPlugin {
    @Override
    public void onApplicationLoad() throws Exception {
        Global.getLogger(MpClientModPlugin.class).info("Starsector Multiplayer Client (ss_mp_client) loaded.");
    }

    @Override
    public void onGameLoad(boolean newGame) {
        CampaignShadowManager.attachToSector();
    }

    @Override
    public void beforeGameSave() {
        CampaignShadowManager.onBeforeGameSave();
    }
}
