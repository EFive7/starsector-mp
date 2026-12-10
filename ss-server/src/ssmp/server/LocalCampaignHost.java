package ssmp.server;

import ssmp.protocol.SameSaveState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;

public interface LocalCampaignHost {
    boolean isActive();

    void onSubscriberJoin(int playerId, String playerName);

    void onSubscriberLeave(int playerId);

    void onShadowCmd(int playerId, String playerName, ShadowCampaignState.ShadowCmd cmd);

    void onCoopPose(int playerId, String playerName, SameSaveState.CoopPoseData pose);

    void onCoopRoster(int playerId, String playerName, SameSaveState.CoopRosterData roster);

    void onMarketTx(int playerId, String playerName, ShadowMarketState.MarketTx tx);

    void onBattleResult(ShadowCampaignState.BattleResultData result);

    int resolveBattleWorkerPort(int requestedEncounterId, String cleanPlayerName);

    default void onBattleParticipantProxy(int encounterId, String cleanPlayerName) {}
}
