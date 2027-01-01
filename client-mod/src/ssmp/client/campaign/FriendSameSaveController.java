package ssmp.client.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ColonyInteractionListener;
import com.fs.starfarer.api.campaign.listeners.CurrentLocationChangedListener;
import com.fs.starfarer.api.campaign.listeners.FleetSpawnListener;
import com.fs.starfarer.api.campaign.listeners.RefitScreenListener;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateIntel;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.util.Misc;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.json.JSONArray;
import org.json.JSONObject;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.client.MpCombatClientPlugin;
import ssmp.combat.MemberCodec;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.EconSyncState;
import ssmp.protocol.FactionRelState;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;

final class FriendSameSaveController implements FleetSpawnListener, CurrentLocationChangedListener, ColonyInteractionListener, RefitScreenListener {
    static final String TAG_TASK_FORCE = "ssmp_taskforce";
    static final String TAG_SAME_SAVE_REPLICA = "ssmp_same_save_replica";
    static final String MEM_REPLICA_HOST_ID = "$ssmp_replica_id";
    static final String MEM_REPLICA_ROLE = "$ssmp_replica_role";
    static final String MEM_REPLICA_HOSTILE = "$ssmp_replica_hostile";
    static final String COMMON_META_FILE = "ssmp_same_save_meta.json";
    private static final String HOT_ALIGN_CARGO_FILE = "ssmp_hotalign_cargo.json";

    private static final Set<String> FROZEN_SCRIPT_NAMES = Set.of(
            "DisposablePirateFleetManager",
            "DisposableLuddicPathFleetManager",
            "DisposableHostileActivityFleetManager",
            "DisposableThreatFleetManager",
            "MercFleetManagerV2",
            "RouteManager",
            "PirateBaseManager",
            "PlayerRelatedPirateBaseManager",
            "LuddicPathBaseManager",
            "HostileActivityManager",
            "PunitiveExpeditionManager",
            "EncounterManager",
            "HasslePlayerScript",
            "SmugglingScanScript",
            "WarSimScript",
            "FactionHostilityManager",
            "SensorGhostManager",
            "SystemBountyManager",
            "PersonBountyManager",
            "CommerceBountyManager",
            "DecivTracker"
    );

    private static final class PoseTarget {
        float x;
        float y;
        float vx;
        float vy;
        float facing;
        float predictedX;
        float predictedY;
        float extrapTime;
        boolean snapped;
    }

    private boolean active = false;
    private boolean hasTaskForce = false;
    private boolean initializedRoster = false;
    private int lastRosterVersion = -1;
    private int syncedLocationSeq = -1;
    private String syncedLocationId = "";
    private String currentLocationName = "";
    private ShadowCampaignState.ShadowTickData lastTick;
    private float lastSyncedCredits = Float.NaN;
    private MpClientNetwork activeNet;
    private boolean marketOpen = false;
    private float creditsBeforeMarket = Float.NaN;
    private long suppressCreditOverwriteUntilNs = 0L;
    private int localRosterPushVersion = 0;
    private String lastSyncedFleetSig = "";
    private long lastFleetSigCheckNs = 0L;
    private long lastPoseSentNs = 0L;
    private long lastSweepNs = 0L;
    private boolean pendingLocationSweep = false;
    private ShadowCampaignState.ShadowSystemData lastOrbitSystemData;
    private boolean pendingOrbitApply = false;
    private boolean wasLocalUiBlocking = false;
    private long suppressRosterApplyUntilNs = 0L;
    private long suppressRosterPushUntilNs = 0L;

    static final class BattleInviteEntry {
        int encounterId;
        String title = "";
        byte mode;
    }

    static final class BountyEntry {
        int bountyId;
        String targetName = "";
        String locationName = "";
        String locationId = "";
        boolean hyperspace;
        float x;
        float y;
        int shipCount;
        int acceptedCount;
        int rewardCredits;
        boolean acceptedByMe;
    }

    private String pendingInviteTitle = "";
    private int pendingInviteEncounterId = 0;
    private byte pendingInviteMode = 0;
    private final Map<Integer, BattleInviteEntry> activeInvites = new LinkedHashMap<>();
    private final Map<Integer, BountyEntry> serverBounties = new LinkedHashMap<>();
    private int bountyVersion = 0;
    private final Set<String> localKnownGates = new LinkedHashSet<>();
    private final Set<String> serverConfirmedGates = new LinkedHashSet<>();
    private final Map<String, SectorEntityToken> gateEntityCache = new HashMap<>();
    private boolean allGatesUnlockedApplied = false;
    private boolean knownGatesActive = false;
    private long lastGatePollNs = 0L;
    private int mainRoomInviteKeyId = 0;
    private String lastAutoPromptedBattleKey = "";
    private boolean sawActiveRoomForInvite = false;
    private boolean inviteMessageShown = false;
    private String hostWorldFp = "";
    private String localWorldFp = "";
    private long lastLocalFpNs = 0L;
    private long lastDriftHintNs = 0L;
    private boolean hasNewHostSaveReady = false;
    private int latestHostSaveId = 0;
    private int latestHostSaveKb = 0;
    private String latestHostSaveName = "";
    private int econSyncCount = 0;
    private int lastEconUpdatedMarkets = 0;
    private int relSyncCount = 0;
    private int lastRelUpdatedCount = 0;
    private boolean bgSaveDownloaded = false;
    private int pendingAlignPromptSaveId = 0;
    private int lastHandledAlignSaveId = 0;
    private String bgDownloadedSeed = "";
    private String bgDownloadedHostName = "";
    private float autoQuickLoadCountdown = 0f;
    private boolean autoQuickLoadHintShown = false;
    private int autoQuickLoadDelayedSaveId = 0;
    private SameSaveState.CoopRosterData pendingCoopRoster = null;
    private long activatedAtNs = 0L;
    private String lastWarnedHardDriftFp = "";
    private long hardDriftFirstSeenNs = 0L;
    private String hardDriftSeenFp = "";
    private boolean dedicatedServerMode = false;
    private boolean independentWalletMode = false;
    private boolean serverAllowAttackNeutral = true;

    private final ConcurrentLinkedQueue<CampaignFleetAPI> pendingDespawn = new ConcurrentLinkedQueue<>();
    private final Map<String, CampaignFleetAPI> replicaFleets = new HashMap<>();
    private final Map<String, PoseTarget> replicaPoses = new HashMap<>();
    private final Map<String, String> replicaHullSigs = new HashMap<>();
    private final Map<String, String> replicaDisplayNames = new HashMap<>();
    private final Map<String, Byte> replicaAbilityFlags = new HashMap<>();

    static String readCommonMetaSeed() {
        try {
            if (Global.getSettings() == null || !Global.getSettings().fileExistsInCommon(COMMON_META_FILE)) return "";
            String json = Global.getSettings().readTextFileFromCommon(COMMON_META_FILE);
            if (json == null || json.trim().isEmpty()) return "";
            return new JSONObject(json).optString("seedString", "");
        } catch (Throwable ignored) {
        }
        return "";
    }

    static void purgeStaleReplicaFleetsOnLoad(SectorAPI sector) {
        if (sector == null) return;
        for (LocationAPI loc : collectAllLocations(sector)) {
            for (CampaignFleetAPI f : new ArrayList<>(loc.getFleets())) {
                if (f != null && f.hasTag(TAG_SAME_SAVE_REPLICA)) {
                    loc.removeEntity(f);
                }
            }
        }
    }

    boolean isActive() {
        return active;
    }

    boolean hasTaskForce() {
        return hasTaskForce;
    }

    int getSyncedLocationSeq() {
        return syncedLocationSeq;
    }

    String getCurrentLocationName() {
        if (currentLocationName != null && !currentLocationName.isEmpty()) return currentLocationName;
        SectorAPI sector = Global.getSector();
        if (sector != null && sector.getCurrentLocation() != null) {
            return sector.getCurrentLocation().isHyperspace()
                    ? "超空间 (Hyperspace)"
                    : sector.getCurrentLocation().getName();
        }
        return "未知星域";
    }

    ShadowCampaignState.ShadowTickData getLastTick() {
        return lastTick;
    }

    boolean hasPendingBattleInvite() {
        return (pendingInviteTitle != null && !pendingInviteTitle.isEmpty()) || !activeInvites.isEmpty();
    }

    String getPendingInviteTitle() {
        return pendingInviteTitle;
    }

    int getPendingInviteEncounterId() {
        return pendingInviteEncounterId;
    }

    boolean isPendingInviteAbortable() {
        return pendingInviteMode == 1;
    }

    List<BattleInviteEntry> getActiveInvites() {
        return new ArrayList<>(activeInvites.values());
    }

    List<BountyEntry> getServerBounties() {
        return new ArrayList<>(serverBounties.values());
    }

    int getBountyVersion() {
        return bountyVersion;
    }

    boolean hasActiveInvite(int encounterId) {
        if (encounterId <= 0) return !activeInvites.isEmpty();
        return activeInvites.containsKey(encounterId);
    }

    int getAcceptedBountyCount() {
        int c = 0;
        for (BountyEntry b : serverBounties.values()) {
            if (b.acceptedByMe) c++;
        }
        return c;
    }

    void sendBountyAction(byte action, int bountyId) {
        if (!active || activeNet == null || !activeNet.isConnected()) return;
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_BOUNTY_ACTION;
        cmd.paramByte = action;
        cmd.locationSeq = bountyId;
        activeNet.sendShadowCmd(cmd);
    }

    private void syncPrimaryInviteFromMap() {
        BattleInviteEntry chosen = null;
        for (BattleInviteEntry entry : activeInvites.values()) {
            if (entry.mode == 1) {
                chosen = entry;
                break;
            }
            chosen = entry;
        }
        if (chosen != null) {
            pendingInviteEncounterId = chosen.encounterId;
            pendingInviteTitle = chosen.title;
            pendingInviteMode = chosen.mode;
        } else {
            pendingInviteEncounterId = 0;
            pendingInviteTitle = "";
            pendingInviteMode = 0;
        }
    }

    void clearPendingInvite() {
        activeInvites.clear();
        pendingInviteTitle = "";
        pendingInviteEncounterId = 0;
        pendingInviteMode = 0;
        mainRoomInviteKeyId = 0;
        sawActiveRoomForInvite = false;
        inviteMessageShown = false;
    }

    String getHostWorldFp() {
        return hostWorldFp;
    }

    String getOrComputeLocalWorldFp(SectorAPI sector) {
        long nowNs = System.nanoTime();
        if (localWorldFp.isEmpty() || nowNs - lastLocalFpNs >= 8_000_000_000L) {
            lastLocalFpNs = nowNs;
            if (sector != null) {
                localWorldFp = WorldFingerprint.compute(sector);
            }
        }
        return localWorldFp;
    }

    boolean hasNewHostSaveReady() {
        return hasNewHostSaveReady;
    }

    int getLatestHostSaveKb() {
        return latestHostSaveKb;
    }

    void clearNewHostSaveReady() {
        hasNewHostSaveReady = false;
        bgSaveDownloaded = false;
        pendingAlignPromptSaveId = 0;
    }

    int getEconSyncCount() {
        return econSyncCount;
    }

    int getLastEconUpdatedMarkets() {
        return lastEconUpdatedMarkets;
    }

    int getRelSyncCount() {
        return relSyncCount;
    }

    int getLastRelUpdatedCount() {
        return lastRelUpdatedCount;
    }

    boolean isBgSaveDownloaded() {
        return bgSaveDownloaded;
    }

    String getBgDownloadedSeed() {
        return bgDownloadedSeed;
    }

    String getLastHostWorldHardDrift(SectorAPI sector) {
        return WorldFingerprint.hardDriftLabel(hostWorldFp, getOrComputeLocalWorldFp(sector));
    }

    boolean isDedicatedServerMode() {
        return dedicatedServerMode;
    }

    boolean isIndependentWalletMode() {
        return independentWalletMode;
    }

    boolean isServerAllowAttackNeutral() {
        return serverAllowAttackNeutral;
    }

    void onBackgroundSaveDownloaded(int saveId, int kb, String hostName, String seed) {
        bgSaveDownloaded = true;
        hasNewHostSaveReady = true;
        if (kb > 0) latestHostSaveKb = kb;
        if (saveId > 0) latestHostSaveId = saveId;
        pendingAlignPromptSaveId = Math.max(1, latestHostSaveId);
        bgDownloadedHostName = (hostName != null && !hostName.isEmpty()) ? hostName : latestHostSaveName;
        bgDownloadedSeed = seed != null ? seed : "";
        autoQuickLoadCountdown = 3.0f;
        autoQuickLoadHintShown = false;
    }

    void suspendReplicasForSave(SectorAPI sector) {
        pendingDespawn.clear();
        clearReplicaFleets();
        if (sector != null) {
            purgeStaleReplicaFleetsOnLoad(sector);
        }
    }

    void onActivate(SectorAPI sector, MpClientNetwork net, String hostSeed) {
        onActivate(sector, net, hostSeed, (byte) 1);
    }

    void onActivate(SectorAPI sector, MpClientNetwork net, String hostSeed, byte hostMetaParam) {
        active = true;
        dedicatedServerMode = (hostMetaParam >= 2);
        independentWalletMode = (hostMetaParam == 3);
        hasTaskForce = false;
        initializedRoster = false;
        lastRosterVersion = -1;
        syncedLocationSeq = -1;
        syncedLocationId = "";
        currentLocationName = "";
        lastTick = null;
        lastSyncedCredits = Float.NaN;
        activeNet = net;
        marketOpen = false;
        creditsBeforeMarket = Float.NaN;
        suppressCreditOverwriteUntilNs = 0L;
        localRosterPushVersion = 0;
        lastSyncedFleetSig = "";
        lastFleetSigCheckNs = 0L;
        lastPoseSentNs = 0L;
        lastSweepNs = 0L;
        pendingLocationSweep = true;
        lastOrbitSystemData = null;
        pendingOrbitApply = false;
        wasLocalUiBlocking = false;
        suppressRosterApplyUntilNs = 0L;
        suppressRosterPushUntilNs = 0L;
        pendingDespawn.clear();
        clearReplicaFleets();
        clearPendingInvite();
        serverBounties.clear();
        bountyVersion++;
        localKnownGates.clear();
        serverConfirmedGates.clear();
        gateEntityCache.clear();
        allGatesUnlockedApplied = false;
        hostWorldFp = "";
        localWorldFp = "";
        lastLocalFpNs = 0L;
        lastDriftHintNs = 0L;
        hasNewHostSaveReady = false;
        latestHostSaveId = 0;
        latestHostSaveKb = 0;
        latestHostSaveName = "";
        econSyncCount = 0;
        lastEconUpdatedMarkets = 0;
        relSyncCount = 0;
        lastRelUpdatedCount = 0;
        bgSaveDownloaded = false;
        pendingAlignPromptSaveId = 0;
        lastHandledAlignSaveId = 0;
        bgDownloadedSeed = "";
        bgDownloadedHostName = "";
        autoQuickLoadCountdown = 0f;
        autoQuickLoadHintShown = false;
        autoQuickLoadDelayedSaveId = 0;
        pendingCoopRoster = null;
        activatedAtNs = System.nanoTime();
        lastWarnedHardDriftFp = "";
        hardDriftFirstSeenNs = 0L;
        hardDriftSeenFp = "";

        if (sector != null) {
            sector.getListenerManager().removeListener(this);
            sector.getListenerManager().addListener(this, true);
            freezeLocalWorld(sector);
            seedKnownLocalGates(sector);
            if (sector.getCampaignUI() != null) {
                String joinBanner = dedicatedServerMode
                        ? ("[SS-MP] 已连入 v0.3 专用无头服务端全星域模式（"
                        + (independentWalletMode ? "独立个人钱包" : "共享星币")
                        + " / 星门探索全服共享 / 战斗不冻结大地图）。")
                        : "[SS-MP] 已连入服务端全星域联机模式。";
                sector.getCampaignUI().addMessage(joinBanner, Color.GREEN);
            }
        }
        if (net != null && net.isConnected()) {
            ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
            cmd.cmdType = ShadowCampaignState.CMD_ENABLE_SAME_SAVE;
            cmd.paramByte = 1;
            cmd.targetEntityId = hostSeed != null ? hostSeed : "";
            net.sendShadowCmd(cmd);
        }
    }

    void onDeactivate(SectorAPI sector, MpClientNetwork net, boolean sendDisable) {
        if (!active) return;
        active = false;
        if (sendDisable && net != null && net.isConnected()) {
            ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
            cmd.cmdType = ShadowCampaignState.CMD_ENABLE_SAME_SAVE;
            cmd.paramByte = 0;
            net.sendShadowCmd(cmd);
        }
        if (sector != null) {
            sector.getListenerManager().removeListener(this);
        }
        pendingDespawn.clear();
        clearReplicaFleets();
        clearPendingInvite();
        serverBounties.clear();
        bountyVersion++;
        localKnownGates.clear();
        serverConfirmedGates.clear();
        gateEntityCache.clear();
        allGatesUnlockedApplied = false;
        knownGatesActive = false;
        lastGatePollNs = 0L;
        lastTick = null;
        activeNet = null;
        marketOpen = false;
        creditsBeforeMarket = Float.NaN;
        suppressCreditOverwriteUntilNs = 0L;
        suppressRosterApplyUntilNs = 0L;
        suppressRosterPushUntilNs = 0L;
        localRosterPushVersion = 0;
        lastSyncedFleetSig = "";
        lastFleetSigCheckNs = 0L;
        lastOrbitSystemData = null;
        pendingOrbitApply = false;
        wasLocalUiBlocking = false;
        hostWorldFp = "";
        localWorldFp = "";
        lastLocalFpNs = 0L;
        lastDriftHintNs = 0L;
        hasNewHostSaveReady = false;
        latestHostSaveId = 0;
        latestHostSaveKb = 0;
        latestHostSaveName = "";
        econSyncCount = 0;
        lastEconUpdatedMarkets = 0;
        relSyncCount = 0;
        lastRelUpdatedCount = 0;
        bgSaveDownloaded = false;
        pendingAlignPromptSaveId = 0;
        lastHandledAlignSaveId = 0;
        bgDownloadedSeed = "";
        bgDownloadedHostName = "";
        autoQuickLoadCountdown = 0f;
        autoQuickLoadHintShown = false;
        autoQuickLoadDelayedSaveId = 0;
        pendingCoopRoster = null;
        activatedAtNs = 0L;
        lastWarnedHardDriftFp = "";
        hardDriftFirstSeenNs = 0L;
        hardDriftSeenFp = "";
        dedicatedServerMode = false;
        independentWalletMode = false;
        serverAllowAttackNeutral = true;
    }

    private void freezeLocalWorld(SectorAPI sector) {
        if (sector == null) return;
        for (com.fs.starfarer.api.EveryFrameScript script : new ArrayList<>(sector.getScripts())) {
            if (script == null) continue;
            String simple = script.getClass().getSimpleName();
            if (FROZEN_SCRIPT_NAMES.contains(simple)) {
                sector.removeScript(script);
            }
        }
        CampaignFleetAPI pf = sector.getPlayerFleet();
        for (LocationAPI loc : collectAllLocations(sector)) {
            for (CampaignFleetAPI f : new ArrayList<>(loc.getFleets())) {
                if (f != null && f != pf && (f.hasTag(TAG_TASK_FORCE) || f.hasTag(TAG_SAME_SAVE_REPLICA))) {
                    loc.removeEntity(f);
                }
            }
        }
        if (pf != null) {
            pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
            pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS);
            pf.setHidden(false);
            pf.setDoNotAdvanceAI(false);
            pf.setNoEngaging(0f);
            sweepStrayLocalFleets(pf.getContainingLocation(), pf);
        }
    }

    private static void enableGateCapabilityLocal(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return;
        sector.getMemoryWithoutUpdate().set(GateEntityPlugin.GATES_ACTIVE, true);
        sector.getMemoryWithoutUpdate().set(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
        sector.getMemoryWithoutUpdate().set(GateEntityPlugin.CAN_SCAN_GATES, true);
    }

    private void seedKnownLocalGates(SectorAPI sector) {
        localKnownGates.clear();
        gateEntityCache.clear();
        if (sector == null) return;
        knownGatesActive = GateEntityPlugin.canUseGates();
        GateEntityPlugin.GateData gateData = GateEntityPlugin.getGateData();
        if (gateData != null && gateData.scanned != null) {
            for (SectorEntityToken g : gateData.scanned) {
                if (g != null && g.getId() != null && !g.getId().isEmpty()) {
                    localKnownGates.add(g.getId());
                    gateEntityCache.put(g.getId(), g);
                }
            }
        }
        for (LocationAPI loc : collectAllLocations(sector)) {
            if (loc == null || loc.getAllEntities() == null) continue;
            for (SectorEntityToken e : loc.getAllEntities()) {
                if (e == null || e.getId() == null || e.getId().isEmpty()) continue;
                boolean isGate = e.hasTag(Tags.GATE) || (e.getCustomPlugin() instanceof GateEntityPlugin);
                if (isGate) {
                    gateEntityCache.put(e.getId(), e);
                    if (GateEntityPlugin.isScanned(e)) {
                        localKnownGates.add(e.getId());
                    }
                }
            }
        }
    }

    private void pollLocalGateDiscoveries(SectorAPI sector, CampaignFleetAPI pf, MpClientNetwork net) {
        if (sector == null || net == null || !net.isConnected()) return;
        if (!knownGatesActive && GateEntityPlugin.canUseGates()) {
            knownGatesActive = true;
            ShadowCampaignState.ShadowCmd activeCmd = new ShadowCampaignState.ShadowCmd();
            activeCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            activeCmd.paramByte = 1;
            net.sendShadowCmd(activeCmd);
        }
        for (String localId : localKnownGates) {
            if (serverConfirmedGates.add(localId)) {
                ShadowCampaignState.ShadowCmd syncCmd = new ShadowCampaignState.ShadowCmd();
                syncCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
                syncCmd.paramByte = 2;
                syncCmd.targetEntityId = localId;
                net.sendShadowCmd(syncCmd);
            }
        }
        GateEntityPlugin.GateData gateData = GateEntityPlugin.getGateData();
        if (gateData != null && gateData.scanned != null) {
            for (SectorEntityToken g : gateData.scanned) {
                if (g != null && g.getId() != null && !g.getId().isEmpty()) {
                    localKnownGates.add(g.getId());
                    gateEntityCache.put(g.getId(), g);
                    if (serverConfirmedGates.add(g.getId())) {
                        ShadowCampaignState.ShadowCmd syncCmd = new ShadowCampaignState.ShadowCmd();
                        syncCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
                        syncCmd.paramByte = 2;
                        syncCmd.targetEntityId = g.getId();
                        net.sendShadowCmd(syncCmd);
                    }
                }
            }
        }
        LocationAPI curLoc = pf != null ? pf.getContainingLocation() : null;
        if (curLoc != null && curLoc.getAllEntities() != null) {
            for (SectorEntityToken e : curLoc.getAllEntities()) {
                if (e == null || e.getId() == null || e.getId().isEmpty()) continue;
                boolean isGate = e.hasTag(Tags.GATE) || (e.getCustomPlugin() instanceof GateEntityPlugin);
                if (isGate) {
                    gateEntityCache.put(e.getId(), e);
                    if (GateEntityPlugin.isScanned(e)) {
                        localKnownGates.add(e.getId());
                        if (serverConfirmedGates.add(e.getId())) {
                            ShadowCampaignState.ShadowCmd syncCmd = new ShadowCampaignState.ShadowCmd();
                            syncCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
                            syncCmd.paramByte = 2;
                            syncCmd.targetEntityId = e.getId();
                            net.sendShadowCmd(syncCmd);
                        }
                    }
                }
            }
        }
    }

    private void applyRemoteScannedGate(SectorAPI sector, String gateId, String discovererName) {
        if (sector == null || gateId == null || gateId.isEmpty()) return;
        enableGateCapabilityLocal(sector);
        knownGatesActive = true;
        boolean newlyConfirmed = serverConfirmedGates.add(gateId);
        localKnownGates.add(gateId);
        SectorEntityToken gate = gateEntityCache.get(gateId);
        if (gate == null) {
            for (LocationAPI loc : collectAllLocations(sector)) {
                if (loc == null) continue;
                SectorEntityToken tok = loc.getEntityById(gateId);
                if (tok != null && (tok.hasTag(Tags.GATE) || tok.getCustomPlugin() instanceof GateEntityPlugin)) {
                    gate = tok;
                    gateEntityCache.put(gateId, gate);
                    break;
                }
            }
        }
        if (gate == null) return;
        if (gate.getMemoryWithoutUpdate() != null) {
            gate.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
        }
        GateEntityPlugin.GateData gateData = GateEntityPlugin.getGateData();
        if (gateData != null && gateData.scanned != null) {
            gateData.scanned.add(gate);
        }
        if (sector.getIntelManager() != null) {
            boolean hasIntel = false;
            for (IntelInfoPlugin ip : sector.getIntelManager().getIntel(GateIntel.class)) {
                if (ip instanceof GateIntel && ((GateIntel) ip).getGate() == gate) {
                    hasIntel = true;
                    break;
                }
            }
            if (!hasIntel) {
                sector.getIntelManager().addIntel(new GateIntel(gate), true);
            }
        }
        if (sector.getMemoryWithoutUpdate() != null && gateData != null && gateData.scanned != null) {
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.NUM_GATES_SCANNED, gateData.scanned.size());
        }
        String myName = MpClientConfig.load().playerName;
        if (newlyConfirmed && discovererName != null && !discovererName.isEmpty()
                && (myName == null || !discovererName.equalsIgnoreCase(myName))
                && sector.getCampaignUI() != null) {
            LocationAPI gLoc = gate.getContainingLocation();
            String locName = gLoc != null ? (gLoc.isHyperspace() ? "超空间" : gLoc.getName()) : "未知星域";
            sector.getCampaignUI().addMessage("[SS-MP] " + discovererName + " 扫描激活了 " + locName + " 的星门，已全服共享！", Color.GREEN);
        }
    }

    private static void unlockAllGatesForDedicated(SectorAPI sector) {
        if (sector == null) return;
        enableGateCapabilityLocal(sector);
        GateEntityPlugin.GateData gateData = GateEntityPlugin.getGateData();
        Set<SectorEntityToken> knownIntelGates = new HashSet<>();
        if (sector.getIntelManager() != null) {
            for (IntelInfoPlugin ip : sector.getIntelManager().getIntel(GateIntel.class)) {
                if (ip instanceof GateIntel) {
                    SectorEntityToken g = ((GateIntel) ip).getGate();
                    if (g != null) knownIntelGates.add(g);
                }
            }
        }
        for (LocationAPI loc : collectAllLocations(sector)) {
            if (loc == null || loc.getAllEntities() == null) continue;
            for (SectorEntityToken e : loc.getAllEntities()) {
                if (e == null) continue;
                boolean isGate = e.hasTag(Tags.GATE) || (e.getCustomPlugin() instanceof GateEntityPlugin);
                if (!isGate) continue;
                if (e.getMemoryWithoutUpdate() != null) {
                    e.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
                }
                if (gateData != null && gateData.scanned != null) {
                    gateData.scanned.add(e);
                }
                if (sector.getIntelManager() != null && !knownIntelGates.contains(e)) {
                    sector.getIntelManager().addIntel(new GateIntel(e), true);
                    knownIntelGates.add(e);
                }
            }
        }
        if (sector.getMemoryWithoutUpdate() != null && gateData != null && gateData.scanned != null) {
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.NUM_GATES_SCANNED, gateData.scanned.size());
        }
    }

    private static List<LocationAPI> collectAllLocations(SectorAPI sector) {
        List<LocationAPI> list = new ArrayList<>();
        if (sector.getHyperspace() != null) list.add(sector.getHyperspace());
        if (sector.getStarSystems() != null) list.addAll(sector.getStarSystems());
        return list;
    }

    private static void sweepStrayLocalFleets(LocationAPI loc, CampaignFleetAPI pf) {
        if (loc == null) return;
        for (CampaignFleetAPI f : new ArrayList<>(loc.getFleets())) {
            if (f == null || f == pf) continue;
            if (f.hasTag(TAG_SAME_SAVE_REPLICA) || f.hasTag(ShadowBattleLauncherDialogPlugin.TAG_DUMMY_BATTLE)) {
                continue;
            }
            loc.removeEntity(f);
        }
    }

    @Override
    public void reportFleetSpawnedToListener(CampaignFleetAPI fleet) {
        if (!active || fleet == null) return;
        if (fleet.isPlayerFleet() || fleet.hasTag(TAG_SAME_SAVE_REPLICA)
                || fleet.hasTag(ShadowBattleLauncherDialogPlugin.TAG_DUMMY_BATTLE)) {
            return;
        }
        pendingDespawn.add(fleet);
    }

    @Override
    public void reportCurrentLocationChanged(LocationAPI prev, LocationAPI curr) {
        if (!active) return;
        clearReplicaFleets();
        pendingLocationSweep = true;
        if (lastOrbitSystemData != null) {
            pendingOrbitApply = true;
        }
    }

    @Override
    public void reportPlayerOpenedMarket(MarketAPI market) {
        if (!active) return;
        marketOpen = true;
        if (Float.isNaN(creditsBeforeMarket) && Global.getSector() != null
                && Global.getSector().getPlayerFleet() != null
                && Global.getSector().getPlayerFleet().getCargo() != null) {
            creditsBeforeMarket = Global.getSector().getPlayerFleet().getCargo().getCredits().get();
        }
    }

    @Override
    public void reportPlayerOpenedMarketAndCargoUpdated(MarketAPI market) {
        reportPlayerOpenedMarket(market);
    }

    @Override
    public void reportPlayerClosedMarket(MarketAPI market) {
        marketOpen = false;
        creditsBeforeMarket = Float.NaN;
        if (System.nanoTime() >= suppressRosterPushUntilNs) {
            flushLocalRosterIfDirty(Global.getSector(), activeNet);
        }
    }

    @Override
    public void reportPlayerMarketTransaction(PlayerMarketTransaction transaction) {
        if (!active || !initializedRoster || transaction == null || activeNet == null || !activeNet.isConnected()) return;
        SectorAPI sector = Global.getSector();
        CampaignFleetAPI pf = sector != null ? sector.getPlayerFleet() : null;
        CargoAPI cargo = pf != null ? pf.getCargo() : null;
        if (cargo == null) return;

        float creditsAfter = cargo.getCredits().get();
        float baseCredits = !Float.isNaN(creditsBeforeMarket)
                ? creditsBeforeMarket
                : (!Float.isNaN(lastSyncedCredits) ? lastSyncedCredits : creditsAfter);
        float creditDelta = creditsAfter - baseCredits;
        creditsBeforeMarket = creditsAfter;
        lastSyncedCredits = creditsAfter;
        suppressCreditOverwriteUntilNs = System.nanoTime() + 1_500_000_000L;

        ShadowMarketState.MarketTx tx = new ShadowMarketState.MarketTx();
        tx.txType = ShadowMarketState.TX_NATIVE_SYNC;
        tx.locationSeq = syncedLocationSeq;
        tx.entityId = (transaction.getMarket() != null && transaction.getMarket().getId() != null)
                ? transaction.getMarket().getId() : "";
        tx.submarketId = (transaction.getSubmarket() != null && transaction.getSubmarket().getSpecId() != null)
                ? transaction.getSubmarket().getSpecId() : "";

        ShadowMarketState.ItemEntry meta = new ShadowMarketState.ItemEntry();
        meta.kind = ShadowMarketState.ITEM_COMMODITY;
        meta.itemId = "__meta__";
        meta.quantity = creditDelta;
        meta.buyPrice = cargo.getSupplies();
        meta.sellPrice = cargo.getFuel();
        meta.specialParam = Integer.toString(cargo.getCrew());
        tx.items.add(meta);

        appendTxCargoItems(tx.items, transaction.getBought(), 1f);
        appendTxCargoItems(tx.items, transaction.getSold(), -1f);

        List<PlayerMarketTransaction.ShipSaleInfo> boughtShips = transaction.getShipsBought();
        List<PlayerMarketTransaction.ShipSaleInfo> soldShips = transaction.getShipsSold();
        appendTxShipEntries(tx.shipUids, boughtShips, "B:");
        appendTxShipEntries(tx.shipUids, soldShips, "S:");

        if (!hasTaskForce && boughtShips != null && !boughtShips.isEmpty()) {
            FleetDataAPI fd = pf.getFleetData();
            if (fd != null) {
                Set<FleetMemberAPI> boughtSet = new HashSet<>();
                for (PlayerMarketTransaction.ShipSaleInfo si : boughtShips) {
                    if (si != null && si.getMember() != null) boughtSet.add(si.getMember());
                }
                if (fd.getNumMembers() > boughtShips.size()) {
                    for (FleetMemberAPI m : fd.getMembersListCopy()) {
                        if (m != null && !boughtSet.contains(m)
                                && m.getHullSpec() != null && "kite_original".equals(m.getHullSpec().getHullId())) {
                            fd.removeFleetMember(m);
                            break;
                        }
                    }
                }
                fd.ensureHasFlagship();
                fd.syncIfNeeded();
            }
            hasTaskForce = true;
            initializedRoster = true;
            pf.setName(MpClientConfig.load().playerName + " 的特遣队");
            pf.forceSync();
        }

        activeNet.sendShadowMarketTx(tx);
        if (hasTaskForce && ((boughtShips != null && !boughtShips.isEmpty())
                || (soldShips != null && !soldShips.isEmpty()))) {
            sendLocalRosterToHost(sector, activeNet);
        }
    }

    @Override
    public void reportFleetMemberVariantSaved(FleetMemberAPI member, MarketAPI market) {
        if (!active || !initializedRoster || !hasTaskForce || activeNet == null || !activeNet.isConnected()) return;
        sendLocalRosterToHost(Global.getSector(), activeNet);
    }

    private static void appendTxShipEntries(
            List<String> out, List<PlayerMarketTransaction.ShipSaleInfo> ships, String prefix) {
        if (out == null || ships == null) return;
        for (PlayerMarketTransaction.ShipSaleInfo si : ships) {
            if (out.size() >= ShadowMarketState.MAX_TX_SHIPS) break;
            if (si == null || si.getMember() == null || si.getMember().getHullSpec() == null) continue;
            String hullId = si.getMember().getHullSpec().getHullId();
            if (hullId != null && !hullId.isEmpty()) {
                out.add(prefix + hullId);
            }
        }
    }

    private void sendLocalRosterToHost(SectorAPI sector, MpClientNetwork net) {
        if (!active || !hasTaskForce || sector == null || net == null || !net.isConnected()) return;
        CampaignFleetAPI pf = sector.getPlayerFleet();
        FleetDataAPI fd = pf != null ? pf.getFleetData() : null;
        if (fd == null || fd.getNumMembers() <= 0) return;

        CampaignBattleBundle bundle = new CampaignBattleBundle();
        int sid = 1;
        for (FleetMemberAPI m : fd.getMembersListCopy()) {
            if (m == null) continue;
            CampaignBattleBundle.MemberData md = MemberCodec.captureFleetMember(sid++, (byte) 0, m, 0f, 0f, 0f, false);
            if (m.getCaptain() != null && m.getCaptain().isPlayer()) {
                md.captain = null;
            }
            bundle.members.add(md);
        }
        byte[] raw;
        try {
            raw = bundle.toCompressedBytes();
        } catch (Exception ignored) {
            return;
        }
        if (raw == null || raw.length > SameSaveState.MAX_BUNDLE_BYTES) {
            if (sector.getCampaignUI() != null) {
                sector.getCampaignUI().addMessage("[SS-MP] 警告：特遣队序列化体积超限，此次舰船改装未能同步到服务端。", Color.RED);
            }
            return;
        }

        SameSaveState.CoopRosterData data = new SameSaveState.CoopRosterData();
        data.targetPlayerId = 0;
        data.rosterVersion = ++localRosterPushVersion;
        data.hasTaskForce = true;
        data.forceTeleport = false;
        LocationAPI loc = pf.getContainingLocation();
        data.hyperspace = loc != null && loc.isHyperspace();
        data.locationId = loc != null && loc.getId() != null ? loc.getId() : (data.hyperspace ? "hyperspace" : "");
        data.x = pf.getLocation().x;
        data.y = pf.getLocation().y;
        CargoAPI cargo = pf.getCargo();
        if (cargo != null) {
            data.credits = cargo.getCredits().get();
            data.supplies = cargo.getSupplies();
            data.fuel = cargo.getFuel();
            data.crew = cargo.getCrew();
        }
        data.bundleBytes = raw;
        lastSyncedFleetSig = computeFleetSignature(fd);
        suppressRosterApplyUntilNs = System.nanoTime() + 2_500_000_000L;
        net.sendCoopRoster(data);
    }

    boolean flushLocalRosterIfDirty(SectorAPI sector, MpClientNetwork net) {
        if (!active || !initializedRoster || !hasTaskForce || sector == null || net == null || !net.isConnected()) return false;
        CampaignFleetAPI pf = sector.getPlayerFleet();
        FleetDataAPI fd = pf != null ? pf.getFleetData() : null;
        if (fd == null || fd.getNumMembers() <= 0) return false;
        String sig = computeFleetSignature(fd);
        if (!sig.equals(lastSyncedFleetSig)) {
            sendLocalRosterToHost(sector, net);
            return true;
        }
        return false;
    }

    void prepareBeforeHotAlignLoad(SectorAPI sector, MpClientNetwork net) {
        if (!active || sector == null) return;
        flushLocalRosterIfDirty(sector, net);
        saveHotAlignCargoSnapshot(sector);
    }

    private static boolean isSyncedSupplyFuelCrew(CargoStackAPI s) {
        if (s == null || !s.isCommodityStack()) return false;
        String cid = s.getCommodityId();
        return Commodities.SUPPLIES.equals(cid)
                || Commodities.FUEL.equals(cid)
                || Commodities.CREW.equals(cid);
    }

    private static void saveHotAlignCargoSnapshot(SectorAPI sector) {
        if (sector == null || Global.getSettings() == null) return;
        CampaignFleetAPI pf = sector.getPlayerFleet();
        CargoAPI cargo = pf != null ? pf.getCargo() : null;
        if (cargo == null) return;
        try {
            JSONObject root = new JSONObject();
            root.put("seedString", sector.getSeedString() != null ? sector.getSeedString() : "");
            String pName = MpClientConfig.load().playerName;
            root.put("playerName", pName != null ? pName : "");
            root.put("savedAtMs", System.currentTimeMillis());
            JSONArray items = new JSONArray();
            for (CargoStackAPI s : cargo.getStacksCopy()) {
                if (s == null || s.getSize() <= 0f || isSyncedSupplyFuelCrew(s)) continue;
                JSONObject item = new JSONObject();
                item.put("qty", (double) s.getSize());
                if (s.isCommodityStack()) {
                    String cid = s.getCommodityId();
                    if (cid == null || cid.isEmpty()) continue;
                    item.put("kind", "commodity");
                    item.put("id", cid);
                } else if (s.isWeaponStack() && s.getWeaponSpecIfWeapon() != null) {
                    String wid = s.getWeaponSpecIfWeapon().getWeaponId();
                    if (wid == null || wid.isEmpty()) continue;
                    item.put("kind", "weapon");
                    item.put("id", wid);
                } else if (s.isFighterWingStack() && s.getFighterWingSpecIfWing() != null) {
                    String fid = s.getFighterWingSpecIfWing().getId();
                    if (fid == null || fid.isEmpty()) continue;
                    item.put("kind", "fighter");
                    item.put("id", fid);
                } else if (s.isSpecialStack() && s.getSpecialDataIfSpecial() != null) {
                    SpecialItemData spd = s.getSpecialDataIfSpecial();
                    if (spd.getId() == null || spd.getId().isEmpty()) continue;
                    item.put("kind", "special");
                    item.put("id", spd.getId());
                    item.put("data", spd.getData() != null ? spd.getData() : "");
                } else {
                    continue;
                }
                items.put(item);
            }
            root.put("items", items);
            Global.getSettings().writeTextFileToCommon(HOT_ALIGN_CARGO_FILE, root.toString());
        } catch (Throwable ignored) {
        }
    }

    private static void restoreHotAlignCargoSnapshotIfFresh(SectorAPI sector, CargoAPI cargo) {
        if (sector == null || cargo == null || Global.getSettings() == null) return;
        try {
            if (!Global.getSettings().fileExistsInCommon(HOT_ALIGN_CARGO_FILE)) return;
            String raw = Global.getSettings().readTextFileFromCommon(HOT_ALIGN_CARGO_FILE);
            Global.getSettings().writeTextFileToCommon(HOT_ALIGN_CARGO_FILE, "{}");
            if (raw == null || raw.trim().isEmpty()) return;
            JSONObject root = new JSONObject(raw);
            if (!root.has("savedAtMs") || !root.has("items")) return;
            long savedAtMs = root.optLong("savedAtMs", 0L);
            if (Math.abs(System.currentTimeMillis() - savedAtMs) > 180_000L) return;
            String seed = root.optString("seedString", "");
            String localSeed = sector.getSeedString() != null ? sector.getSeedString() : "";
            if (seed.isEmpty() || !seed.equals(localSeed)) return;
            String savedPlayer = root.optString("playerName", "");
            String localPlayer = MpClientConfig.load().playerName;
            if (localPlayer == null) localPlayer = "";
            if (!savedPlayer.equals(localPlayer)) return;
            for (CargoStackAPI s : cargo.getStacksCopy()) {
                if (s == null || s.getSize() <= 0f || isSyncedSupplyFuelCrew(s)) continue;
                cargo.removeItems(s.getType(), s.getData(), s.getSize());
            }
            JSONArray items = root.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    String kind = it.optString("kind", "");
                    String id = it.optString("id", "");
                    float qty = (float) it.optDouble("qty", 0.0);
                    if (id.isEmpty() || !Float.isFinite(qty) || qty <= 0f) continue;
                    if ("commodity".equals(kind)) {
                        cargo.addCommodity(id, qty);
                    } else if ("weapon".equals(kind)) {
                        int n = Math.max(1, Math.round(qty));
                        cargo.addWeapons(id, n);
                    } else if ("fighter".equals(kind)) {
                        int n = Math.max(1, Math.round(qty));
                        cargo.addFighters(id, n);
                    } else if ("special".equals(kind)) {
                        int n = Math.max(1, Math.round(qty));
                        String data = it.optString("data", "");
                        cargo.addSpecial(new SpecialItemData(id, data.isEmpty() ? null : data), n);
                    }
                }
            }
            cargo.removeEmptyStacks();
        } catch (Throwable ignored) {
        }
    }

    private static String computeFleetSignature(FleetDataAPI fd) {
        if (fd == null) return "";
        StringBuilder sb = new StringBuilder();
        for (FleetMemberAPI m : fd.getMembersListCopy()) {
            if (m == null) continue;
            sb.append(m.getId() != null ? m.getId() : "").append('|');
            sb.append(m.getHullSpec() != null ? m.getHullSpec().getHullId() : "").append('|');
            sb.append(m.getShipName() != null ? m.getShipName() : "").append('|');
            sb.append(m.isFlagship() ? '1' : '0').append('|');
            sb.append(m.isMothballed() ? '1' : '0').append('|');
            sb.append(m.getPersonalityOverride() != null ? m.getPersonalityOverride() : "").append('|');
            PersonAPI cap = m.getCaptain();
            if (cap != null && !cap.isPlayer()) {
                List<String> skills = new ArrayList<>();
                MutableCharacterStatsAPI stats = cap.getStats();
                if (stats != null && stats.getSkillsCopy() != null) {
                    for (MutableCharacterStatsAPI.SkillLevelAPI sl : stats.getSkillsCopy()) {
                        if (sl != null && sl.getSkill() != null && sl.getLevel() > 0f) {
                            skills.add(sl.getSkill().getId() + "=" + sl.getLevel());
                        }
                    }
                }
                if (!cap.isDefault() || cap.isAICore() || !skills.isEmpty()) {
                    if (cap.getName() != null) {
                        sb.append(cap.getName().getFirst() != null ? cap.getName().getFirst() : "").append(' ');
                        sb.append(cap.getName().getLast() != null ? cap.getName().getLast() : "");
                    }
                    sb.append('#').append(cap.getPersonalityAPI() != null && cap.getPersonalityAPI().getId() != null ? cap.getPersonalityAPI().getId() : "");
                    sb.append('#').append(cap.getAICoreId() != null ? cap.getAICoreId() : "");
                    if (stats != null) {
                        sb.append('#').append(stats.getLevel()).append('#');
                    }
                    Collections.sort(skills);
                    for (String sk : skills) sb.append(sk).append(',');
                }
            }
            sb.append('|');
            appendVariantSignature(sb, m.getVariant());
            sb.append(';');
        }
        return sb.toString();
    }

    private static void appendVariantSignature(StringBuilder sb, ShipVariantAPI v) {
        if (v == null) {
            sb.append("null");
            return;
        }
        sb.append(v.getNumFluxVents()).append(':').append(v.getNumFluxCapacitors()).append(':');
        List<String> wSlots = v.getNonBuiltInWeaponSlots();
        if (wSlots != null && !wSlots.isEmpty()) {
            List<String> sortedSlots = new ArrayList<>(wSlots);
            Collections.sort(sortedSlots);
            for (String s : sortedSlots) {
                String wid = v.getWeaponId(s);
                if (wid != null && !wid.isEmpty()) {
                    sb.append(s).append('=').append(wid).append(',');
                }
            }
        }
        if (v.getWeaponGroups() != null) {
            for (com.fs.starfarer.api.loading.WeaponGroupSpec wg : v.getWeaponGroups()) {
                if (wg == null) continue;
                sb.append(wg.getType() != null ? wg.getType().ordinal() : 0);
                sb.append(wg.isAutofireOnByDefault() ? 'A' : 'M');
                if (wg.getSlots() != null) {
                    for (String gs : wg.getSlots()) {
                        sb.append(gs).append('+');
                    }
                }
                sb.append('/');
            }
        }
        appendSortedSet(sb, v.getSMods());
        appendSortedSet(sb, v.getSModdedBuiltIns());
        appendSortedSet(sb, v.getPermaMods());
        appendSortedSet(sb, v.getNonBuiltInHullmods());
        appendSortedSet(sb, v.getSuppressedMods());
        if (v.getWings() != null) {
            for (String w : v.getWings()) {
                sb.append(w != null ? w : "").append(',');
            }
        }
        sb.append('{');
        List<String> modSlots = v.getModuleSlots();
        if (modSlots != null && !modSlots.isEmpty()) {
            List<String> sortedModSlots = new ArrayList<>(modSlots);
            Collections.sort(sortedModSlots);
            for (String ms : sortedModSlots) {
                sb.append(ms).append('=');
                appendVariantSignature(sb, v.getModuleVariant(ms));
                sb.append('|');
            }
        }
        sb.append('}');
    }

    private static void appendSortedSet(StringBuilder sb, java.util.Collection<String> mods) {
        if (mods == null || mods.isEmpty()) {
            sb.append(':');
            return;
        }
        List<String> list = new ArrayList<>(mods);
        Collections.sort(list);
        for (String m : list) {
            sb.append(m).append(',');
        }
        sb.append(':');
    }

    private static void appendTxCargoItems(List<ShadowMarketState.ItemEntry> out, CargoAPI cargo, float direction) {
        if (out == null || cargo == null) return;
        for (CargoStackAPI s : cargo.getStacksCopy()) {
            if (out.size() >= ShadowMarketState.MAX_TX_ITEMS) break;
            if (s == null || s.getSize() <= 0f) continue;
            ShadowMarketState.ItemEntry ie = new ShadowMarketState.ItemEntry();
            ie.quantity = s.getSize();
            ie.buyPrice = direction;
            if (s.isCommodityStack()) {
                ie.kind = ShadowMarketState.ITEM_COMMODITY;
                ie.itemId = s.getCommodityId() != null ? s.getCommodityId() : "";
            } else if (s.isWeaponStack()) {
                ie.kind = ShadowMarketState.ITEM_WEAPON;
                ie.itemId = s.getWeaponSpecIfWeapon() != null ? s.getWeaponSpecIfWeapon().getWeaponId() : "";
            } else if (s.isFighterWingStack()) {
                ie.kind = ShadowMarketState.ITEM_FIGHTER;
                ie.itemId = s.getFighterWingSpecIfWing() != null ? s.getFighterWingSpecIfWing().getId() : "";
            } else if (s.isSpecialStack()) {
                SpecialItemData spd = s.getSpecialDataIfSpecial();
                if (spd == null || spd.getId() == null) continue;
                ie.kind = ShadowMarketState.ITEM_SPECIAL;
                ie.itemId = spd.getId();
                ie.specialParam = spd.getData() != null ? spd.getData() : "";
            } else {
                continue;
            }
            if (!ie.itemId.isEmpty()) {
                out.add(ie);
            }
        }
    }

    void advance(float amount, MpClientNetwork net, CampaignShadowManager manager) {
        if (!active || net == null || !net.isConnected()) return;
        activeNet = net;
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null) return;
        CampaignFleetAPI pf = sector.getPlayerFleet();

        CampaignFleetAPI stray;
        while ((stray = pendingDespawn.poll()) != null) {
            if (stray != pf && !stray.hasTag(TAG_SAME_SAVE_REPLICA) && stray.getContainingLocation() != null) {
                stray.getContainingLocation().removeEntity(stray);
            }
        }
        long nowNs = System.nanoTime();
        if (pendingLocationSweep || nowNs - lastSweepNs >= 1_000_000_000L) {
            pendingLocationSweep = false;
            lastSweepNs = nowNs;
            sweepStrayLocalFleets(pf.getContainingLocation(), pf);
        }

        ShadowCampaignState.ShadowCmd cmd;
        while ((cmd = net.pollShadowCmd()) != null) {
            handleShadowCmd(sector, manager, net, cmd);
        }
        pollRoomInvites(sector, net, manager);

        ShadowCampaignState.ShadowSystemData sysData;
        while ((sysData = net.pollShadowSystem()) != null) {
            syncedLocationSeq = sysData.locationSeq;
            syncedLocationId = sysData.locationId != null ? sysData.locationId : "";
            currentLocationName = sysData.locationName != null ? sysData.locationName : "";
            if (!sysData.bodies.isEmpty()) {
                lastOrbitSystemData = sysData;
                pendingOrbitApply = true;
            }
        }

        CampaignUIAPI ui = sector.getCampaignUI();
        boolean localUiBlocking = ui != null && (ui.isShowingDialog() || ui.getCurrentCoreTab() != null || ui.isShowingMenu());
        if (lastOrbitSystemData != null
                && !localUiBlocking
                && pendingOrbitApply
                && locationMatchesSystem(pf.getContainingLocation(), lastOrbitSystemData)) {
            applySameSaveOrbits(pf.getContainingLocation(), lastOrbitSystemData);
            pendingOrbitApply = false;
        }
        wasLocalUiBlocking = localUiBlocking;

        SameSaveState.CoopRosterData roster;
        while ((roster = net.pollCoopRoster()) != null) {
            if (initializedRoster && (localUiBlocking || marketOpen)) {
                if (pendingCoopRoster == null || roster.rosterVersion >= pendingCoopRoster.rosterVersion) {
                    pendingCoopRoster = roster;
                }
            } else {
                applyCoopRoster(sector, roster);
            }
        }
        if (!localUiBlocking && !marketOpen && pendingCoopRoster != null) {
            SameSaveState.CoopRosterData deferred = pendingCoopRoster;
            pendingCoopRoster = null;
            applyCoopRoster(sector, deferred);
        }

        EconSyncState.EconDeltaPacket econDelta;
        while ((econDelta = net.pollEconDelta()) != null) {
            applyEconDelta(sector, econDelta);
        }

        FactionRelState.RelDeltaPacket relDelta;
        while ((relDelta = net.pollRelDelta()) != null) {
            applyRelDelta(sector, relDelta);
        }

        stepPendingAutoHotAlign(sector, manager, localUiBlocking, amount);

        if (dedicatedServerMode
                && initializedRoster
                && hasTaskForce
                && !marketOpen
                && !localUiBlocking
                && pf.getFleetData() != null
                && pf.getFleetData().getNumMembers() > 0
                && !Float.isNaN(lastSyncedCredits)
                && nowNs >= suppressCreditOverwriteUntilNs
                && nowNs - activatedAtNs >= 2_000_000_000L
                && pf.getCargo() != null) {
            float localNow = pf.getCargo().getCredits().get();
            float delta = localNow - lastSyncedCredits;
            if (Float.isFinite(delta) && Math.abs(delta) >= 1f) {
                float remaining = delta;
                int chunks = 0;
                while (Math.abs(remaining) >= 1f && chunks < 5) {
                    float piece = Math.max(-500_000f, Math.min(500_000f, remaining));
                    ShadowCampaignState.ShadowCmd rewardCmd = new ShadowCampaignState.ShadowCmd();
                    rewardCmd.cmdType = ShadowCampaignState.CMD_MISSION_REWARD;
                    rewardCmd.paramByte = 1;
                    rewardCmd.x = piece;
                    rewardCmd.y = -1f;
                    rewardCmd.targetEntityId = piece > 0f ? "任务/探索收益" : "非市场支出";
                    net.sendShadowCmd(rewardCmd);
                    remaining -= piece;
                    chunks++;
                }
                lastSyncedCredits = localNow - remaining;
                suppressCreditOverwriteUntilNs = nowNs + 1_500_000_000L;
                float syncedTotal = delta - remaining;
                if (syncedTotal >= 1000f && sector.getCampaignUI() != null) {
                    sector.getCampaignUI().addMessage(
                            "[SS-MP] 本地任务/探索收益 +" + Math.round(syncedTotal) + " C 已同步入账。",
                            Color.GREEN);
                }
            }
        }

        ShadowCampaignState.ShadowTickData tick = net.pollLatestShadowTick();
        if (tick != null) {
            applyTick(sector, pf, tick, localUiBlocking);
        }

        interpolateReplicas(sector, pf, amount);

        if (initializedRoster && hasTaskForce && !marketOpen && nowNs >= suppressRosterPushUntilNs && nowNs - lastFleetSigCheckNs >= 1_000_000_000L) {
            lastFleetSigCheckNs = nowNs;
            flushLocalRosterIfDirty(sector, net);
        }

        if (!pf.isInHyperspaceTransition() && nowNs - lastPoseSentNs >= 50_000_000L) {
            lastPoseSentNs = nowNs;
            sendSelfPose(pf, net);
        }

        if (dedicatedServerMode && initializedRoster && nowNs - lastGatePollNs >= 1_000_000_000L) {
            lastGatePollNs = nowNs;
            pollLocalGateDiscoveries(sector, pf, net);
        }
    }

    void acceptDeferredCmd(SectorAPI sector, CampaignShadowManager manager, MpClientNetwork net, ShadowCampaignState.ShadowCmd cmd) {
        if (active && cmd != null) {
            handleShadowCmd(sector, manager, net, cmd);
        }
    }

    private void handleShadowCmd(SectorAPI sector, CampaignShadowManager manager, MpClientNetwork net, ShadowCampaignState.ShadowCmd cmd) {
        CampaignUIAPI ui = sector != null ? sector.getCampaignUI() : null;
        if (cmd.cmdType == ShadowCampaignState.CMD_HOST_OFFLINE) {
            if (ui != null) ui.addMessage("[SS-MP] 当前服务端尚未激活战役存档。", Color.ORANGE);
        } else if (cmd.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE) {
            if (cmd.paramByte == 3) {
                activeInvites.remove(cmd.locationSeq);
                if (cmd.locationSeq == mainRoomInviteKeyId) {
                    mainRoomInviteKeyId = 0;
                    sawActiveRoomForInvite = false;
                }
                syncPrimaryInviteFromMap();
                return;
            }
            int key = Math.max(0, cmd.locationSeq);
            String title = cmd.targetEntityId != null && !cmd.targetEntityId.isEmpty()
                    ? cmd.targetEntityId : "联机战役战斗";
            BattleInviteEntry entry = activeInvites.get(key);
            if (entry == null) {
                entry = new BattleInviteEntry();
                entry.encounterId = key;
                activeInvites.put(key, entry);
            }
            entry.title = title;
            entry.mode = cmd.paramByte;
            syncPrimaryInviteFromMap();
            sawActiveRoomForInvite = false;
            inviteMessageShown = true;
            RoomState curRoom = net.getRoom();
            if (curRoom != null) {
                int keyId = key > 0
                        ? key
                        : (curRoom.campaignBundleId >= 10000 ? curRoom.campaignBundleId / 100 : curRoom.campaignBundleId);
                lastAutoPromptedBattleKey = curRoom.epoch + ":" + keyId;
            }
            if (entry.mode == 1) {
                if (ui != null) ui.addMessage("[SS-MP] 战局就绪：" + entry.title, Color.ORANGE);
                if (manager != null && ui != null && !ui.isShowingDialog()) {
                    String detail = "你的特遣队已拦截敌军！是否立即切入联机战场？（若暂不切入，可随时按 F7 重新切入）";
                    manager.openBattleLauncherDialog(entry.title, detail, entry.encounterId, true);
                }
            } else {
                String msg = entry.mode == 2
                        ? "[SS-MP] " + entry.title + " 已进入战斗！（想加入参战/观战请按 F7）"
                        : "[SS-MP] " + entry.title + "（想加入参战/观战请按 F7）";
                if (ui != null) ui.addMessage(msg, Color.ORANGE);
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC) {
            bountyVersion++;
            if (cmd.paramByte == 0) {
                serverBounties.clear();
            } else if (cmd.paramByte == 3) {
                serverBounties.remove(cmd.locationSeq);
            } else {
                BountyEntry b = serverBounties.get(cmd.locationSeq);
                if (b == null) {
                    b = new BountyEntry();
                    b.bountyId = cmd.locationSeq;
                    serverBounties.put(cmd.locationSeq, b);
                }
                b.x = cmd.x;
                b.y = cmd.y;
                b.rewardCredits = cmd.fromPlayerId;
                b.acceptedByMe = (cmd.paramByte == 2);
                String[] locParts = cmd.fromPlayerName != null ? cmd.fromPlayerName.split("\\|", 3) : new String[0];
                b.locationName = locParts.length > 0 && !locParts[0].isEmpty() ? locParts[0] : "未知星域";
                b.hyperspace = locParts.length > 1 && "1".equals(locParts[1]);
                b.locationId = locParts.length > 2 ? locParts[2] : "";
                String[] tgtParts = cmd.targetEntityId != null ? cmd.targetEntityId.split("\\|", 3) : new String[0];
                b.targetName = tgtParts.length > 0 && !tgtParts[0].isEmpty() ? tgtParts[0] : "敌对悬赏目标";
                if (tgtParts.length > 1) {
                    try { b.shipCount = Integer.parseInt(tgtParts[1]); } catch (NumberFormatException ignored) {}
                }
                if (tgtParts.length > 2) {
                    try { b.acceptedCount = Integer.parseInt(tgtParts[2]); } catch (NumberFormatException ignored) {}
                }
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_HOST_META) {
            if (cmd.locationSeq == 1) {
                serverAllowAttackNeutral = true;
            } else if (cmd.locationSeq == 2) {
                serverAllowAttackNeutral = false;
            }
            String hostSeed = cmd.targetEntityId != null ? cmd.targetEntityId : "";
            String localSeed = sector != null && sector.getSeedString() != null ? sector.getSeedString() : "";
            if (!hostSeed.isEmpty() && hostSeed.equals(localSeed)) {
                dedicatedServerMode = (cmd.paramByte >= 2);
                independentWalletMode = (cmd.paramByte == 3);
                lastRosterVersion = -1;
                boolean seamlessResume = initializedRoster;
                if (net != null && net.isConnected()) {
                    ShadowCampaignState.ShadowCmd enable = new ShadowCampaignState.ShadowCmd();
                    enable.cmdType = ShadowCampaignState.CMD_ENABLE_SAME_SAVE;
                    enable.paramByte = (byte) (seamlessResume ? 2 : 1);
                    enable.targetEntityId = hostSeed;
                    net.sendShadowCmd(enable);
                }
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE) {
            if (cmd.targetEntityId != null && !cmd.targetEntityId.isEmpty() && ui != null) {
                ui.addMessage(cmd.targetEntityId, Color.CYAN);
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_GATE_SYNC) {
            if (cmd.paramByte == 1) {
                enableGateCapabilityLocal(sector);
                knownGatesActive = true;
            } else if (cmd.paramByte == 2) {
                applyRemoteScannedGate(sector, cmd.targetEntityId, cmd.fromPlayerName);
            } else if (cmd.paramByte == 3) {
                if (!allGatesUnlockedApplied) {
                    allGatesUnlockedApplied = true;
                    unlockAllGatesForDedicated(sector);
                    seedKnownLocalGates(sector);
                    serverConfirmedGates.addAll(localKnownGates);
                    knownGatesActive = true;
                    if (ui != null) {
                        ui.addMessage("[SS-MP] 服务端已解锁全星域所有星门！", Color.GREEN);
                    }
                }
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_WORLD_FINGERPRINT) {
            if (cmd.targetEntityId != null && !cmd.targetEntityId.isEmpty()) {
                hostWorldFp = cmd.targetEntityId;
                lastLocalFpNs = System.nanoTime();
                localWorldFp = WorldFingerprint.compute(sector);
                String hardDiff = WorldFingerprint.hardDriftLabel(hostWorldFp, localWorldFp);
                long nowNs = System.nanoTime();
                if (hardDiff.isEmpty()) {
                    hardDriftFirstSeenNs = 0L;
                    hardDriftSeenFp = "";
                } else {
                    if (!hostWorldFp.equals(hardDriftSeenFp)) {
                        hardDriftSeenFp = hostWorldFp;
                        hardDriftFirstSeenNs = nowNs;
                    }
                    boolean autoCapable = MpClientConfig.load().autoHotAlign && SameSaveAutoSyncBridge.isDaemonAlive("friend");
                    if (nowNs - activatedAtNs >= 12_000_000_000L
                            && !bgSaveDownloaded
                            && (!autoCapable || nowNs - hardDriftFirstSeenNs >= 20_000_000_000L)
                            && (!hostWorldFp.equals(lastWarnedHardDriftFp) || nowNs - lastDriftHintNs >= 90_000_000_000L)
                            && ui != null) {
                        lastWarnedHardDriftFp = hostWorldFp;
                        lastDriftHintNs = nowNs;
                        String hintMsg = autoCapable
                                ? "[SS-MP] 检测到服务端星域发生结构/殖民变更（" + hardDiff + "），等待服务端空闲后自动发布同步（也可按 F7 手动热对齐）。"
                                : "[SS-MP] 检测到服务端星域发生结构/殖民变更（" + hardDiff + "），需要重新对齐存档！按 F7 可拉取最新共享存档热对齐。";
                        ui.addMessage(hintMsg, Color.ORANGE);
                    }
                }
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_SAVE_READY) {
            latestHostSaveId = cmd.locationSeq;
            latestHostSaveKb = Math.max(1, Math.round(cmd.x));
            latestHostSaveName = cmd.fromPlayerName != null ? cmd.fromPlayerName : "";
            hasNewHostSaveReady = true;
            bgSaveDownloaded = false;
            hardDriftFirstSeenNs = 0L;
            hardDriftSeenFp = "";
            boolean bgStarted = manager != null && manager.requestFriendBackgroundDownload(latestHostSaveId);
            if (ui != null) {
                if (bgStarted) {
                    String msg = MpClientConfig.load().autoHotAlign
                            ? "[SS-MP] 服务端已发布最新共享存档（" + latestHostSaveKb + " KB），正在后台自动静默拉取，完成后将自动热对齐..."
                            : "[SS-MP] 服务端已发布最新共享存档（" + latestHostSaveKb + " KB），正在后台自动静默拉取，完成后将引导你一键热对齐...";
                    ui.addMessage(msg, Color.CYAN);
                } else {
                    ui.addMessage(
                            "[SS-MP] 服务端最新共享存档已就绪（" + latestHostSaveKb + " KB）！按 F7 选择「一键拉取并热对齐读档」即可无缝重同步。",
                            Color.GREEN
                    );
                }
            }
        } else if (cmd.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE) {
            CampaignShadowManager.onIncomingChatCmd(sector, cmd);
        }
    }

    private void stepPendingAutoHotAlign(SectorAPI sector, CampaignShadowManager manager, boolean localUiBlocking, float amount) {
        if (!bgSaveDownloaded || pendingAlignPromptSaveId <= 0 || pendingAlignPromptSaveId == lastHandledAlignSaveId) {
            return;
        }
        if (localUiBlocking || MpCombatClientPlugin.isMpBattleActive() || hasPendingBattleInvite()) {
            autoQuickLoadCountdown = 3.0f;
            return;
        }
        CampaignUIAPI ui = sector != null ? sector.getCampaignUI() : null;
        if (MpClientConfig.load().autoHotAlign && manager != null && manager.canSafeQuickLoadCoopSlot(sector)) {
            if (!autoQuickLoadHintShown && ui != null) {
                autoQuickLoadHintShown = true;
                ui.addMessage(
                        "[SS-MP] 服务端最新存档已后台拉取到位，3 秒后自动热对齐读档（打开菜单/市场可暂缓）...",
                        Color.GREEN
                );
            }
            autoQuickLoadCountdown -= (amount > 0f ? Math.min(amount, 0.1f) : 0.016f);
            if (autoQuickLoadCountdown <= 0f) {
                if (autoQuickLoadDelayedSaveId != pendingAlignPromptSaveId
                        && flushLocalRosterIfDirty(sector, activeNet)) {
                    autoQuickLoadDelayedSaveId = pendingAlignPromptSaveId;
                    autoQuickLoadCountdown = 0.6f;
                    return;
                }
                saveHotAlignCargoSnapshot(sector);
                lastHandledAlignSaveId = pendingAlignPromptSaveId;
                SameSaveAutoSyncBridge.armAutoJoinAfterLoad(bgDownloadedSeed);
                if (ui != null) {
                    ui.quickLoad();
                }
            }
            return;
        }
        if (manager != null) {
            lastHandledAlignSaveId = pendingAlignPromptSaveId;
            String hardDiff = WorldFingerprint.hardDriftLabel(hostWorldFp, getOrComputeLocalWorldFp(sector));
            manager.openAlignGuideDialog(pendingAlignPromptSaveId, latestHostSaveKb, bgDownloadedHostName, bgDownloadedSeed, hardDiff);
        }
    }

    private void applyRelDelta(SectorAPI sector, FactionRelState.RelDeltaPacket delta) {
        if (sector == null || delta == null || delta.entries.isEmpty()) return;
        int updated = 0;
        for (FactionRelState.RelEntry e : delta.entries) {
            if (e == null || e.factionA == null || e.factionB == null) continue;
            FactionAPI fa = sector.getFaction(e.factionA);
            FactionAPI fb = sector.getFaction(e.factionB);
            if (fa == null || fb == null) continue;
            float val = e.value;
            if (!Float.isFinite(val)) continue;
            val = Math.max(-1f, Math.min(1f, val));
            if (Math.abs(fa.getRelationship(e.factionB) - val) >= 0.005f) {
                fa.setRelationship(e.factionB, val);
                updated++;
            }
        }
        relSyncCount++;
        lastRelUpdatedCount = updated;
        lastLocalFpNs = 0L;
    }

    private void applyEconDelta(SectorAPI sector, EconSyncState.EconDeltaPacket delta) {
        if (sector == null || sector.getEconomy() == null || delta == null || delta.markets.isEmpty()) return;
        int updatedMarkets = 0;
        for (EconSyncState.MarketDelta md : delta.markets) {
            if (md == null || md.marketId == null || md.marketId.isEmpty()) continue;
            MarketAPI market = sector.getEconomy().getMarket(md.marketId);
            if (market == null || market.isPlanetConditionMarketOnly()) continue;
            boolean changed = false;
            for (EconSyncState.CommodityStock cs : md.commodities) {
                if (cs == null || cs.commodityId == null || cs.commodityId.isEmpty()) continue;
                CommodityOnMarketAPI com = market.getCommodityData(cs.commodityId);
                if (com == null) continue;
                float stock = cs.stockpile;
                if (!Float.isFinite(stock) || stock < 0f) stock = 0f;
                if (Math.abs(com.getStockpile() - stock) >= 0.5f) {
                    com.setStockpile(stock);
                    changed = true;
                }
            }
            if (changed) {
                market.updatePrices();
                updatedMarkets++;
            }
        }
        econSyncCount++;
        lastEconUpdatedMarkets = updatedMarkets;
        lastLocalFpNs = 0L;
    }

    private void pollRoomInvites(SectorAPI sector, MpClientNetwork net, CampaignShadowManager manager) {
        RoomState room = net.getRoom();
        CampaignUIAPI ui = sector != null ? sector.getCampaignUI() : null;
        if (room != null && (room.phase == RoomState.CAMPAIGN_CLAIM
                || (room.phase == RoomState.IN_BATTLE && room.campaignBundleId > 0))) {
            sawActiveRoomForInvite = true;
            int roomKeyId = room.campaignBundleId >= 10000
                    ? room.campaignBundleId / 100 : room.campaignBundleId;
            mainRoomInviteKeyId = roomKeyId;
            BattleInviteEntry mainEntry = activeInvites.get(roomKeyId);
            if (mainEntry != null) {
                String battleKey = room.epoch + ":" + roomKeyId;
                if (mainEntry.mode == 1) {
                    if (!battleKey.equals(lastAutoPromptedBattleKey) && manager != null && ui != null && !ui.isShowingDialog()) {
                        lastAutoPromptedBattleKey = battleKey;
                        manager.openBattleLauncherDialog(
                                mainEntry.title,
                                "你的特遣队已拦截敌军！是否立即切入联机战场？（若暂不切入，可随时按 F7 重新切入）",
                                mainEntry.encounterId,
                                true
                        );
                    }
                } else if (!battleKey.equals(lastAutoPromptedBattleKey)) {
                    lastAutoPromptedBattleKey = battleKey;
                    if (!inviteMessageShown && ui != null) {
                        inviteMessageShown = true;
                        ui.addMessage(
                                "[SS-MP] " + mainEntry.title + "（想加入参战/观战请按 F7）",
                                Color.ORANGE
                        );
                    }
                }
            }
        } else if (room != null && room.phase == RoomState.WAITING) {
            if (sawActiveRoomForInvite) {
                sawActiveRoomForInvite = false;
                if (mainRoomInviteKeyId > 0) {
                    activeInvites.remove(mainRoomInviteKeyId);
                    mainRoomInviteKeyId = 0;
                }
                syncPrimaryInviteFromMap();
            }
        }
    }

    private static void ensureRefitSourceRecursive(ShipVariantAPI v) {
        if (v == null) return;
        v.setSource(VariantSource.REFIT);
        List<String> modSlots = v.getModuleSlots();
        if (modSlots != null) {
            for (String ms : modSlots) {
                ShipVariantAPI mv = v.getModuleVariant(ms);
                if (mv != null) ensureRefitSourceRecursive(mv);
            }
        }
    }

    private static String variantSignature(ShipVariantAPI v) {
        StringBuilder sb = new StringBuilder();
        appendVariantSignature(sb, v);
        return sb.toString();
    }

    private static String personSignature(PersonAPI p) {
        if (p == null || p.isPlayer()) return "";
        List<String> skills = new ArrayList<>();
        MutableCharacterStatsAPI stats = p.getStats();
        if (stats != null && stats.getSkillsCopy() != null) {
            for (MutableCharacterStatsAPI.SkillLevelAPI sl : stats.getSkillsCopy()) {
                if (sl != null && sl.getSkill() != null && sl.getLevel() > 0f) {
                    skills.add(sl.getSkill().getId() + "=" + sl.getLevel());
                }
            }
        }
        if (p.isDefault() && !p.isAICore() && skills.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        if (p.getName() != null) {
            sb.append(p.getName().getFirst() != null ? p.getName().getFirst() : "").append('|');
            sb.append(p.getName().getLast() != null ? p.getName().getLast() : "").append('|');
        } else {
            sb.append("||");
        }
        sb.append(p.getPersonalityAPI() != null && p.getPersonalityAPI().getId() != null ? p.getPersonalityAPI().getId() : "").append('|');
        sb.append(p.getAICoreId() != null ? p.getAICoreId() : "").append('|');
        sb.append(stats != null ? Math.max(1, stats.getLevel()) : 1).append('|');
        Collections.sort(skills);
        for (String sk : skills) sb.append(sk).append(',');
        return sb.toString();
    }

    private static String personDataSignature(CampaignBattleBundle.PersonData d) {
        if (d == null) return "";
        List<String> skills = new ArrayList<>();
        if (d.skills != null) {
            for (Map.Entry<String, Float> e : d.skills.entrySet()) {
                if (e.getKey() != null && e.getValue() != null && e.getValue() > 0f) {
                    skills.add(e.getKey() + "=" + e.getValue());
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(d.firstName != null ? d.firstName : "").append('|');
        sb.append(d.lastName != null ? d.lastName : "").append('|');
        sb.append(d.personalityId != null ? d.personalityId : "").append('|');
        sb.append(d.aiCoreId != null ? d.aiCoreId : "").append('|');
        sb.append(Math.max(1, d.level)).append('|');
        Collections.sort(skills);
        for (String sk : skills) sb.append(sk).append(',');
        return sb.toString();
    }

    private static boolean hasOfficerRef(FleetDataAPI fd, PersonAPI p) {
        if (fd == null || p == null) return false;
        for (OfficerDataAPI od : fd.getOfficersCopy()) {
            if (od != null && od.getPerson() == p) return true;
        }
        return false;
    }

    private void applyCoopRoster(SectorAPI sector, SameSaveState.CoopRosterData roster) {
        if (roster == null || roster.rosterVersion < lastRosterVersion) return;
        if (initializedRoster && !roster.forceTeleport && System.nanoTime() < suppressRosterApplyUntilNs) {
            lastRosterVersion = roster.rosterVersion;
            return;
        }
        boolean wasInitialized = initializedRoster;
        lastRosterVersion = roster.rosterVersion;
        if (wasInitialized) {
            suppressRosterPushUntilNs = System.nanoTime() + 1_200_000_000L;
        }
        CampaignFleetAPI pf = sector.getPlayerFleet();
        if (pf == null || pf.getFleetData() == null) return;

        FleetDataAPI fd = pf.getFleetData();
        CargoAPI cargo = pf.getCargo();
        CampaignUIAPI ui = sector.getCampaignUI();

        if (roster.hasTaskForce && roster.bundleBytes != null && roster.bundleBytes.length > 0) {
            CampaignBattleBundle bundle = null;
            try {
                bundle = CampaignBattleBundle.fromCompressedBytes(roster.bundleBytes);
            } catch (Exception ignored) {
            }
            Map<String, FleetMemberAPI> existingById = new LinkedHashMap<>();
            for (FleetMemberAPI old : fd.getMembersListCopy()) {
                if (old != null && old.getId() != null && !old.getId().isEmpty()) {
                    existingById.put(old.getId(), old);
                }
            }
            Set<String> keptIds = new LinkedHashSet<>();
            boolean rosterChanged = !wasInitialized;
            if (bundle != null && bundle.members != null) {
                for (CampaignBattleBundle.MemberData md : bundle.members) {
                    if (md == null) continue;
                    FleetMemberAPI ex = (md.memberId != null && !md.memberId.isEmpty())
                            ? existingById.get(md.memberId) : null;
                    boolean sameHull = ex != null && md.variant != null
                            && ex.getHullSpec() != null
                            && md.variant.hullId != null
                            && md.variant.hullId.equals(ex.getHullSpec().getHullId());
                    if (sameHull) {
                        keptIds.add(md.memberId);
                        ShipVariantAPI newVar = MemberCodec.rebuildVariant(md.variant);
                        if (newVar != null) {
                            ensureRefitSourceRecursive(newVar);
                            if (!variantSignature(ex.getVariant()).equals(variantSignature(newVar))) {
                                ex.setVariant(newVar, false, true);
                                rosterChanged = true;
                            } else if (ex.getVariant() != null) {
                                ensureRefitSourceRecursive(ex.getVariant());
                            }
                        }
                        if (md.shipName != null && !md.shipName.isEmpty()
                                && !md.shipName.equals(ex.getShipName())) {
                            ex.setShipName(md.shipName);
                            rosterChanged = true;
                        }
                        String targetPo = (md.personalityOverride != null && !md.personalityOverride.isEmpty())
                                ? md.personalityOverride : null;
                        String curPo = (ex.getPersonalityOverride() != null && !ex.getPersonalityOverride().isEmpty())
                                ? ex.getPersonalityOverride() : null;
                        if (targetPo == null ? curPo != null : !targetPo.equals(curPo)) {
                            ex.setPersonalityOverride(targetPo);
                            rosterChanged = true;
                        }
                        if (ex.isFlagship() != md.flagship) {
                            ex.setFlagship(md.flagship, false);
                            rosterChanged = true;
                        }
                        String targetCapSig = personDataSignature(md.captain);
                        String curCapSig = personSignature(ex.getCaptain());
                        if (!targetCapSig.equals(curCapSig)) {
                            if (md.captain == null) {
                                if (ex.getCaptain() != null && !ex.getCaptain().isPlayer()) {
                                    ex.setCaptain(null);
                                    rosterChanged = true;
                                }
                            } else {
                                PersonAPI cap = MemberCodec.rebuildPerson(md.captain);
                                if (cap != null) {
                                    if (!cap.isPlayer() && !hasOfficerRef(fd, cap)) {
                                        fd.addOfficer(cap);
                                    }
                                    ex.setCaptain(cap);
                                    rosterChanged = true;
                                }
                            }
                        }
                        if (ex.getStatus() != null) {
                            float targetHull = Math.max(0.01f, Math.min(1f, md.hullFraction));
                            if (Math.abs(ex.getStatus().getHullFraction() - targetHull) > 0.005f) {
                                ex.getStatus().setHullFraction(targetHull);
                            }
                        }
                        if (ex.getRepairTracker() != null) {
                            if (!wasInitialized || md.cr > 0.001f) {
                                if (ex.getRepairTracker().isMothballed()) {
                                    ex.getRepairTracker().setMothballed(false);
                                }
                                float targetCr = md.cr > 0.001f ? Math.min(1f, md.cr) : 0.7f;
                                if (Math.abs(ex.getRepairTracker().getCR() - targetCr) > 0.005f) {
                                    ex.getRepairTracker().setCR(targetCr);
                                }
                            }
                        }
                        ex.updateStats();
                    } else {
                        FleetMemberAPI rebuilt = MemberCodec.rebuildMember(md, sector.getPlayerPerson());
                        if (rebuilt == null) continue;
                        rebuilt.setOwner(0);
                        rebuilt.setAlly(false);
                        if (rebuilt.getVariant() != null) {
                            ensureRefitSourceRecursive(rebuilt.getVariant());
                        }
                        PersonAPI cap = rebuilt.getCaptain();
                        if (md.captain != null && cap != null && !cap.isPlayer() && !hasOfficerRef(fd, cap)) {
                            fd.addOfficer(cap);
                        }
                        fd.addFleetMember(rebuilt);
                        if (rebuilt.getId() != null && !rebuilt.getId().isEmpty()) {
                            keptIds.add(rebuilt.getId());
                        }
                        rosterChanged = true;
                    }
                }
            }
            int keptPresent = 0;
            for (FleetMemberAPI cur : fd.getMembersListCopy()) {
                if (cur != null && cur.getId() != null && keptIds.contains(cur.getId())) {
                    keptPresent++;
                }
            }
            if (keptPresent == 0) {
                FleetMemberAPI placeholder = addVisualMemberAndReturn(fd, "kite_original");
                if (placeholder != null && placeholder.getId() != null && !placeholder.getId().isEmpty()) {
                    keptIds.add(placeholder.getId());
                }
                rosterChanged = true;
            }
            for (FleetMemberAPI old : existingById.values()) {
                if (old != null && (old.getId() == null || !keptIds.contains(old.getId()))) {
                    fd.removeFleetMember(old);
                    rosterChanged = true;
                }
            }
            Set<PersonAPI> usedOfficers = new HashSet<>();
            for (FleetMemberAPI rem : fd.getMembersListCopy()) {
                if (rem != null && rem.getCaptain() != null) {
                    usedOfficers.add(rem.getCaptain());
                }
            }
            for (OfficerDataAPI od : new ArrayList<>(fd.getOfficersCopy())) {
                if (od != null && od.getPerson() != null
                        && !od.getPerson().isPlayer()
                        && !usedOfficers.contains(od.getPerson())) {
                    fd.removeOfficer(od.getPerson());
                }
            }
            fd.ensureHasFlagship();
            fd.syncIfNeeded();
            if (cargo != null) {
                if (!wasInitialized) {
                    restoreHotAlignCargoSnapshotIfFresh(sector, cargo);
                }
                syncSupplyFuelCrew(cargo, roster.supplies, roster.fuel, roster.crew);
                cargo.getCredits().set(roster.credits);
                lastSyncedCredits = roster.credits;
                if (marketOpen) {
                    creditsBeforeMarket = roster.credits;
                }
            }
            pf.setName(MpClientConfig.load().playerName + " 的特遣队");
            pf.setNoFactionInName(true);
            pf.forceSync();
            hasTaskForce = true;
            if (!initializedRoster || roster.forceTeleport) {
                movePlayerToLocation(sector, pf, roster.locationId, roster.hyperspace, roster.x, roster.y);
            }
            lastSyncedFleetSig = computeFleetSignature(fd);
            initializedRoster = true;
            if (ui != null && (!wasInitialized || rosterChanged)) {
                ui.addMessage("[SS-MP] 特遣队舰船与物资已由服务端同步到位（" + fd.getNumMembers() + " 艘）。", Color.CYAN);
            }
        } else {
            hasTaskForce = false;
            List<FleetMemberAPI> oldMembers = fd.getMembersListCopy();
            addVisualMember(fd, "kite_original");
            for (FleetMemberAPI old : oldMembers) {
                if (old != null) fd.removeFleetMember(old);
            }
            for (OfficerDataAPI od : new ArrayList<>(fd.getOfficersCopy())) {
                if (od != null && od.getPerson() != null && !od.getPerson().isPlayer()) {
                    fd.removeOfficer(od.getPerson());
                }
            }
            fd.ensureHasFlagship();
            fd.syncIfNeeded();
            if (cargo != null) {
                syncSupplyFuelCrew(cargo, 40f, 40f, 20);
                cargo.getCredits().set(roster.credits);
                lastSyncedCredits = roster.credits;
                if (marketOpen) {
                    creditsBeforeMarket = roster.credits;
                }
            }
            pf.setName("联机观测视角（待分船）");
            pf.setNoFactionInName(true);
            pf.forceSync();
            if (!initializedRoster || roster.forceTeleport) {
                movePlayerToLocation(sector, pf, roster.locationId, roster.hyperspace, roster.x, roster.y);
            }
            lastSyncedFleetSig = computeFleetSignature(fd);
            initializedRoster = true;
        }
    }

    private static void syncSupplyFuelCrew(CargoAPI cargo, float targetSupplies, float targetFuel, int targetCrew) {
        if (cargo == null) return;
        if (targetSupplies >= 0f) {
            float diff = targetSupplies - cargo.getSupplies();
            if (diff > 0.01f) cargo.addSupplies(diff);
            else if (diff < -0.01f) cargo.removeSupplies(Math.min(cargo.getSupplies(), -diff));
        }
        if (targetFuel >= 0f) {
            float diff = targetFuel - cargo.getFuel();
            if (diff > 0.01f) cargo.addFuel(diff);
            else if (diff < -0.01f) cargo.removeFuel(Math.min(cargo.getFuel(), -diff));
        }
        if (targetCrew >= 0) {
            int diff = targetCrew - cargo.getCrew();
            if (diff > 0) cargo.addCrew(diff);
            else if (diff < 0) cargo.removeCrew(Math.min(cargo.getCrew(), -diff));
        }
    }

    private static void movePlayerToLocation(
            SectorAPI sector, CampaignFleetAPI pf, String locationId, boolean hyperspace, float x, float y) {
        LocationAPI dest = resolveLocation(sector, locationId, hyperspace);
        if (dest == null) return;
        LocationAPI cur = pf.getContainingLocation();
        if (cur != dest) {
            if (cur != null) cur.removeEntity(pf);
            dest.addEntity(pf);
            sector.setCurrentLocation(dest);
        }
        pf.setLocation(x, y);
        pf.getVelocity().set(0f, 0f);
        pf.setMoveDestinationOverride(x, y);
        sweepStrayLocalFleets(dest, pf);
    }

    private static LocationAPI resolveLocation(SectorAPI sector, String locationId, boolean hyperspace) {
        if (sector == null) return null;
        if (hyperspace || "hyperspace".equals(locationId)) return sector.getHyperspace();
        if (locationId == null || locationId.isEmpty()) return null;
        for (StarSystemAPI sys : sector.getStarSystems()) {
            if (sys != null && locationId.equals(sys.getId())) return sys;
        }
        return null;
    }

    static boolean syncCampaignClock(SectorAPI sector, ShadowCampaignState.ShadowTickData tick) {
        if (sector == null || tick == null || tick.clockTimestamp == 0L || sector.getClock() == null) return false;
        GregorianCalendar cal = sector.getClock().getCal();
        if (cal == null) return false;
        long diffMs = tick.clockTimestamp - cal.getTimeInMillis();
        long thresholdMs = tick.clockPaused ? 600_000L : 1_800_000L;
        if (Math.abs(diffMs) >= thresholdMs) {
            cal.setTimeInMillis(tick.clockTimestamp);
            return true;
        }
        return false;
    }

    private static boolean locationMatchesSystem(LocationAPI loc, ShadowCampaignState.ShadowSystemData sysData) {
        if (loc == null || sysData == null) return false;
        if (sysData.hyperspace || "hyperspace".equals(sysData.locationId)) {
            return loc.isHyperspace();
        }
        return loc.getId() != null && loc.getId().equals(sysData.locationId);
    }

    private static void applySameSaveOrbits(LocationAPI loc, ShadowCampaignState.ShadowSystemData sysData) {
        if (loc == null || sysData == null || sysData.bodies.isEmpty()) return;
        boolean updatedAny = false;
        for (ShadowCampaignState.BodyEntry b : sysData.bodies) {
            if (b == null || b.id == null || b.id.isEmpty()) continue;
            SectorEntityToken e = loc.getEntityById(b.id);
            if (e == null) continue;
            if (e.getOrbit() != null && b.radius > 0f && e.getCircularOrbitRadius() > 0f) {
                if (Math.abs(shortestAngleDiff(e.getCircularOrbitAngle(), b.angle)) > 0.15f) {
                    e.setCircularOrbitAngle(b.angle);
                    updatedAny = true;
                }
            } else if (e.getOrbit() == null) {
                float dx = b.x - e.getLocation().x;
                float dy = b.y - e.getLocation().y;
                if (dx * dx + dy * dy > 4f) {
                    e.setLocation(b.x, b.y);
                    updatedAny = true;
                }
            }
        }
        if (updatedAny) {
            loc.updateAllOrbits();
        }
    }

    private void applyTick(SectorAPI sector, CampaignFleetAPI pf, ShadowCampaignState.ShadowTickData tick, boolean localUiBlocking) {
        lastTick = tick;
        if (syncCampaignClock(sector, tick)) {
            suppressCreditOverwriteUntilNs = Math.max(suppressCreditOverwriteUntilNs, System.nanoTime() + 1_000_000_000L);
        }
        if (!localUiBlocking) {
            sector.setPaused(tick.clockPaused);
        }

        CargoAPI cargo = pf.getCargo();
        if (cargo != null && !marketOpen && System.nanoTime() >= suppressCreditOverwriteUntilNs) {
            float localCredits = cargo.getCredits().get();
            if (Math.abs(localCredits - tick.credits) > 0.5f) {
                cargo.getCredits().set(tick.credits);
                pf.forceSync();
            }
            lastSyncedCredits = tick.credits;
        }

        if (!locationMatchesTick(pf.getContainingLocation()) || tick.locationSeq != syncedLocationSeq) {
            return;
        }

        Set<String> activeReplicaIds = new HashSet<>();
        for (ShadowCampaignState.FleetEntry fe : tick.fleets) {
            if (fe.role == ShadowCampaignState.ROLE_SELF) continue;
            activeReplicaIds.add(fe.id);
            updateReplicaFleet(sector, pf.getContainingLocation(), fe);
        }

        Iterator<Map.Entry<String, CampaignFleetAPI>> it = replicaFleets.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, CampaignFleetAPI> entry = it.next();
            if (!activeReplicaIds.contains(entry.getKey())) {
                CampaignFleetAPI rf = entry.getValue();
                if (rf != null && rf.getContainingLocation() != null) {
                    rf.getContainingLocation().removeEntity(rf);
                }
                replicaPoses.remove(entry.getKey());
                replicaHullSigs.remove(entry.getKey());
                replicaDisplayNames.remove(entry.getKey());
                replicaAbilityFlags.remove(entry.getKey());
                it.remove();
            }
        }
    }

    private boolean locationMatchesTick(LocationAPI loc) {
        if (loc == null || syncedLocationSeq < 0) return false;
        if ("hyperspace".equals(syncedLocationId)) return loc.isHyperspace();
        return loc.getId() != null && loc.getId().equals(syncedLocationId);
    }

    private void updateReplicaFleet(SectorAPI sector, LocationAPI loc, ShadowCampaignState.FleetEntry fe) {
        if (loc == null) return;
        CampaignFleetAPI rf = replicaFleets.get(fe.id);
        if (rf == null || rf.getContainingLocation() != loc) {
            String faction = (fe.factionId != null && !fe.factionId.isEmpty() && sector.getFaction(fe.factionId) != null)
                    ? fe.factionId : Factions.INDEPENDENT;
            rf = Global.getFactory().createEmptyFleet(faction, fe.name, false);
            rf.addTag(TAG_SAME_SAVE_REPLICA);
            rf.setNoFactionInName(true);
            rf.setDoNotAdvanceAI(true);
            rf.setNoAutoDespawn(true);
            rf.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
            rf.getMemoryWithoutUpdate().set(MEM_REPLICA_HOST_ID, fe.id);
            rf.getMemoryWithoutUpdate().set(MEM_REPLICA_ROLE, (int) fe.role);
            rf.getMemoryWithoutUpdate().set(MEM_REPLICA_HOSTILE, fe.hostile != 0);
            loc.addEntity(rf);
            initReplicaVisibility(rf);
            rf.setLocation(fe.x, fe.y);
            rf.setFacing(fe.facing);
            replicaFleets.put(fe.id, rf);
            replicaPoses.put(fe.id, new PoseTarget());
            replicaHullSigs.remove(fe.id);
            replicaDisplayNames.remove(fe.id);
            replicaAbilityFlags.remove(fe.id);
        } else {
            rf.getMemoryWithoutUpdate().set(MEM_REPLICA_ROLE, (int) fe.role);
            rf.getMemoryWithoutUpdate().set(MEM_REPLICA_HOSTILE, fe.hostile != 0);
        }

        String sig = String.join(",", fe.hullIds);
        if (!sig.equals(replicaHullSigs.get(fe.id))) {
            syncReplicaVisualHulls(rf, fe.hullIds);
            replicaHullSigs.put(fe.id, sig);
            initReplicaVisibility(rf);
        }

        String displayName;
        if (fe.role == ShadowCampaignState.ROLE_NPC && fe.hostile != 0 && !fe.name.startsWith("[敌对]")) {
            displayName = "[敌对] " + fe.name;
        } else {
            displayName = fe.name;
        }
        if (!displayName.equals(replicaDisplayNames.get(fe.id))) {
            rf.setName(displayName);
            replicaDisplayNames.put(fe.id, displayName);
        }

        Byte prevFlags = replicaAbilityFlags.get(fe.id);
        if (prevFlags == null || prevFlags.byteValue() != fe.abilityFlags) {
            applyVisualAbilityFlags(rf, fe.abilityFlags);
            replicaAbilityFlags.put(fe.id, fe.abilityFlags);
        }

        PoseTarget target = replicaPoses.get(fe.id);
        target.x = fe.x;
        target.y = fe.y;
        target.vx = fe.vx;
        target.vy = fe.vy;
        target.facing = fe.facing;
        target.predictedX = fe.x;
        target.predictedY = fe.y;
        target.extrapTime = 0f;
        if (!target.snapped) {
            rf.setLocation(fe.x, fe.y);
            rf.setFacing(fe.facing);
            target.snapped = true;
        }
    }

    private void interpolateReplicas(SectorAPI sector, CampaignFleetAPI pf, float dt) {
        if (pf == null || pf.getContainingLocation() == null) return;
        boolean clockPaused = sector.isPaused() || (lastTick != null && lastTick.clockPaused);
        float safeDt = Math.min(0.05f, Math.max(0.001f, dt));
        float stepDt = clockPaused ? 0f : safeDt;
        float posAlpha = 1f - (float) Math.exp(-safeDt * 14f);
        float rotAlpha = 1f - (float) Math.exp(-safeDt * 16f);

        for (Map.Entry<String, CampaignFleetAPI> entry : replicaFleets.entrySet()) {
            CampaignFleetAPI rf = entry.getValue();
            if (rf == null || rf.getContainingLocation() != pf.getContainingLocation()) continue;
            maintainReplicaVisibility(rf);
            PoseTarget pose = replicaPoses.get(entry.getKey());
            if (pose != null && pose.snapped) {
                stepFleetPose(rf, pose, stepDt, posAlpha, rotAlpha, clockPaused);
            }
        }
    }

    private static void sendSelfPose(CampaignFleetAPI pf, MpClientNetwork net) {
        LocationAPI loc = pf.getContainingLocation();
        if (loc == null) return;
        SameSaveState.CoopPoseData pose = new SameSaveState.CoopPoseData();
        pose.hyperspace = loc.isHyperspace();
        pose.locationId = loc.getId() != null ? loc.getId() : (pose.hyperspace ? "hyperspace" : "");
        pose.x = pf.getLocation().x;
        pose.y = pf.getLocation().y;
        pose.vx = pf.getVelocity().x;
        pose.vy = pf.getVelocity().y;
        pose.facing = pf.getFacing();
        pose.abilityFlags = captureLocalAbilityFlags(pf);
        pose.moving = Math.hypot(pose.vx, pose.vy) > 15.0;
        net.sendCoopPose(pose);
    }

    private void clearReplicaFleets() {
        for (CampaignFleetAPI rf : replicaFleets.values()) {
            if (rf != null && rf.getContainingLocation() != null) {
                rf.getContainingLocation().removeEntity(rf);
            }
        }
        replicaFleets.clear();
        replicaPoses.clear();
        replicaHullSigs.clear();
        replicaDisplayNames.clear();
        replicaAbilityFlags.clear();
    }

    private static void syncReplicaVisualHulls(CampaignFleetAPI fleet, List<String> hullIds) {
        FleetDataAPI fd = fleet.getFleetData();
        for (FleetMemberAPI old : fd.getMembersListCopy()) {
            fd.removeFleetMember(old);
        }
        if (hullIds != null) {
            for (String hullId : hullIds) {
                addVisualMember(fd, hullId);
            }
        }
        if (fd.getNumMembers() == 0) {
            addVisualMember(fd, "kite_original");
        }
        fd.ensureHasFlagship();
        fd.syncIfNeeded();
        CargoAPI cargo = fleet.getCargo();
        if (cargo != null) {
            int needCrew = (int) Math.ceil(fd.getMinCrew()) + 20;
            if (cargo.getCrew() < needCrew) cargo.addCrew(needCrew - cargo.getCrew());
            if (cargo.getSupplies() < 100f) cargo.addSupplies(100f - cargo.getSupplies());
            if (cargo.getFuel() < 100f) cargo.addFuel(100f - cargo.getFuel());
        }
        for (FleetMemberAPI m : fd.getMembersListCopy()) {
            makeMemberCombatReady(m);
        }
        fd.syncIfNeeded();
        fleet.forceSync();
    }

    private static void addVisualMember(FleetDataAPI fd, String hullId) {
        addVisualMemberAndReturn(fd, hullId);
    }

    private static FleetMemberAPI addVisualMemberAndReturn(FleetDataAPI fd, String hullId) {
        if (hullId == null || hullId.isEmpty()) return null;
        ShipHullSpecAPI spec = Global.getSettings().getHullSpec(hullId);
        if (spec == null) return null;
        FleetMemberAPI member;
        List<String> variants = Global.getSettings().getHullIdToVariantListMap().getList(hullId);
        if (variants != null && !variants.isEmpty()) {
            ShipVariantAPI base = Global.getSettings().getVariant(variants.get(0));
            if (base != null) {
                ShipVariantAPI clone = base.clone();
                ensureRefitSourceRecursive(clone);
                member = Global.getSettings().createFleetMember(FleetMemberType.SHIP, clone);
            } else {
                ShipVariantAPI empty = Global.getSettings().createEmptyVariant(hullId + "_Hull", spec);
                ensureRefitSourceRecursive(empty);
                member = Global.getSettings().createFleetMember(FleetMemberType.SHIP, empty);
            }
        } else {
            ShipVariantAPI empty = Global.getSettings().createEmptyVariant(hullId + "_Hull", spec);
            ensureRefitSourceRecursive(empty);
            member = Global.getSettings().createFleetMember(FleetMemberType.SHIP, empty);
        }
        if (member != null) {
            makeMemberCombatReady(member);
            fd.addFleetMember(member);
        }
        return member;
    }

    private static void makeMemberCombatReady(FleetMemberAPI member) {
        if (member == null) return;
        if (member.getRepairTracker() != null) {
            member.getRepairTracker().setMothballed(false);
            float targetCr = Math.max(0.7f, member.getRepairTracker().getMaxCR());
            member.getRepairTracker().setCR(targetCr);
        }
        if (member.getStatus() != null) {
            member.getStatus().repairFully();
        }
        member.updateStats();
    }

    private static void initReplicaVisibility(CampaignFleetAPI rf) {
        if (rf == null) return;
        rf.setHidden(false);
        rf.setForceNoSensorProfileUpdate(true);
        rf.setSensorProfile(null);
        rf.forceSensorFaderBrightness(1f);
        rf.forceSensorContactFaderBrightness(1f);
    }

    private static void maintainReplicaVisibility(CampaignFleetAPI rf) {
        if (rf == null) return;
        if (rf.isHidden() || rf.hasSensorProfile()
                || rf.getSensorFaderBrightness() < 0.99f
                || rf.getSensorContactFaderBrightness() < 0.99f) {
            initReplicaVisibility(rf);
        }
    }

    private static byte captureLocalAbilityFlags(CampaignFleetAPI fleet) {
        byte f = 0;
        if (isLocalAbilityOn(fleet, Abilities.SUSTAINED_BURN)) f |= ShadowCampaignState.ABILITY_SUSTAINED_BURN;
        if (isLocalAbilityOn(fleet, Abilities.EMERGENCY_BURN)) f |= ShadowCampaignState.ABILITY_EMERGENCY_BURN;
        if (isLocalAbilityOn(fleet, Abilities.GO_DARK)) f |= ShadowCampaignState.ABILITY_GO_DARK;
        if (isLocalAbilityOn(fleet, Abilities.SENSOR_BURST)) f |= ShadowCampaignState.ABILITY_SENSOR_BURST;
        if (fleet.isTransponderOn()) f |= ShadowCampaignState.ABILITY_TRANSPONDER;
        return f;
    }

    private static boolean isLocalAbilityOn(CampaignFleetAPI fleet, String id) {
        AbilityPlugin a = fleet.getAbility(id);
        return a != null && a.isActiveOrInProgress();
    }

    private static void applyVisualAbilityFlags(CampaignFleetAPI fleet, byte flags) {
        fleet.setTransponderOn((flags & ShadowCampaignState.ABILITY_TRANSPONDER) != 0);
        boolean sustained = (flags & ShadowCampaignState.ABILITY_SUSTAINED_BURN) != 0;
        boolean emergency = (flags & ShadowCampaignState.ABILITY_EMERGENCY_BURN) != 0;
        boolean goDark = (flags & ShadowCampaignState.ABILITY_GO_DARK) != 0;
        boolean sensor = (flags & ShadowCampaignState.ABILITY_SENSOR_BURST) != 0;
        if (!sustained) setAbilityVisual(fleet, Abilities.SUSTAINED_BURN, false);
        if (!emergency) setAbilityVisual(fleet, Abilities.EMERGENCY_BURN, false);
        if (!goDark) setAbilityVisual(fleet, Abilities.GO_DARK, false);
        if (!sensor) setAbilityVisual(fleet, Abilities.SENSOR_BURST, false);
        if (sustained) setAbilityVisual(fleet, Abilities.SUSTAINED_BURN, true);
        if (emergency) setAbilityVisual(fleet, Abilities.EMERGENCY_BURN, true);
        if (goDark) setAbilityVisual(fleet, Abilities.GO_DARK, true);
        if (sensor) setAbilityVisual(fleet, Abilities.SENSOR_BURST, true);
    }

    private static void setAbilityVisual(CampaignFleetAPI fleet, String id, boolean active) {
        AbilityPlugin a = fleet.getAbility(id);
        if (a == null) {
            fleet.addAbility(id);
            a = fleet.getAbility(id);
        }
        if (a == null) return;
        if (active && !a.isActiveOrInProgress()) {
            if (fleet.getCargo() != null && fleet.getCargo().getFuel() < 20f) {
                fleet.getCargo().addFuel(100f);
            }
            if (a.isUsable() || Abilities.EMERGENCY_BURN.equals(id)) {
                a.activate();
            }
        } else if (!active && a.isActive()) {
            a.deactivate();
        }
    }

    private static float shortestAngleDiff(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg) % 360f;
        if (diff > 180f) diff -= 360f;
        if (diff < -180f) diff += 360f;
        return diff;
    }

    private static void stepFleetPose(CampaignFleetAPI fleet, PoseTarget target,
                                      float stepDt, float posAlpha, float rotAlpha, boolean clockPaused) {
        if (!clockPaused && stepDt > 0f && target.extrapTime < 0.16f) {
            float advanceDt = Math.min(stepDt, 0.16f - target.extrapTime);
            target.predictedX += target.vx * advanceDt;
            target.predictedY += target.vy * advanceDt;
            target.extrapTime += advanceDt;
        }
        float dx = target.predictedX - fleet.getLocation().x;
        float dy = target.predictedY - fleet.getLocation().y;
        if (dx * dx + dy * dy > 1400f * 1400f) {
            fleet.setLocation(target.predictedX, target.predictedY);
        } else {
            fleet.setLocation(fleet.getLocation().x + dx * posAlpha, fleet.getLocation().y + dy * posAlpha);
        }

        float speed = (float) Math.hypot(target.vx, target.vy);
        if (!clockPaused && speed > 15f) {
            fleet.setVelocity(target.vx, target.vy);
            float ux = target.vx / speed;
            float uy = target.vy / speed;
            float destX = fleet.getLocation().x + ux * 2000f;
            float destY = fleet.getLocation().y + uy * 2000f;
            fleet.setMoveDestination(destX, destY);
            fleet.setMoveDestinationOverride(destX, destY);
        } else {
            float fx = fleet.getLocation().x;
            float fy = fleet.getLocation().y;
            fleet.setMoveDestination(fx, fy);
            fleet.setMoveDestinationOverride(fx, fy);
            if (speed <= 15f) {
                fleet.setVelocity(0f, 0f);
            } else {
                fleet.setVelocity(target.vx, target.vy);
            }
        }

        float curFacing = fleet.getFacing();
        float angDiff = shortestAngleDiff(curFacing, target.facing);
        if (Math.abs(angDiff) <= 0.25f) {
            fleet.setFacing(target.facing);
        } else {
            fleet.setFacing(curFacing + angDiff * rotAlpha);
        }
    }
}
