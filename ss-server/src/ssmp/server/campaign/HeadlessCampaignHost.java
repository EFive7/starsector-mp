package ssmp.server.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.SubmarketPlugin;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateIntel;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.util.Misc;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.util.vector.Vector2f;
import ssmp.combat.MemberCodec;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.EconSyncState;
import ssmp.protocol.FactionRelState;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;
import ssmp.server.LocalCampaignHost;
import ssmp.server.ServerConfig;
import ssmp.server.ServerNetworkManager;

public final class HeadlessCampaignHost implements LocalCampaignHost {
    private static final String TAG_TASK_FORCE = "ssmp_taskforce";
    private static final String TAG_PLAYER_PREFIX = "ssmp_tf_";
    private static final String TAG_NAME_PREFIX = "ssmp_tf_name_";
    private static final String PERSIST_PROFILES_KEY = "ssmp_v3_profiles";

    private static final class PlayerSlot {
        int playerId;
        String playerName = "";
        CampaignFleetAPI fleet;
        float credits;
        int battles;
        int wins;
        int locationSeq;
        String lastLocationId;
        boolean sameSaveMode = false;
        int rosterVersion = 0;
        int lastFriendRosterVersion = 0;
        boolean rosterDirty = false;
        boolean rosterForceTeleport = false;
        byte lastRemoteAbilityFlags = 0;
        long lastOrbitSyncNs = 0L;
        long suppressFriendRosterUntilMs = 0L;
        long missionRewardWindowMs = 0L;
        int missionRewardCount = 0;
        long lastRespawnMs = 0L;
        boolean pendingRespawnNotice = false;
    }

    private static final class ServerBounty {
        int bountyId;
        String fleetId = "";
        String targetName = "";
        String factionId = "";
        String issuerFactionId = Factions.INDEPENDENT;
        String locationId = "";
        String locationName = "";
        boolean hyperspace = false;
        float x;
        float y;
        int shipCount;
        float totalDp;
        int rewardCredits;
        final Set<String> acceptedByPlayers = new LinkedHashSet<>();
        long createdAtMs;
    }

    private static final class ActiveDetachedEncounter {
        int encounterId;
        int initiatorPlayerId;
        String initiatorName = "";
        String enemyName = "";
        String title = "";
        boolean onWorker = false;
        int workerPort = 0;
        boolean inviteSent = false;
        CampaignFleetAPI taskForce;
        CampaignFleetAPI enemyFleet;
        boolean enemyPrevDoNotAdvanceAI;
        boolean enemyPrevIgnores;
        boolean enemyPrevIgnoredBy;
        final Map<Integer, FleetMemberAPI> teamAMembersByShipId = new LinkedHashMap<>();
        final Map<Integer, FleetMemberAPI> teamBMembersByShipId = new LinkedHashMap<>();
        final List<FleetMemberAPI> baseTeamAMembers = new ArrayList<>();
        final List<FleetMemberAPI> baseTeamBMembers = new ArrayList<>();
        final Set<String> participantNames = new LinkedHashSet<>();
    }

    private final ServerConfig config;
    private final ServerNetworkManager net;
    private final HeadlessCampaignEngine engine;
    private final BattleWorkerManager workerManager;
    private final Map<Integer, PlayerSlot> slots = new LinkedHashMap<>();
    private final Map<String, Long> enemyCooldownUntilMs = new HashMap<>();
    private final Map<String, Map<String, Float>> lastMarketStockpiles = new HashMap<>();
    private final Map<String, Float> lastFactionRels = new HashMap<>();

    private final Map<Integer, ActiveDetachedEncounter> activeEncounters = new LinkedHashMap<>();
    private int nextEncounterId = 100;
    private final Map<Integer, ServerBounty> activeBounties = new LinkedHashMap<>();
    private final Set<String> completedBountyFleetIds = new LinkedHashSet<>();
    private int nextBountyId = 1;
    private int nextStarterShipSeq = 1;
    private long lastBountyRefreshMs = 0L;
    private long lastPlayerBountyForceRefreshMs = 0L;
    private boolean serverGatesActive = false;
    private boolean allGatesUnlocked = false;
    private final Set<String> serverScannedGateIds = new LinkedHashSet<>();
    private int econSyncSeq = 0;
    private int relSyncSeq = 0;
    private String lastWorldFp = "";
    private String lastPublishedHardFp = "";
    private boolean pendingHardDriftPublish = false;
    private float campaignAccumDt = 0f;
    private long lastTickBroadcastNs = 0L;
    private long lastEconSyncNs = 0L;
    private long lastRelSyncNs = 0L;
    private long lastWorldFpNs = 0L;
    private long lastAutoDriftPublishMs = 0L;
    private long lastAutosaveMs = 0L;
    private long lastPersistTimeMs = 0L;
    private boolean allowAttackNeutral;

    public HeadlessCampaignHost(ServerConfig config, ServerNetworkManager net) {
        this.config = config;
        this.net = net;
        this.engine = new HeadlessCampaignEngine();
        this.workerManager = new BattleWorkerManager(config);
        this.allowAttackNeutral = config == null || config.campaignAllowAttackNeutral;
    }

    public synchronized boolean isAllowAttackNeutral() {
        return allowAttackNeutral;
    }

    public synchronized String setAllowAttackNeutral(boolean enabled) {
        this.allowAttackNeutral = enabled;
        if (config != null) {
            config.campaignAllowAttackNeutral = enabled;
        }
        if (isActive()) {
            ShadowCampaignState.ShadowCmd meta = new ShadowCampaignState.ShadowCmd();
            meta.cmdType = ShadowCampaignState.CMD_HOST_META;
            meta.fromPlayerId = 0;
            meta.paramByte = (byte) (config != null && config.campaignSharedWallet ? 2 : 3);
            meta.locationSeq = enabled ? 1 : 2;
            meta.targetEntityId = "";
            net.sendLocalShadowCmd(0, meta);
            sendBattleNotice(0, enabled
                    ? "[SS-MP] 服务端已开启：允许主动强攻友好/中立舰队。"
                    : "[SS-MP] 服务端已关闭：禁止主动攻击友好/中立舰队。");
        }
        return "[ss-server] Allow attack neutral/friendly fleets: " + (enabled ? "ON" : "OFF");
    }

    @Override
    public boolean isActive() {
        return engine.isActive();
    }

    public boolean isPaused() {
        return engine.isPaused();
    }

    public void setPaused(boolean paused) {
        engine.setPaused(paused);
    }

    public void setFastForward(boolean fastForward) {
        engine.setFastForward(fastForward);
    }

    public String getLoadedSaveName() {
        return engine.getLoadedSaveName();
    }

    public String getStatusSummary() {
        if (!isActive()) {
            return "Campaign: INACTIVE";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(engine.getStatusSummary()).append(" | OnlinePlayers=").append(slots.size());
        sb.append(" | ActiveBattles=").append(activeEncounters.size());
        sb.append(" | AttackNeutral=").append(allowAttackNeutral ? "ON" : "OFF");
        sb.append(" | ").append(workerManager.getStatusSummary());
        if (!activeEncounters.isEmpty()) {
            sb.append(" [");
            boolean first = true;
            for (ActiveDetachedEncounter enc : activeEncounters.values()) {
                if (!first) sb.append(", ");
                first = false;
                sb.append("#").append(enc.encounterId).append(":")
                        .append(enc.initiatorName).append(" vs ").append(enc.enemyName)
                        .append(enc.onWorker ? "@W:" + enc.workerPort : "@MAIN");
            }
            sb.append("]");
        }
        return sb.toString();
    }

    public synchronized void loadAndPublish(String saveDirName) throws IOException {
        abortAndUnfreezeAllEncounters();
        slots.clear();
        enemyCooldownUntilMs.clear();
        lastMarketStockpiles.clear();
        lastFactionRels.clear();
        lastWorldFp = "";
        lastPublishedHardFp = "";
        pendingHardDriftPublish = false;
        campaignAccumDt = 0f;

        File saveDir = engine.load(saveDirName);
        initGateStateOnLoad(engine.getSector());
        if (engine.wasNormalizedOnLoad()) {
            saveDir = engine.save(null);
        }
        HeadlessCampaignEngine.PackagedSave pkg = engine.packageSaveZip(saveDir);
        net.publishLocalStoredSave(pkg.zipBytes, pkg.fingerprint, pkg.seedString, config.campaignHostName);
        lastWorldFp = engine.computeWorldFingerprint();
        lastPublishedHardFp = extractHardFp(lastWorldFp);
        lastWorldFpNs = System.nanoTime();
        lastAutosaveMs = System.currentTimeMillis();
        lastAutoDriftPublishMs = lastAutosaveMs;
        lastPersistTimeMs = lastAutosaveMs;
        activeBounties.clear();
        completedBountyFleetIds.clear();
        lastPlayerBountyForceRefreshMs = 0L;
        refreshServerBounties(engine.getSector(), true);

        for (ServerNetworkManager.ClientSession c : net.getClientsSnapshot()) {
            if (c != null && !c.utilityOnly && c.shadowOnly) {
                if (net.getShadowSubscriberIds().contains(c.playerId)) {
                    onSubscriberJoin(c.playerId, c.playerName);
                }
            }
        }
        String gateLabel = allGatesUnlocked ? ("ALL:" + serverScannedGateIds.size()) : ("SYNC:" + serverScannedGateIds.size());
        System.out.println("[ss-server] Headless campaign loaded & published: " + saveDir.getName()
                + " (" + (pkg.zipBytes.length / 1024) + " KB, gates=" + gateLabel
                + ", seed=" + pkg.seedString + ", fp=" + lastWorldFp + ")");
    }

    public synchronized File saveAndPublish(String saveDirName) throws IOException {
        return saveAndPublish(saveDirName, true);
    }

    public synchronized File saveAndPublish(String saveDirName, boolean notifyClients) throws IOException {
        if (!isActive()) {
            throw new IllegalStateException("No active headless campaign");
        }
        flushAllProfilesToSector(engine.getSector());
        File outDir = engine.save(saveDirName);
        HeadlessCampaignEngine.PackagedSave pkg = engine.packageSaveZip(outDir);
        long nowMs = System.currentTimeMillis();
        net.refreshAllSessionHeartbeats(nowMs);
        lastAutosaveMs = nowMs;
        if (notifyClients) {
            int saveId = net.publishLocalStoredSave(pkg.zipBytes, pkg.fingerprint, pkg.seedString, config.campaignHostName);
            lastWorldFp = engine.computeWorldFingerprint();
            lastPublishedHardFp = extractHardFp(lastWorldFp);
            pendingHardDriftPublish = false;
            lastAutoDriftPublishMs = nowMs;
            System.out.println("[ss-server] Headless campaign saved & published (#" + saveId + "): "
                    + outDir.getName() + " (" + (pkg.zipBytes.length / 1024) + " KB)");
        } else {
            int saveId = net.updateLocalStoredSaveSilent(pkg.zipBytes, pkg.fingerprint, pkg.seedString, config.campaignHostName);
            System.out.println("[ss-server] Headless campaign autosaved silently (#" + saveId + "): "
                    + outDir.getName() + " (" + (pkg.zipBytes.length / 1024) + " KB)");
        }
        return outDir;
    }

    public synchronized String getPlayersSummary() {
        if (!isActive()) {
            return "Campaign: INACTIVE";
        }
        SectorAPI sector = engine.getSector();
        flushAllProfilesToSector(sector);
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        StringBuilder sb = new StringBuilder();
        sb.append("[ss-server] Campaign Players (sharedWallet=").append(config.campaignSharedWallet)
                .append(", online=").append(slots.size())
                .append(", profiles=").append(profiles.size()).append("):\n");
        Set<String> printed = new HashSet<>();
        for (PlayerSlot s : slots.values()) {
            printed.add(s.playerName);
            String locName = (s.fleet != null && s.fleet.getContainingLocation() != null)
                    ? s.fleet.getContainingLocation().getName() : "unknown";
            int ships = (s.fleet != null && s.fleet.getFleetData() != null)
                    ? s.fleet.getFleetData().getNumMembers() : 0;
            sb.append("  [ONLINE] ").append(s.playerName)
                    .append(" (#").append(s.playerId).append(")")
                    .append(" | credits=").append(Math.round(getEffectiveCredits(sector, s)))
                    .append(" | ships=").append(ships)
                    .append(" | loc=").append(locName)
                    .append(" | W/B=").append(s.wins).append("/").append(s.battles).append('\n');
        }
        for (Map.Entry<String, HashMap<String, Object>> e : profiles.entrySet()) {
            if (printed.contains(e.getKey())) continue;
            HashMap<String, Object> prof = e.getValue();
            float c = readFloat(prof, "credits", 0f);
            int w = readInt(prof, "wins", 0);
            int b = readInt(prof, "battles", 0);
            sb.append("  [OFFLINE] ").append(e.getKey())
                    .append(" | credits=").append(Math.round(c))
                    .append(" | W/B=").append(w).append("/").append(b).append('\n');
        }
        return sb.toString().trim();
    }

    public synchronized String getBattlesSummary() {
        if (!isActive()) {
            return "Campaign: INACTIVE";
        }
        if (activeEncounters.isEmpty()) {
            return "[ss-server] No active battles. (" + workerManager.getStatusSummary() + ")";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[ss-server] Active Battles (").append(activeEncounters.size())
                .append(", ").append(workerManager.getStatusSummary()).append("):\n");
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            sb.append("  #").append(enc.encounterId).append(": ")
                    .append(enc.initiatorName).append(" vs ").append(enc.enemyName)
                    .append(enc.onWorker ? (" @Worker:" + enc.workerPort) : " @MAIN")
                    .append('\n');
        }
        return sb.toString().trim();
    }

    public synchronized String respawnPlayerFleet(String playerName) {
        if (!isActive()) {
            return "[ss-server] No active headless campaign.";
        }
        String target = playerName != null ? playerName.trim() : "";
        if (target.isEmpty()) {
            return "[ss-server] Usage: campaign respawn <playerName>";
        }
        PlayerSlot matched = null;
        for (PlayerSlot s : slots.values()) {
            if (target.equalsIgnoreCase(s.playerName)) {
                matched = s;
                break;
            }
        }
        if (matched == null) {
            return "[ss-server] Online player not found: " + target;
        }
        ActiveDetachedEncounter owned = findEncounterByInitiator(matched.playerId);
        if (owned != null) {
            abortSingleEncounter(owned, true);
        }
        respawnEmergencyFleetForSlot(engine.getSector(), matched);
        sendBattleNotice(matched.playerId, "[SS-MP] 服务端已为你重建求生特遣队并送回安全集结点。");
        return "[ss-server] Respawned emergency fleet for " + matched.playerName;
    }

    public synchronized void broadcastAnnouncement(String msg) {
        if (!isActive() || msg == null) return;
        String clean = msg.trim();
        if (clean.isEmpty()) return;
        ShadowCampaignState.ShadowCmd chat = new ShadowCampaignState.ShadowCmd();
        chat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
        chat.paramByte = 2;
        chat.fromPlayerId = 0;
        chat.fromPlayerName = "公告";
        chat.targetEntityId = "[服务器公告] " + clean;
        net.sendLocalShadowCmd(0, chat);
        System.out.println("[ss-server] Announcement sent: " + clean);
    }

    private void initGateStateOnLoad(SectorAPI sector) {
        serverScannedGateIds.clear();
        serverGatesActive = false;
        allGatesUnlocked = false;
        if (sector == null) return;
        enableGateCapability(sector);
        GateEntityPlugin.GateData gateData = GateEntityPlugin.getGateData();
        for (LocationAPI loc : collectAllLocations(sector)) {
            if (loc == null || loc.getAllEntities() == null) continue;
            for (SectorEntityToken e : loc.getAllEntities()) {
                if (e == null) continue;
                boolean isGate = e.hasTag(Tags.GATE) || (e.getCustomPlugin() instanceof GateEntityPlugin);
                if (!isGate || e.getId() == null || e.getId().isEmpty()) continue;
                boolean scanned = GateEntityPlugin.isScanned(e)
                        || (gateData != null && gateData.scanned != null && gateData.scanned.contains(e));
                if (scanned) {
                    serverScannedGateIds.add(e.getId());
                }
            }
        }
        if (config.campaignUnlockAllGates) {
            unlockAllGates();
        }
    }

    private void enableGateCapability(SectorAPI sector) {
        if (sector == null) return;
        if (sector.getMemoryWithoutUpdate() != null) {
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.GATES_ACTIVE, true);
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.CAN_SCAN_GATES, true);
        }
        serverGatesActive = true;
    }

    private static SectorEntityToken findGateEntityById(SectorAPI sector, String gateId) {
        if (sector == null || gateId == null || gateId.isEmpty()) return null;
        for (LocationAPI loc : collectAllLocations(sector)) {
            if (loc == null) continue;
            SectorEntityToken tok = loc.getEntityById(gateId);
            if (tok != null && (tok.hasTag(Tags.GATE) || tok.getCustomPlugin() instanceof GateEntityPlugin)) {
                return tok;
            }
        }
        return null;
    }

    public synchronized String findGateSummary() {
        if (!isActive()) return "NONE";
        SectorAPI sector = engine.getSector();
        if (sector == null) return "NONE";
        List<LocationAPI> ordered = new ArrayList<>();
        if (sector.getStarSystems() != null) ordered.addAll(sector.getStarSystems());
        if (sector.getHyperspace() != null) ordered.add(sector.getHyperspace());
        String fallback = null;
        for (LocationAPI loc : ordered) {
            if (loc == null || loc.getAllEntities() == null) continue;
            for (SectorEntityToken e : loc.getAllEntities()) {
                if (e == null || e.getId() == null || e.getId().isEmpty()) continue;
                boolean isGate = e.hasTag(Tags.GATE) || (e.getCustomPlugin() instanceof GateEntityPlugin);
                if (!isGate) continue;
                String locName = loc.isHyperspace() ? "hyperspace" : (loc.getId() != null ? loc.getId() : "unknown");
                String line = "GATE|" + e.getId() + "|" + locName + "|" + (loc.isHyperspace() ? "1" : "0")
                        + "|" + Math.round(e.getLocation().x) + "|" + Math.round(e.getLocation().y);
                if (!serverScannedGateIds.contains(e.getId())) {
                    return line;
                }
                if (fallback == null) fallback = line;
            }
        }
        return fallback != null ? fallback : "NONE";
    }

    public synchronized int unlockAllGates() {
        if (!isActive()) return 0;
        SectorAPI sector = engine.getSector();
        if (sector == null) return 0;
        enableGateCapability(sector);
        allGatesUnlocked = true;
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
        int unlocked = 0;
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
                if (e.getId() != null && !e.getId().isEmpty()) {
                    serverScannedGateIds.add(e.getId());
                }
                if (sector.getIntelManager() != null && !knownIntelGates.contains(e)) {
                    sector.getIntelManager().addIntel(new GateIntel(e), true);
                    knownIntelGates.add(e);
                }
                unlocked++;
            }
        }
        if (sector.getMemoryWithoutUpdate() != null && gateData != null && gateData.scanned != null) {
            sector.getMemoryWithoutUpdate().set(GateEntityPlugin.NUM_GATES_SCANNED, gateData.scanned.size());
        }
        if (!slots.isEmpty()) {
            ShadowCampaignState.ShadowCmd allCmd = new ShadowCampaignState.ShadowCmd();
            allCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            allCmd.paramByte = 3;
            net.sendLocalShadowCmd(0, allCmd);
        }
        return unlocked;
    }

    private void syncGatesToPlayer(PlayerSlot slot) {
        if (slot == null) return;
        if (allGatesUnlocked) {
            ShadowCampaignState.ShadowCmd allCmd = new ShadowCampaignState.ShadowCmd();
            allCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            allCmd.paramByte = 3;
            net.sendLocalShadowCmd(slot.playerId, allCmd);
            return;
        }
        if (serverGatesActive) {
            ShadowCampaignState.ShadowCmd activeCmd = new ShadowCampaignState.ShadowCmd();
            activeCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            activeCmd.paramByte = 1;
            net.sendLocalShadowCmd(slot.playerId, activeCmd);
        }
        for (String gateId : serverScannedGateIds) {
            ShadowCampaignState.ShadowCmd gateCmd = new ShadowCampaignState.ShadowCmd();
            gateCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            gateCmd.paramByte = 2;
            gateCmd.targetEntityId = gateId;
            net.sendLocalShadowCmd(slot.playerId, gateCmd);
        }
    }

    private void handleGateSync(SectorAPI sector, PlayerSlot slot, ShadowCampaignState.ShadowCmd cmd) {
        if (sector == null || slot == null || cmd == null) return;
        if (cmd.paramByte == 1) {
            if (!serverGatesActive) {
                enableGateCapability(sector);
                ShadowCampaignState.ShadowCmd activeCmd = new ShadowCampaignState.ShadowCmd();
                activeCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
                activeCmd.paramByte = 1;
                activeCmd.fromPlayerId = slot.playerId;
                activeCmd.fromPlayerName = slot.playerName;
                net.sendLocalShadowCmd(0, activeCmd);
            }
            return;
        }
        if (cmd.paramByte == 2) {
            String gateId = cmd.targetEntityId != null ? cmd.targetEntityId.trim() : "";
            SectorEntityToken gate = findGateEntityById(sector, gateId);
            if (gate == null) return;
            if (slot.fleet == null || !slot.fleet.isAlive()
                    || slot.fleet.getContainingLocation() != gate.getContainingLocation()
                    || Misc.getDistance(slot.fleet.getLocation(), gate.getLocation()) > 2500f) {
                return;
            }
            enableGateCapability(sector);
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
            if (serverScannedGateIds.add(gateId)) {
                ShadowCampaignState.ShadowCmd syncCmd = new ShadowCampaignState.ShadowCmd();
                syncCmd.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
                syncCmd.paramByte = 2;
                syncCmd.fromPlayerId = slot.playerId;
                syncCmd.fromPlayerName = slot.playerName;
                syncCmd.targetEntityId = gateId;
                net.sendLocalShadowCmd(0, syncCmd);

                LocationAPI gLoc = gate.getContainingLocation();
                String locName = gLoc != null ? (gLoc.isHyperspace() ? "超空间" : gLoc.getName()) : "未知星域";
                ShadowCampaignState.ShadowCmd chat = new ShadowCampaignState.ShadowCmd();
                chat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
                chat.paramByte = 2;
                chat.fromPlayerName = "系统";
                chat.targetEntityId = slot.playerName + " 扫描激活了 " + locName + " 的星门，已全服共享！";
                net.sendLocalShadowCmd(0, chat);
            }
        }
    }

    public synchronized String adjustPlayerCredits(String playerName, float amount, boolean relative) {
        if (!isActive()) {
            return "[ss-server] No active headless campaign.";
        }
        String target = playerName != null ? playerName.trim() : "";
        if (target.isEmpty() || !Float.isFinite(amount)) {
            return "[ss-server] Usage: campaign credits <playerName> <amount|+delta|-delta>";
        }
        SectorAPI sector = engine.getSector();
        if (config.campaignSharedWallet) {
            CampaignFleetAPI anchor = sector.getPlayerFleet();
            if (anchor == null || anchor.getCargo() == null) {
                return "[ss-server] Anchor fleet unavailable.";
            }
            float cur = anchor.getCargo().getCredits().get();
            float next = Math.max(0f, relative ? (cur + amount) : amount);
            anchor.getCargo().getCredits().set(next);
            anchor.forceSync();
            return "[ss-server] Shared wallet credits updated: " + Math.round(next) + " C";
        }
        PlayerSlot onlineSlot = null;
        for (PlayerSlot s : slots.values()) {
            if (target.equalsIgnoreCase(s.playerName)) {
                onlineSlot = s;
                break;
            }
        }
        if (onlineSlot != null) {
            float cur = onlineSlot.credits;
            float next = Math.max(0f, relative ? (cur + amount) : amount);
            onlineSlot.credits = next;
            saveSlotProfile(sector, onlineSlot);
            return "[ss-server] " + onlineSlot.playerName + " credits -> " + Math.round(next) + " C";
        }
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        String matchedKey = null;
        for (String key : profiles.keySet()) {
            if (target.equalsIgnoreCase(key)) {
                matchedKey = key;
                break;
            }
        }
        if (matchedKey == null) {
            return "[ss-server] Profile not found for offline player: " + target;
        }
        HashMap<String, Object> prof = profiles.get(matchedKey);
        float cur = readFloat(prof, "credits", defaultStartingCredits(sector));
        float next = Math.max(0f, relative ? (cur + amount) : amount);
        prof.put("credits", Float.valueOf(next));
        return "[ss-server] " + matchedKey + " (offline profile) credits -> " + Math.round(next) + " C";
    }

    public synchronized String findHostileFleetSummary() {
        return findHostileFleetSummary(1);
    }

    public synchronized String findHostileFleetSummary(int maxResults) {
        if (!isActive()) {
            return "NONE";
        }
        int limit = Math.max(1, maxResults);
        SectorAPI sector = engine.getSector();
        FactionAPI playerFaction = sector.getFaction(Factions.PLAYER);
        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        List<LocationAPI> ordered = new ArrayList<>();
        if (sector.getStarSystems() != null) ordered.addAll(sector.getStarSystems());
        if (sector.getHyperspace() != null) ordered.add(sector.getHyperspace());
        List<String> results = new ArrayList<>();
        List<CampaignFleetAPI> stationFallbacks = new ArrayList<>();
        for (LocationAPI loc : ordered) {
            if (loc == null || loc.getFleets() == null) continue;
            for (CampaignFleetAPI f : loc.getFleets()) {
                if (f == null || !f.isAlive() || f.isHidden() || f == hostFleet
                        || f.hasTag(TAG_TASK_FORCE) || f.getBattle() != null
                        || findEncounterByEnemy(f) != null) {
                    continue;
                }
                boolean hostile = (playerFaction != null && f.getFaction() != null)
                        ? playerFaction.isHostileTo(f.getFaction())
                        : (hostFleet != null && f.isHostileTo(hostFleet));
                if (!hostile || selectCombatMembers(f).isEmpty()) continue;
                if (!f.isStationMode()) {
                    results.add(formatHostileSummary(loc, f));
                    if (results.size() >= limit) {
                        return String.join("\n", results);
                    }
                } else {
                    stationFallbacks.add(f);
                }
            }
        }
        for (CampaignFleetAPI st : stationFallbacks) {
            results.add(formatHostileSummary(st.getContainingLocation(), st));
            if (results.size() >= limit) break;
        }
        return results.isEmpty() ? "NONE" : String.join("\n", results);
    }

    private static String formatHostileSummary(LocationAPI loc, CampaignFleetAPI f) {
        boolean hyper = loc != null && loc.isHyperspace();
        String locId = hyper ? "hyperspace" : (loc != null && loc.getId() != null ? loc.getId() : "unknown");
        String fid = f.getId() != null ? f.getId() : "";
        String name = f.getName() != null ? f.getName() : "Hostile";
        float x = f.getLocation() != null ? f.getLocation().x : 0f;
        float y = f.getLocation() != null ? f.getLocation().y : 0f;
        return "HOSTILE|" + locId + "|" + (hyper ? "1" : "0") + "|" + fid + "|" + x + "|" + y + "|" + name;
    }

    public synchronized void unload() {
        abortAndUnfreezeAllEncounters();
        slots.clear();
        activeBounties.clear();
        completedBountyFleetIds.clear();
        serverScannedGateIds.clear();
        serverGatesActive = false;
        allGatesUnlocked = false;
        enemyCooldownUntilMs.clear();
        lastMarketStockpiles.clear();
        lastFactionRels.clear();
        lastWorldFp = "";
        lastPublishedHardFp = "";
        pendingHardDriftPublish = false;
        lastAutoDriftPublishMs = 0L;
        engine.unload();
        System.out.println("[ss-server] Headless campaign unloaded.");
    }

    public synchronized void shutdown() {
        unload();
        workerManager.shutdownAll();
    }

    @Override
    public synchronized int resolveBattleWorkerPort(int requestedEncounterId, String cleanPlayerName) {
        if (requestedEncounterId > 0) {
            ActiveDetachedEncounter enc = activeEncounters.get(requestedEncounterId);
            if (enc != null) {
                return enc.onWorker ? enc.workerPort : 0;
            }
            return workerManager.resolvePortForEncounter(requestedEncounterId);
        }
        if (cleanPlayerName != null && !cleanPlayerName.isEmpty()) {
            for (ActiveDetachedEncounter enc : activeEncounters.values()) {
                if (enc.onWorker && (cleanPlayerName.equalsIgnoreCase(enc.initiatorName)
                        || enc.participantNames.contains(cleanPlayerName.toLowerCase()))) {
                    return enc.workerPort;
                }
            }
            return workerManager.resolvePortForInitiator(cleanPlayerName);
        }
        return 0;
    }

    @Override
    public synchronized void onBattleParticipantProxy(int encounterId, String cleanPlayerName) {
        if (encounterId <= 0 || cleanPlayerName == null || cleanPlayerName.trim().isEmpty()) return;
        String key = cleanPlayerName.trim().toLowerCase();
        ActiveDetachedEncounter enc = activeEncounters.get(encounterId);
        if (enc != null) {
            enc.participantNames.add(key);
        }
        workerManager.recordParticipant(encounterId, cleanPlayerName);
    }

    @Override
    public synchronized void onSubscriberJoin(int playerId, String playerName) {
        if (!isActive() || playerId <= 0) return;
        SectorAPI sector = engine.getSector();
        if (sector == null) return;

        PlayerSlot slot = slots.get(playerId);
        if (slot == null) {
            slot = new PlayerSlot();
            slot.playerId = playerId;
            slot.playerName = (playerName != null && !playerName.trim().isEmpty())
                    ? playerName.trim() : ("Pilot" + playerId);
            slots.put(playerId, slot);
        } else if (playerName != null && !playerName.trim().isEmpty()) {
            slot.playerName = playerName.trim();
        }
        slot.lastLocationId = null;
        slot.lastOrbitSyncNs = 0L;
        loadOrInitSlotProfile(sector, slot);
        ensureStarterFleetForSlot(sector, slot);

        ShadowCampaignState.ShadowCmd meta = new ShadowCampaignState.ShadowCmd();
        meta.cmdType = ShadowCampaignState.CMD_HOST_META;
        meta.fromPlayerId = slot.playerId;
        meta.paramByte = (byte) (config.campaignSharedWallet ? 2 : 3);
        meta.locationSeq = allowAttackNeutral ? 1 : 2;
        meta.targetEntityId = safeSeedString(sector);
        net.sendLocalShadowCmd(slot.playerId, meta);
        syncBountiesToPlayer(sector, slot);
        syncGatesToPlayer(slot);

        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.onWorker && enc.inviteSent) {
                ShadowCampaignState.ShadowCmd invite = new ShadowCampaignState.ShadowCmd();
                invite.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
                invite.paramByte = (byte) (slot.playerId == enc.initiatorPlayerId ? 1 : 2);
                invite.locationSeq = enc.encounterId;
                invite.targetEntityId = enc.title;
                net.sendLocalShadowCmd(slot.playerId, invite);
            }
        }
    }

    @Override
    public synchronized void onSubscriberLeave(int playerId) {
        PlayerSlot removed = slots.remove(playerId);
        if (removed != null) {
            if (isActive()) {
                saveSlotProfile(engine.getSector(), removed);
            }
            if (removed.fleet != null && removed.fleet.isAlive()) {
                removed.fleet.getVelocity().set(0f, 0f);
                if (removed.fleet.getLocation() != null) {
                    removed.fleet.setMoveDestinationOverride(removed.fleet.getLocation().x, removed.fleet.getLocation().y);
                }
                ensureTaskForceFlags(removed.fleet, false);
            }
        }
    }

    @Override
    public synchronized void onShadowCmd(int playerId, String playerName, ShadowCampaignState.ShadowCmd cmd) {
        if (!isActive() || cmd == null) return;
        SectorAPI sector = engine.getSector();
        if (sector == null) return;
        PlayerSlot slot = slots.get(playerId);
        if (slot == null) {
            onSubscriberJoin(playerId, playerName);
            slot = slots.get(playerId);
            if (slot == null) return;
        }

        switch (cmd.cmdType) {
            case ShadowCampaignState.CMD_ENABLE_SAME_SAVE: {
                boolean enable = cmd.paramByte != 0;
                boolean seamlessResume = cmd.paramByte == 2;
                boolean hadSameSave = slot.sameSaveMode;
                slot.sameSaveMode = enable;
                slot.lastFriendRosterVersion = 0;
                slot.lastLocationId = null;
                slot.lastOrbitSyncNs = 0L;
                if (enable) {
                    if (slot.fleet == null || !slot.fleet.isAlive()) {
                        ensureStarterFleetForSlot(sector, slot);
                    }
                    if (!seamlessResume || !hadSameSave) {
                        slot.rosterDirty = true;
                        slot.rosterForceTeleport = true;
                    }
                    if (lastWorldFp.isEmpty()) {
                        lastWorldFp = engine.computeWorldFingerprint();
                    }
                    if (!lastWorldFp.isEmpty()) {
                        sendWorldFingerprint(slot.playerId, lastWorldFp);
                    }
                    broadcastEconDeltaIfNeeded(sector, true, slot.playerId);
                    broadcastRelDeltaIfNeeded(sector, true, slot.playerId);
                    syncBountiesToPlayer(sector, slot);
                    syncGatesToPlayer(slot);
                    if (slot.pendingRespawnNotice) {
                        slot.pendingRespawnNotice = false;
                        saveSlotProfile(sector, slot);
                        sendBattleNotice(slot.playerId, "[SS-MP] 你的特遣队在上一场战斗中全军覆没，已自动重建求生编队并送回安全集结点。");
                    }
                    if (slot.rosterDirty) {
                        slot.rosterDirty = false;
                        boolean tp = slot.rosterForceTeleport;
                        slot.rosterForceTeleport = false;
                        sendCoopRoster(sector, slot, tp);
                    }
                }
                break;
            }
            case ShadowCampaignState.CMD_ENGAGE_FLEET: {
                if (!slot.sameSaveMode || slot.fleet == null || !slot.fleet.isAlive()) break;
                if (findEncounterByTaskForce(slot.fleet) != null) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 你当前已在一场独立战局中，请先完成或撤离当前战斗。");
                    break;
                }
                LocationAPI tfLoc = slot.fleet.getContainingLocation();
                SectorEntityToken tok = tfLoc != null && cmd.targetEntityId != null
                        ? tfLoc.getEntityById(cmd.targetEntityId) : null;
                if (!(tok instanceof CampaignFleetAPI) || !tok.isAlive()) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 目标敌舰已离开当前位置。");
                    break;
                }
                CampaignFleetAPI enemy = (CampaignFleetAPI) tok;
                BattleAPI existingBattle = enemy.getBattle();
                if (existingBattle != null && existingBattle.isInvolved(slot.fleet)) {
                    try {
                        existingBattle.finish(BattleAPI.BattleSide.NO_JOIN, false);
                    } catch (Throwable ignored) {}
                }
                if (enemy == sector.getPlayerFleet() || enemy.hasTag(TAG_TASK_FORCE) || enemy.getBattle() != null) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 目标当前处于不可拦截状态。");
                    break;
                }
                if (findEncounterByEnemy(enemy) != null) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 目标敌舰正在与其他特遣队交战中，无法同时重复拦截。");
                    break;
                }
                Long cdUntil = enemy.getId() != null ? enemyCooldownUntilMs.get(enemy.getId()) : null;
                if (cdUntil != null && System.currentTimeMillis() < cdUntil.longValue()) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 目标舰队刚脱离交战，请稍后再发起拦截。");
                    break;
                }
                FactionAPI playerFaction = sector.getFaction(Factions.PLAYER);
                boolean hostile = (playerFaction != null && enemy.getFaction() != null)
                        ? playerFaction.isHostileTo(enemy.getFaction())
                        : enemy.isHostileTo(slot.fleet);
                boolean forceAttack = (cmd.paramByte == 1);
                if (!hostile) {
                    if (!allowAttackNeutral) {
                        sendBattleNotice(slot.playerId, "[SS-MP] 服务器已禁止主动攻击友好/中立舰队。");
                        break;
                    }
                    if (!forceAttack) {
                        sendBattleNotice(slot.playerId, "[SS-MP] 目标并非敌对舰队，请在遭遇对话中确认强行攻击。");
                        break;
                    }
                }
                float dist = Misc.getDistance(slot.fleet.getLocation(), enemy.getLocation());
                float maxRange = slot.fleet.getRadius() + enemy.getRadius() + 550f;
                if (dist > maxRange) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 距离目标敌舰过远，请驾船靠近后再发起拦截！");
                    break;
                }
                if (selectCombatMembers(slot.fleet).isEmpty() || selectCombatMembers(enemy).isEmpty()) {
                    sendBattleNotice(slot.playerId, "[SS-MP] 双方无可出战的作战舰船，无法开战。");
                    break;
                }
                if (!hostile && forceAttack) {
                    FactionAPI enemyFaction = enemy.getFaction();
                    if (enemyFaction != null
                            && !Factions.PLAYER.equals(enemyFaction.getId())
                            && !Factions.NEUTRAL.equals(enemyFaction.getId())) {
                        enemyFaction.adjustRelationship(Factions.PLAYER, -0.35f);
                        if (!enemyFaction.isHostileTo(Factions.PLAYER)) {
                            enemyFaction.setRelationship(Factions.PLAYER, -0.50f);
                        }
                        broadcastRelDeltaIfNeeded(sector, false, 0);
                        String fName = enemyFaction.getDisplayName() != null ? enemyFaction.getDisplayName() : enemyFaction.getId();
                        String eName = enemy.getName() != null ? enemy.getName() : "舰队";
                        String warnMsg = slot.playerName + " 强行攻击了 " + fName + " 舰队（" + eName + "），全服与该势力已转为敌对！";
                        ShadowCampaignState.ShadowCmd chat = new ShadowCampaignState.ShadowCmd();
                        chat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
                        chat.paramByte = 2;
                        chat.fromPlayerName = "外交";
                        chat.targetEntityId = warnMsg;
                        net.sendLocalShadowCmd(0, chat);
                        sendBattleNotice(0, "[SS-MP] " + warnMsg);
                    }
                }
                startDetachedEncounter(sector, slot, enemy);
                break;
            }
            case ShadowCampaignState.CMD_ABORT_DETACHED_BATTLE: {
                ActiveDetachedEncounter enc = cmd.locationSeq > 0
                        ? activeEncounters.get(cmd.locationSeq)
                        : findEncounterByInitiator(playerId);
                if (enc != null && enc.initiatorPlayerId == playerId) {
                    abortSingleEncounter(enc, true);
                }
                break;
            }
            case ShadowCampaignState.CMD_CHAT_MESSAGE: {
                if (cmd.targetEntityId != null && cmd.targetEntityId.startsWith("/")) {
                    handleChatSlashCommand(sector, slot, cmd.targetEntityId);
                }
                break;
            }
            case ShadowCampaignState.CMD_BOUNTY_ACTION: {
                handleBountyAction(sector, slot, cmd.paramByte, cmd.locationSeq);
                break;
            }
            case ShadowCampaignState.CMD_MISSION_REWARD: {
                handleMissionReward(sector, slot, cmd);
                break;
            }
            case ShadowCampaignState.CMD_GATE_SYNC: {
                handleGateSync(sector, slot, cmd);
                break;
            }
            default:
                break;
        }
    }

    @Override
    public synchronized void onCoopPose(int playerId, String playerName, SameSaveState.CoopPoseData pose) {
        if (!isActive() || pose == null) return;
        SectorAPI sector = engine.getSector();
        PlayerSlot slot = slots.get(playerId);
        if (sector == null || slot == null || !slot.sameSaveMode) return;
        CampaignFleetAPI tf = slot.fleet;
        if (tf == null || !tf.isAlive()) return;
        if (findEncounterByTaskForce(tf) != null) return;

        LocationAPI dest = resolveLocation(sector, pose.locationId, pose.hyperspace);
        if (dest == null) return;

        if (tf.getContainingLocation() != dest) {
            if (tf.getContainingLocation() != null) {
                tf.getContainingLocation().removeEntity(tf);
            }
            dest.addEntity(tf);
            tf.setLocation(pose.x, pose.y);
            tf.getVelocity().set(pose.vx, pose.vy);
            tf.setFacing(pose.facing);
            slot.lastLocationId = null;
            slot.lastOrbitSyncNs = 0L;
        } else {
            float dx = pose.x - tf.getLocation().x;
            float dy = pose.y - tf.getLocation().y;
            if (dx * dx + dy * dy > 1200f * 1200f) {
                tf.setLocation(pose.x, pose.y);
            } else {
                tf.setLocation(tf.getLocation().x + dx * 0.45f, tf.getLocation().y + dy * 0.45f);
            }
            tf.setVelocity(pose.vx, pose.vy);
            tf.setFacing(pose.facing);
            tf.setMoveDestinationOverride(pose.x + pose.vx * 0.5f, pose.y + pose.vy * 0.5f);
        }
        if (pose.abilityFlags != slot.lastRemoteAbilityFlags) {
            applyRemoteAbilitiesToTf(tf, pose.abilityFlags);
            slot.lastRemoteAbilityFlags = pose.abilityFlags;
        }
    }

    @Override
    public synchronized void onCoopRoster(int playerId, String playerName, SameSaveState.CoopRosterData data) {
        if (!isActive() || data == null || !data.hasTaskForce
                || data.bundleBytes == null || data.bundleBytes.length == 0) {
            return;
        }
        SectorAPI sector = engine.getSector();
        PlayerSlot slot = slots.get(playerId);
        if (sector == null || slot == null || !slot.sameSaveMode) return;
        if (slot.rosterDirty || System.currentTimeMillis() < slot.suppressFriendRosterUntilMs) return;
        if (data.rosterVersion <= slot.lastFriendRosterVersion) return;
        if (findEncounterByTaskForce(slot.fleet) != null) {
            return;
        }

        CampaignBattleBundle bundle;
        try {
            bundle = CampaignBattleBundle.fromCompressedBytes(data.bundleBytes);
            MemberCodec.validateSingleTeamRosterBundle(bundle);
        } catch (Exception ex) {
            System.err.println("[ss-server] Rejected coop roster from " + playerName + ": " + ex.getMessage());
            return;
        }
        if (bundle == null || bundle.members.isEmpty()) return;

        CampaignFleetAPI tf = slot.fleet;
        if (tf == null || !tf.isAlive()) {
            tf = ensureStarterFleetForSlot(sector, slot);
        }
        FleetDataAPI tfData = tf.getFleetData();
        Map<String, FleetMemberAPI> existingById = new LinkedHashMap<>();
        for (FleetMemberAPI m : tfData.getMembersListCopy()) {
            if (m != null && m.getId() != null && !m.getId().isEmpty()) {
                existingById.put(m.getId(), m);
            }
        }
        Set<String> keptIds = new LinkedHashSet<>();
        for (CampaignBattleBundle.MemberData md : bundle.members) {
            if (md == null) continue;
            FleetMemberAPI ex = (md.memberId != null && !md.memberId.isEmpty()) ? existingById.get(md.memberId) : null;
            if (ex != null) {
                keptIds.add(md.memberId);
                if (md.variant != null) {
                    ShipVariantAPI v = MemberCodec.rebuildVariant(md.variant);
                    if (v != null) {
                        v.setSource(VariantSource.REFIT);
                        ex.setVariant(v, false, true);
                    }
                }
                if (md.shipName != null && !md.shipName.isEmpty()) {
                    ex.setShipName(md.shipName);
                }
                ex.setPersonalityOverride(md.personalityOverride != null && !md.personalityOverride.isEmpty() ? md.personalityOverride : null);
                if (md.captain != null) {
                    PersonAPI cap = MemberCodec.rebuildPerson(md.captain);
                    if (cap != null) {
                        if (!cap.isPlayer()) {
                            boolean hasOfficer = false;
                            for (OfficerDataAPI existingOd : tfData.getOfficersCopy()) {
                                if (existingOd != null && existingOd.getPerson() == cap) {
                                    hasOfficer = true;
                                    break;
                                }
                            }
                            if (!hasOfficer) tfData.addOfficer(cap);
                        }
                        ex.setCaptain(cap);
                    }
                } else if (ex.getCaptain() != null && !ex.getCaptain().isPlayer()) {
                    ex.setCaptain(null);
                }
                ex.setFlagship(md.flagship, false);
                if (ex.getStatus() != null) {
                    ex.getStatus().setHullFraction(Math.max(0.01f, Math.min(1f, md.hullFraction)));
                }
                if (ex.getRepairTracker() != null) {
                    float cr = md.cr > 0.001f ? Math.min(1f, md.cr) : 0.7f;
                    ex.getRepairTracker().setMothballed(false);
                    ex.getRepairTracker().setCR(cr);
                }
                ex.updateStats();
            } else {
                FleetMemberAPI rebuilt = MemberCodec.rebuildMember(md, tf.getCommander());
                if (rebuilt == null) continue;
                rebuilt.setOwner(0);
                rebuilt.setAlly(false);
                if (rebuilt.getVariant() != null) {
                    rebuilt.getVariant().setSource(VariantSource.REFIT);
                }
                PersonAPI cap = rebuilt.getCaptain();
                if (md.captain != null && cap != null && !cap.isPlayer()) {
                    boolean hasOfficer = false;
                    for (OfficerDataAPI existingOd : tfData.getOfficersCopy()) {
                        if (existingOd != null && existingOd.getPerson() == cap) {
                            hasOfficer = true;
                            break;
                        }
                    }
                    if (!hasOfficer) tfData.addOfficer(cap);
                }
                tfData.addFleetMember(rebuilt);
                if (rebuilt.getId() != null) {
                    keptIds.add(rebuilt.getId());
                }
            }
        }
        for (FleetMemberAPI old : existingById.values()) {
            if (old.getId() == null || !keptIds.contains(old.getId())) {
                tfData.removeFleetMember(old);
            }
        }
        Set<PersonAPI> usedOfficers = new HashSet<>();
        for (FleetMemberAPI rem : tfData.getMembersListCopy()) {
            if (rem != null && rem.getCaptain() != null) {
                usedOfficers.add(rem.getCaptain());
            }
        }
        for (OfficerDataAPI od : new ArrayList<>(tfData.getOfficersCopy())) {
            if (od != null && od.getPerson() != null
                    && !od.getPerson().isPlayer()
                    && !usedOfficers.contains(od.getPerson())) {
                tfData.removeOfficer(od.getPerson());
            }
        }
        tfData.ensureHasFlagship();
        tfData.syncIfNeeded();
        CargoAPI tfCargo = tf.getCargo();
        if (tfCargo != null) {
            if (data.supplies >= 0f) {
                float curSup = tfCargo.getSupplies();
                if (curSup > 0f) tfCargo.removeSupplies(curSup);
                if (data.supplies > 0f) tfCargo.addSupplies(data.supplies);
            }
            if (data.fuel >= 0f) {
                float curFuel = tfCargo.getFuel();
                if (curFuel > 0f) tfCargo.removeFuel(curFuel);
                if (data.fuel > 0f) tfCargo.addFuel(data.fuel);
            }
            if (data.crew >= 0) {
                int curCrew = tfCargo.getCrew();
                if (curCrew > 0) tfCargo.removeCrew(curCrew);
                if (data.crew > 0) tfCargo.addCrew(data.crew);
            }
        }
        tf.forceSync();
        slot.lastFriendRosterVersion = data.rosterVersion;
    }

    @Override
    public synchronized void onMarketTx(int playerId, String playerName, ShadowMarketState.MarketTx tx) {
        if (!isActive() || tx == null) return;
        SectorAPI sector = engine.getSector();
        PlayerSlot slot = slots.get(playerId);
        if (sector == null || slot == null || !slot.sameSaveMode) return;
        if (tx.txType != ShadowMarketState.TX_NATIVE_SYNC || tx.items.isEmpty()) return;

        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        if (hostFleet == null || hostFleet.getCargo() == null) return;

        float creditDelta = 0f;
        float syncedSupplies = -1f;
        float syncedFuel = -1f;
        int syncedCrew = -1;
        for (ShadowMarketState.ItemEntry it : tx.items) {
            if (it != null && "__meta__".equals(it.itemId)) {
                creditDelta = it.quantity;
                syncedSupplies = it.buyPrice;
                syncedFuel = it.sellPrice;
                syncedCrew = parseIntSafe(it.specialParam, -1);
                break;
            }
        }

        if (Math.abs(creditDelta) > 0.5f) {
            adjustEffectiveCredits(sector, slot, creditDelta);
        }

        CargoAPI tfCargo = (slot.fleet != null && slot.fleet.isAlive()) ? slot.fleet.getCargo() : null;
        if (tfCargo != null) {
            if (syncedSupplies >= 0f) {
                float curSup = tfCargo.getSupplies();
                if (curSup > 0f) tfCargo.removeSupplies(curSup);
                if (syncedSupplies > 0f) tfCargo.addSupplies(syncedSupplies);
            }
            if (syncedFuel >= 0f) {
                float curFuel = tfCargo.getFuel();
                if (curFuel > 0f) tfCargo.removeFuel(curFuel);
                if (syncedFuel > 0f) tfCargo.addFuel(syncedFuel);
            }
            if (syncedCrew >= 0) {
                int curCrew = tfCargo.getCrew();
                if (curCrew > 0) tfCargo.removeCrew(curCrew);
                if (syncedCrew > 0) tfCargo.addCrew(syncedCrew);
            }
        }

        MarketAPI market = (sector.getEconomy() != null && tx.entityId != null && !tx.entityId.isEmpty())
                ? sector.getEconomy().getMarket(tx.entityId) : null;
        SubmarketAPI sub = (market != null && tx.submarketId != null && !tx.submarketId.isEmpty())
                ? market.getSubmarket(tx.submarketId) : null;
        CargoAPI subCargo = sub != null ? sub.getCargo() : null;

        for (ShadowMarketState.ItemEntry it : tx.items) {
            if (it == null || "__meta__".equals(it.itemId) || it.quantity <= 0f) continue;
            int qty = Math.max(1, Math.round(it.quantity));
            boolean isBuy = it.buyPrice > 0f;
            if (subCargo != null) {
                if (isBuy) {
                    CargoStackAPI match = findMatchingStack(subCargo, it);
                    if (match != null && match.getSize() > 0f) {
                        int rem = Math.min(qty, Math.max(1, (int) Math.floor(match.getSize() + 0.001f)));
                        subCargo.removeItems(match.getType(), match.getData(), rem);
                    }
                } else if (it.buyPrice < 0f) {
                    addItemToCargo(subCargo, it, qty);
                }
            }
            if (tfCargo != null) {
                boolean isSupplyFuelCrew = it.kind == ShadowMarketState.ITEM_COMMODITY
                        && (Commodities.SUPPLIES.equals(it.itemId)
                        || Commodities.FUEL.equals(it.itemId)
                        || Commodities.CREW.equals(it.itemId));
                if (!isSupplyFuelCrew) {
                    if (isBuy) {
                        addItemToCargo(tfCargo, it, qty);
                    } else if (it.buyPrice < 0f) {
                        CargoStackAPI tfMatch = findMatchingStack(tfCargo, it);
                        if (tfMatch != null && tfMatch.getSize() > 0f) {
                            int rem = Math.min(qty, Math.max(1, (int) Math.floor(tfMatch.getSize() + 0.001f)));
                            tfCargo.removeItems(tfMatch.getType(), tfMatch.getData(), rem);
                        }
                    }
                }
            }
        }
        if (subCargo != null) subCargo.removeEmptyStacks();
        if (sub != null && sub.getCargo() != null && sub.getCargo().getMothballedShips() != null && !tx.shipUids.isEmpty()) {
            FleetDataAPI mShips = sub.getCargo().getMothballedShips();
            boolean isStorage = Submarkets.SUBMARKET_STORAGE.equals(sub.getSpecId());
            FleetDataAPI tfData = (slot.fleet != null && slot.fleet.isAlive()) ? slot.fleet.getFleetData() : null;
            for (String tag : tx.shipUids) {
                if (tag == null) continue;
                if (tag.startsWith("B:")) {
                    String hullId = tag.substring(2);
                    for (FleetMemberAPI cand : mShips.getMembersListCopy()) {
                        if (cand != null && cand.getHullSpec() != null && hullId.equals(cand.getHullSpec().getHullId())) {
                            mShips.removeFleetMember(cand);
                            break;
                        }
                    }
                } else if (isStorage && tag.startsWith("S:") && tfData != null) {
                    String hullId = tag.substring(2);
                    for (FleetMemberAPI cand : tfData.getMembersListCopy()) {
                        if (cand != null && cand.getHullSpec() != null && hullId.equals(cand.getHullSpec().getHullId())) {
                            if (tfData.getMembersListCopy().size() > 1 || cand != slot.fleet.getFlagship()) {
                                tfData.removeFleetMember(cand);
                                mShips.addFleetMember(cand);
                                tfData.ensureHasFlagship();
                                tfData.syncIfNeeded();
                            }
                            break;
                        }
                    }
                }
            }
        }
        if (tfCargo != null) {
            tfCargo.removeEmptyStacks();
            slot.fleet.forceSync();
        }
    }

    @Override
    public synchronized void onBattleResult(ShadowCampaignState.BattleResultData res) {
        if (!isActive() || activeEncounters.isEmpty() || res == null) return;
        ActiveDetachedEncounter enc = res.encounterId > 0
                ? activeEncounters.remove(res.encounterId)
                : findFirstInProcessEncounter();
        if (enc == null) return;
        if (res.encounterId <= 0) {
            activeEncounters.remove(enc.encounterId);
        }

        SectorAPI sector = engine.getSector();
        unfreezeEncounter(enc, true);
        broadcastCloseInvite(enc.encounterId);

        if (res.winnerSide == ShadowCampaignState.WINNER_ABORTED) {
            sendBattleNotice(0, "[SS-MP] " + enc.initiatorName + " 的特遣队独立战局已取消，双方舰队恢复行动。");
            return;
        }

        CampaignFleetAPI tf = enc.taskForce;
        CampaignFleetAPI enemy = enc.enemyFleet;
        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        FleetDataAPI tfData = tf != null ? tf.getFleetData() : null;
        FleetDataAPI enemyData = enemy != null ? enemy.getFleetData() : null;

        int tfLost = 0;
        int enemyLost = 0;
        float destroyedEnemyDp = 0f;

        for (ShadowCampaignState.ShipResultEntry entry : res.ships) {
            if (entry.teamId == 0 && tfData != null) {
                FleetMemberAPI m = enc.teamAMembersByShipId.get(entry.shipId);
                if (m == null) continue;
                if (entry.outcome == ShadowCampaignState.OUTCOME_DESTROYED) {
                    tfData.removeFleetMember(m);
                    tfLost++;
                } else {
                    if (m.getStatus() != null) {
                        m.getStatus().setHullFraction(Math.max(0.05f, Math.min(1f, entry.hullFraction)));
                    }
                    if (m.getRepairTracker() != null) {
                        m.getRepairTracker().setCR(Math.max(0f, Math.min(1f, entry.cr)));
                    }
                    m.updateStats();
                }
            } else if (entry.teamId == 1 && enemyData != null) {
                FleetMemberAPI m = enc.teamBMembersByShipId.get(entry.shipId);
                if (m == null) continue;
                if (entry.outcome == ShadowCampaignState.OUTCOME_DESTROYED) {
                    destroyedEnemyDp += Math.max(4f, m.getDeploymentPointsCost());
                    enemyData.removeFleetMember(m);
                    enemyLost++;
                } else {
                    if (m.getStatus() != null) {
                        m.getStatus().setHullFraction(Math.max(0.05f, Math.min(1f, entry.hullFraction)));
                    }
                    if (m.getRepairTracker() != null) {
                        m.getRepairTracker().setCR(Math.max(0f, Math.min(1f, entry.cr)));
                    }
                    m.updateStats();
                }
            }
        }

        LocationAPI cachedEncLoc = (enemy != null && enemy.getContainingLocation() != null)
                ? enemy.getContainingLocation()
                : (tf != null ? tf.getContainingLocation() : null);

        if (enemy != null && enemyData != null) {
            if (enemyData.getNumMembers() <= 0) {
                enemy.despawn(CampaignEventListener.FleetDespawnReason.DESTROYED_BY_BATTLE, tf);
            } else {
                enemyData.ensureHasFlagship();
                enemyData.syncIfNeeded();
                enemy.forceSync();
            }
        }

        PlayerSlot slot = slots.get(enc.initiatorPlayerId);
        if (slot == null && enc.initiatorName != null && !enc.initiatorName.isEmpty()) {
            slot = findOnlineSlotByName(enc.initiatorName);
        }
        boolean fleetWiped = false;
        if (tf != null && tfData != null) {
            if (tfData.getNumMembers() <= 0) {
                if (tf.getContainingLocation() != null) {
                    tf.getContainingLocation().removeEntity(tf);
                }
                if (slot != null) {
                    slot.fleet = null;
                    respawnEmergencyFleetForSlot(sector, slot);
                    sendBattleNotice(slot.playerId, "[SS-MP] 你的特遣队已全军覆没！已自动重建求生编队并送回安全集结点。");
                    fleetWiped = true;
                } else if (enc.initiatorName != null && !enc.initiatorName.isEmpty()) {
                    PlayerSlot offlineSlot = new PlayerSlot();
                    offlineSlot.playerId = enc.initiatorPlayerId;
                    offlineSlot.playerName = enc.initiatorName;
                    loadOrInitSlotProfile(sector, offlineSlot);
                    offlineSlot.pendingRespawnNotice = true;
                    respawnEmergencyFleetForSlot(sector, offlineSlot);
                    saveSlotProfile(sector, offlineSlot);
                    fleetWiped = true;
                }
            } else {
                tfData.ensureHasFlagship();
                tfData.syncIfNeeded();
                tf.forceSync();
            }
        }

        StringBuilder report = new StringBuilder();
        String outcomeLabel = res.winnerSide == ShadowCampaignState.WINNER_TEAM_A ? "大获全胜"
                : res.winnerSide == ShadowCampaignState.WINNER_TEAM_B ? "特遣队败退" : "双方平局";
        report.append("[SS-MP] ").append(enc.initiatorName).append(" vs ").append(enc.enemyName)
                .append(" 战报：").append(outcomeLabel)
                .append(" | 击毁敌舰 ").append(enemyLost).append(" 艘，损失 ").append(tfLost).append(" 艘");

        if (slot != null) {
            slot.battles++;
            if (res.winnerSide == ShadowCampaignState.WINNER_TEAM_A) {
                slot.wins++;
            }
            saveSlotProfile(sector, slot);
        } else if (enc.initiatorName != null && !enc.initiatorName.isEmpty()) {
            adjustOfflineProfileResult(sector, enc.initiatorName, res.winnerSide == ShadowCampaignState.WINNER_TEAM_A, 0f);
        }

        if (destroyedEnemyDp > 0f && res.winnerSide == ShadowCampaignState.WINNER_TEAM_A) {
            float supGain = Math.round(destroyedEnemyDp * 1.2f);
            float fuelGain = Math.round(destroyedEnemyDp * 0.9f);
            float metalGain = Math.round(destroyedEnemyDp * 1.5f);
            float creditsGain = Math.round(destroyedEnemyDp * 350f);

            if (tf != null && tf.isAlive() && tfData != null && tfData.getNumMembers() > 0 && tf.getCargo() != null) {
                tf.getCargo().addSupplies(supGain);
                tf.getCargo().addFuel(fuelGain);
                tf.getCargo().addCommodity(Commodities.METALS, metalGain);
            }
            if (slot != null) {
                adjustEffectiveCredits(sector, slot, creditsGain);
            } else if (config.campaignSharedWallet && hostFleet != null && hostFleet.getCargo() != null) {
                hostFleet.getCargo().getCredits().add(creditsGain);
            } else if (enc.initiatorName != null && !enc.initiatorName.isEmpty()) {
                adjustOfflineProfileCredits(sector, enc.initiatorName, creditsGain);
            }
            report.append(" | 战利品：补给 +").append((int) supGain)
                    .append("，燃料 +").append((int) fuelGain)
                    .append("，星币 +").append((int) creditsGain);
        }

        if (res.winnerSide == ShadowCampaignState.WINNER_TEAM_A && enemy != null && enemy.getId() != null) {
            ServerBounty bounty = findBountyByFleetId(enemy.getId());
            if (bounty != null && ((enemyData != null && enemyData.getNumMembers() <= 0)
                    || (enemyLost > 0 && destroyedEnemyDp >= bounty.totalDp * 0.6f))) {
                activeBounties.remove(bounty.bountyId);
                recordCompletedBountyFleetId(enemy.getId());
                if (slot != null) {
                    adjustEffectiveCredits(sector, slot, bounty.rewardCredits);
                } else if (config.campaignSharedWallet && hostFleet != null && hostFleet.getCargo() != null) {
                    hostFleet.getCargo().getCredits().add(bounty.rewardCredits);
                } else if (enc.initiatorName != null && !enc.initiatorName.isEmpty()) {
                    adjustOfflineProfileCredits(sector, enc.initiatorName, bounty.rewardCredits);
                }
                FactionAPI issuer = sector.getFaction(bounty.issuerFactionId);
                if (issuer != null) {
                    issuer.adjustRelationship(Factions.PLAYER, 0.04f);
                }
                int assistBonus = Math.max(2000, Math.round(bounty.rewardCredits * 0.25f));
                String victorName = slot != null ? slot.playerName : enc.initiatorName;
                for (String accName : bounty.acceptedByPlayers) {
                    if (victorName != null && accName.equalsIgnoreCase(victorName)) continue;
                    PlayerSlot allySlot = findOnlineSlotByName(accName);
                    if (allySlot != null && allySlot.fleet != null && allySlot.fleet.isAlive()
                            && cachedEncLoc != null && allySlot.fleet.getContainingLocation() == cachedEncLoc) {
                        adjustEffectiveCredits(sector, allySlot, assistBonus);
                        sendBattleNotice(allySlot.playerId, "[SS-MP] 悬赏协战奖赏：+" + assistBonus + " C（目标 #"
                                + bounty.bountyId + " " + bounty.targetName + " 已清剿）");
                    }
                }
                report.append(" | 完成全服悬赏 #").append(bounty.bountyId).append("（+")
                        .append(bounty.rewardCredits).append(" C）");
                refreshServerBounties(sector, true);
                broadcastBountiesToAll(sector);
            }
        }

        ShadowCampaignState.ShadowCmd chat = new ShadowCampaignState.ShadowCmd();
        chat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
        chat.paramByte = 1;
        chat.fromPlayerName = "战报";
        chat.targetEntityId = report.toString();
        net.sendLocalShadowCmd(0, chat);

        if (slot != null && slot.sameSaveMode) {
            slot.rosterDirty = true;
            slot.rosterForceTeleport = fleetWiped;
            slot.suppressFriendRosterUntilMs = System.currentTimeMillis() + 1000L;
        }
    }

    public synchronized void tick(float fixedDt) {
        if (!isActive()) return;
        SectorAPI sector = engine.getSector();
        if (sector == null) return;

        engine.parkAnchorPlayerFleet(sector);

        float campaignInterval = 1.0f / Math.max(5, config.campaignTickRate);
        campaignAccumDt = Math.min(0.25f, campaignAccumDt + fixedDt);
        if (campaignAccumDt >= campaignInterval) {
            float step = Math.min(0.1f, campaignAccumDt);
            campaignAccumDt = 0f;
            engine.advance(step);
        }

        List<BattleWorkerManager.WorkerEvent> workerEvents = workerManager.tick();
        for (BattleWorkerManager.WorkerEvent ev : workerEvents) {
            if (ev.type == BattleWorkerManager.WorkerEvent.TYPE_READY) {
                ActiveDetachedEncounter readyEnc = activeEncounters.get(ev.encounterId);
                if (readyEnc != null && !readyEnc.inviteSent) {
                    readyEnc.inviteSent = true;
                    broadcastWorkerEncounterInvite(readyEnc);
                }
            } else if (ev.type == BattleWorkerManager.WorkerEvent.TYPE_RESULT) {
                onBattleResult(ev.result);
            }
        }

        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.enemyFleet != null && enc.enemyFleet.isAlive()) {
                holdFleetFrozen(enc.enemyFleet);
            }
        }

        long nowMs = System.currentTimeMillis();
        long nowNs = System.nanoTime();
        if (nowMs - lastBountyRefreshMs >= 20_000L) {
            if (refreshServerBounties(sector, false) && !slots.isEmpty()) {
                broadcastBountiesToAll(sector);
            }
        }
        if (nowMs - lastPersistTimeMs >= 2_000L) {
            lastPersistTimeMs = nowMs;
            persistSlotFleets(sector);
            if (!enemyCooldownUntilMs.isEmpty()) {
                enemyCooldownUntilMs.values().removeIf(until -> until == null || until.longValue() <= nowMs);
            }
        }

        for (PlayerSlot slot : slots.values()) {
            if (!slot.sameSaveMode) continue;
            if (slot.rosterDirty) {
                slot.rosterDirty = false;
                boolean tp = slot.rosterForceTeleport;
                slot.rosterForceTeleport = false;
                sendCoopRoster(sector, slot, tp);
            }
        }

        if (nowNs - lastTickBroadcastNs >= 100_000_000L) {
            lastTickBroadcastNs = nowNs;
            for (PlayerSlot slot : slots.values()) {
                syncSlot(sector, slot, nowNs);
            }
        }

        boolean hasSameSave = false;
        for (PlayerSlot slot : slots.values()) {
            if (slot.sameSaveMode) {
                hasSameSave = true;
                break;
            }
        }
        if (hasSameSave) {
            if (nowNs - lastEconSyncNs >= 2_000_000_000L) {
                lastEconSyncNs = nowNs;
                broadcastEconDeltaIfNeeded(sector, false, 0);
            }
            if (nowNs - lastRelSyncNs >= 2_000_000_000L) {
                lastRelSyncNs = nowNs;
                broadcastRelDeltaIfNeeded(sector, false, 0);
            }
            if (nowNs - lastWorldFpNs >= 10_000_000_000L) {
                lastWorldFpNs = nowNs;
                String fp = engine.computeWorldFingerprint();
                if (!fp.isEmpty() && !fp.equals(lastWorldFp)) {
                    String newHard = extractHardFp(fp);
                    if (!newHard.isEmpty() && !lastPublishedHardFp.isEmpty() && !newHard.equals(lastPublishedHardFp)) {
                        pendingHardDriftPublish = true;
                    }
                    lastWorldFp = fp;
                    sendWorldFingerprint(0, fp);
                }
            }
        }

        if (pendingHardDriftPublish
                && activeEncounters.isEmpty()
                && net.getRoomPhase() == RoomState.WAITING
                && nowMs - lastAutoDriftPublishMs >= 60_000L) {
            pendingHardDriftPublish = false;
            lastAutoDriftPublishMs = nowMs;
            try {
                System.out.println("[ss-server] Structural/colony change detected, auto-publishing updated campaign snapshot...");
                saveAndPublish(null);
            } catch (Exception ex) {
                System.err.println("[ss-server] Auto-publish on world drift failed: " + ex.getMessage());
            }
        }

        if (config.campaignAutosaveMinutes > 0
                && nowMs - lastAutosaveMs >= config.campaignAutosaveMinutes * 60_000L) {
            if (!activeEncounters.isEmpty() || net.getRoomPhase() != RoomState.WAITING) {
                lastAutosaveMs = nowMs - Math.max(0L, config.campaignAutosaveMinutes * 60_000L - 30_000L);
            } else {
                lastAutosaveMs = nowMs;
                try {
                    saveAndPublish(null, false);
                } catch (Exception ex) {
                    System.err.println("[ss-server] Autosave failed: " + ex.getMessage());
                }
            }
        }
    }

    private void persistSlotFleets(SectorAPI sector) {
        for (PlayerSlot slot : slots.values()) {
            if (slot.fleet != null && slot.fleet.isAlive()) {
                ensureTaskForceFlags(slot.fleet, findEncounterByTaskForce(slot.fleet) == null);
            }
        }
    }

    private CampaignFleetAPI ensureStarterFleetForSlot(SectorAPI sector, PlayerSlot slot) {
        if (slot.fleet != null && slot.fleet.isAlive() && slot.fleet.getContainingLocation() != null) {
            ensureTaskForceFlags(slot.fleet, findEncounterByTaskForce(slot.fleet) == null);
            return slot.fleet;
        }
        CampaignFleetAPI found = findExistingFleetFor(sector, slot);
        if (found != null) {
            slot.fleet = found;
            return found;
        }
        CampaignFleetAPI anchor = sector.getPlayerFleet();
        LocationAPI anchorLoc = (anchor != null && anchor.getContainingLocation() != null)
                ? anchor.getContainingLocation() : sector.getHyperspace();
        CampaignFleetAPI tf = Global.getFactory().createEmptyFleet(Factions.PLAYER, slot.playerName + " 的特遣队", false);
        tf.addTag(TAG_TASK_FORCE);
        tf.addTag(TAG_PLAYER_PREFIX + slot.playerId);
        if (slot.playerName != null && !slot.playerName.isEmpty()) {
            tf.addTag(TAG_NAME_PREFIX + slot.playerName);
        }
        ensureTaskForceFlags(tf, findEncounterByTaskForce(tf) == null);

        FleetDataAPI tfData = tf.getFleetData();
        int added = 0;
        if (anchor != null && anchor.getFleetData() != null) {
            int idx = 0;
            for (FleetMemberAPI src : anchor.getFleetData().getMembersListCopy()) {
                if (added >= 12) break;
                if (src == null || src.isMothballed() || src.isFighterWing()) continue;
                try {
                    CampaignBattleBundle.MemberData md = MemberCodec.captureFleetMember(
                            ++idx, (byte) 0, src, 0f, 0f, 0f, false);
                    md.memberId = "ssmp_s_" + (++nextStarterShipSeq) + "_" + System.currentTimeMillis();
                    md.flagship = (added == 0);
                    md.captain = null;
                    FleetMemberAPI clone = MemberCodec.rebuildMember(md, tf.getCommander());
                    if (clone != null) {
                        clone.setOwner(0);
                        clone.setAlly(false);
                        tfData.addFleetMember(clone);
                        added++;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (added == 0) {
            addFallbackShip(tfData, "lasher_Standard", true);
            addFallbackShip(tfData, "hound_Standard", false);
        }
        tfData.ensureHasFlagship();
        tfData.syncIfNeeded();
        CargoAPI tfCargo = tf.getCargo();
        if (tfCargo != null) {
            float supCap = tfCargo.getMaxCapacity();
            float fuelCap = tfCargo.getMaxFuel();
            float startSup = supCap > 1f ? Math.min(supCap * 0.45f, Math.max(100f, added * 35f)) : Math.max(100f, added * 35f);
            float startFuel = fuelCap > 1f ? Math.min(fuelCap * 0.70f, Math.max(100f, added * 45f)) : Math.max(100f, added * 45f);
            tfCargo.addSupplies(Math.round(startSup));
            tfCargo.addFuel(Math.round(startFuel));
            int crewNeed = Math.max(50, (int) Math.ceil(tfData.getMinCrew() * 1.25f));
            tfCargo.addCrew(crewNeed);
        }
        if (anchorLoc != null) {
            anchorLoc.addEntity(tf);
            float baseX = anchor != null && anchor.getLocation() != null ? anchor.getLocation().x : 0f;
            float baseY = anchor != null && anchor.getLocation() != null ? anchor.getLocation().y : 0f;
            double ang = Math.abs(slot.playerId % 12) * (Math.PI / 6.0);
            float dist = 160f + Math.abs(slot.playerId / 12) * 40f;
            tf.setLocation(baseX + (float) (Math.cos(ang) * dist), baseY + (float) (Math.sin(ang) * dist));
        }
        tf.forceSync();
        slot.fleet = tf;
        slot.lastLocationId = null;
        return tf;
    }

    private CampaignFleetAPI respawnEmergencyFleetForSlot(SectorAPI sector, PlayerSlot slot) {
        if (slot == null || sector == null) return null;
        if (slot.fleet != null && slot.fleet.getContainingLocation() != null) {
            slot.fleet.getContainingLocation().removeEntity(slot.fleet);
        }
        slot.fleet = null;
        CampaignFleetAPI anchor = sector.getPlayerFleet();
        LocationAPI anchorLoc = (anchor != null && anchor.getContainingLocation() != null)
                ? anchor.getContainingLocation() : sector.getHyperspace();
        CampaignFleetAPI tf = Global.getFactory().createEmptyFleet(Factions.PLAYER, slot.playerName + " 的求生特遣队", false);
        tf.addTag(TAG_TASK_FORCE);
        tf.addTag(TAG_PLAYER_PREFIX + slot.playerId);
        if (slot.playerName != null && !slot.playerName.isEmpty()) {
            tf.addTag(TAG_NAME_PREFIX + slot.playerName);
        }
        ensureTaskForceFlags(tf, findEncounterByTaskForce(tf) == null);
        FleetDataAPI tfData = tf.getFleetData();
        addFallbackShip(tfData, "lasher_Standard", true);
        addFallbackShip(tfData, "hound_Standard", false);
        tfData.ensureHasFlagship();
        tfData.syncIfNeeded();
        CargoAPI tfCargo = tf.getCargo();
        if (tfCargo != null) {
            tfCargo.addSupplies(60f);
            tfCargo.addFuel(60f);
            int crewNeed = Math.max(40, (int) Math.ceil(tfData.getMinCrew() * 1.25f));
            tfCargo.addCrew(crewNeed);
        }
        if (anchorLoc != null) {
            anchorLoc.addEntity(tf);
            float baseX = anchor != null && anchor.getLocation() != null ? anchor.getLocation().x : 0f;
            float baseY = anchor != null && anchor.getLocation() != null ? anchor.getLocation().y : 0f;
            double ang = Math.abs(slot.playerId % 12) * (Math.PI / 6.0);
            float dist = 160f + Math.abs(slot.playerId / 12) * 40f;
            tf.setLocation(baseX + (float) (Math.cos(ang) * dist), baseY + (float) (Math.sin(ang) * dist));
        }
        tf.forceSync();
        slot.fleet = tf;
        slot.lastLocationId = null;
        slot.rosterDirty = true;
        slot.rosterForceTeleport = true;
        slot.suppressFriendRosterUntilMs = System.currentTimeMillis() + 1000L;
        return tf;
    }

    private void handleChatSlashCommand(SectorAPI sector, PlayerSlot slot, String rawCmd) {
        if (sector == null || slot == null || rawCmd == null) return;
        String trimmed = rawCmd.trim();
        String low = trimmed.toLowerCase();
        if ("/help".equals(low) || "/?".equals(low)) {
            sendPrivateSystemChat(slot.playerId,
                    "可用指令：/bounty [accept|drop id]（全服悬赏） | /who（在线玩家） | /battles（并发战局） | /pay <昵称> <金额> | /respawn");
            return;
        }
        if ("/bounty".equals(low) || "/bounties".equals(low)) {
            long bNow = System.currentTimeMillis();
            boolean allowForce = (bNow - lastPlayerBountyForceRefreshMs >= 5_000L);
            if (allowForce) lastPlayerBountyForceRefreshMs = bNow;
            refreshServerBounties(sector, allowForce);
            syncBountiesToPlayer(sector, slot);
            if (activeBounties.isEmpty()) {
                sendPrivateSystemChat(slot.playerId, "当前全服悬赏板暂无可用悬赏目标。");
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("全服权威悬赏 (").append(activeBounties.size()).append(" 项)：");
            boolean first = true;
            for (ServerBounty b : activeBounties.values()) {
                if (!first) sb.append(" | ");
                first = false;
                boolean acc = b.acceptedByPlayers.contains(slot.playerName);
                sb.append("#").append(b.bountyId).append(" ").append(b.targetName)
                        .append("@").append(b.locationName).append("(").append(Math.round(b.x)).append(",").append(Math.round(b.y)).append(")")
                        .append("[").append(b.shipCount).append("舰, ").append(b.rewardCredits).append("C")
                        .append(acc ? ", 已接取" : "").append("]");
            }
            sendPrivateSystemChat(slot.playerId, sb.toString());
            return;
        }
        if (low.startsWith("/bounty accept ")) {
            int bid = parseIntSafe(trimmed.substring("/bounty accept ".length()).trim(), -1);
            handleBountyAction(sector, slot, (byte) 1, bid);
            return;
        }
        if (low.startsWith("/bounty drop ")) {
            int bid = parseIntSafe(trimmed.substring("/bounty drop ".length()).trim(), -1);
            handleBountyAction(sector, slot, (byte) 2, bid);
            return;
        }
        if ("/who".equals(low)) {
            StringBuilder sb = new StringBuilder();
            sb.append("在线玩家 (").append(slots.size()).append(" 人)：");
            boolean first = true;
            for (PlayerSlot s : slots.values()) {
                if (!first) sb.append(" | ");
                first = false;
                int ships = (s.fleet != null && s.fleet.getFleetData() != null) ? s.fleet.getFleetData().getNumMembers() : 0;
                String locName = (s.fleet != null && s.fleet.getContainingLocation() != null)
                        ? (s.fleet.getContainingLocation().isHyperspace() ? "超空间" : s.fleet.getContainingLocation().getName())
                        : "未知";
                sb.append(s.playerName).append("[").append(ships).append("舰@").append(locName)
                        .append(", ").append(Math.round(getEffectiveCredits(sector, s))).append("C]");
            }
            sendPrivateSystemChat(slot.playerId, sb.toString());
            return;
        }
        if ("/battles".equals(low)) {
            if (activeEncounters.isEmpty()) {
                sendPrivateSystemChat(slot.playerId, "当前无进行中的联机战局（" + workerManager.getStatusSummary() + "）。");
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("进行中战局 (").append(activeEncounters.size()).append(" 场)：");
            boolean first = true;
            for (ActiveDetachedEncounter enc : activeEncounters.values()) {
                if (!first) sb.append(" | ");
                first = false;
                sb.append("#").append(enc.encounterId).append(" ").append(enc.initiatorName)
                        .append(" vs ").append(enc.enemyName)
                        .append(enc.onWorker ? "(Worker)" : "(Main)");
            }
            sendPrivateSystemChat(slot.playerId, sb.toString());
            return;
        }
        if ("/respawn".equals(low)) {
            if (findEncounterByInitiator(slot.playerId) != null) {
                sendPrivateSystemChat(slot.playerId, "你当前正处于独立战局中，请先完成或中止战斗再使用 /respawn。");
                return;
            }
            long nowRespMs = System.currentTimeMillis();
            if (slot.lastRespawnMs > 0L && nowRespMs - slot.lastRespawnMs < 300_000L) {
                long remainSec = (300_000L - (nowRespMs - slot.lastRespawnMs) + 999L) / 1000L;
                sendPrivateSystemChat(slot.playerId, "/respawn 冷却中，请等待 " + remainSec + " 秒。");
                return;
            }
            int curShips = (slot.fleet != null && slot.fleet.isAlive() && slot.fleet.getFleetData() != null)
                    ? slot.fleet.getFleetData().getNumMembers() : 0;
            if (curShips > 1) {
                sendPrivateSystemChat(slot.playerId, "你当前仍拥有 " + curShips + " 艘舰船，仅在全军覆没或仅剩单舰时可使用 /respawn。");
                return;
            }
            slot.lastRespawnMs = nowRespMs;
            respawnEmergencyFleetForSlot(sector, slot);
            sendBattleNotice(slot.playerId, "[SS-MP] 已为你重建求生特遣队并传送至安全集结点。");
            sendPrivateSystemChat(slot.playerId, "求生特遣队已就绪（鞭击级 + 猎犬级 + 60补给/燃料）。");
            return;
        }
        if (low.startsWith("/pay ")) {
            if (config.campaignSharedWallet) {
                sendPrivateSystemChat(slot.playerId, "当前服务器为共享钱包模式，无法个人转账。");
                return;
            }
            String rest = trimmed.substring(5).trim();
            int sp = rest.lastIndexOf(' ');
            if (sp <= 0 || sp >= rest.length() - 1) {
                sendPrivateSystemChat(slot.playerId, "用法：/pay <目标玩家昵称> <星币数量>");
                return;
            }
            String targetName = rest.substring(0, sp).trim();
            String amtStr = rest.substring(sp + 1).trim();
            float amt;
            try {
                amt = Float.parseFloat(amtStr);
            } catch (NumberFormatException nfe) {
                sendPrivateSystemChat(slot.playerId, "无效转账金额：" + amtStr);
                return;
            }
            if (!Float.isFinite(amt) || amt < 1f || amt > 100_000_000f) {
                sendPrivateSystemChat(slot.playerId, "转账金额必须为 1 到 100000000 之间的数字。");
                return;
            }
            float transferAmt = Math.round(amt);
            if (targetName.equalsIgnoreCase(slot.playerName)) {
                sendPrivateSystemChat(slot.playerId, "不能向自己转账。");
                return;
            }
            if (slot.credits < transferAmt) {
                sendPrivateSystemChat(slot.playerId, "余额不足（当前星币：" + Math.round(slot.credits) + " C）。");
                return;
            }
            PlayerSlot onlineTarget = null;
            for (PlayerSlot s : slots.values()) {
                if (targetName.equalsIgnoreCase(s.playerName)) {
                    onlineTarget = s;
                    break;
                }
            }
            if (onlineTarget != null) {
                slot.credits -= transferAmt;
                onlineTarget.credits += transferAmt;
                saveSlotProfile(sector, slot);
                saveSlotProfile(sector, onlineTarget);
                sendPrivateSystemChat(slot.playerId, "已向 " + onlineTarget.playerName + " 转账 " + (int) transferAmt
                        + " C（剩余 " + Math.round(slot.credits) + " C）。");
                sendPrivateSystemChat(onlineTarget.playerId, "收到来自 " + slot.playerName + " 的转账 "
                        + (int) transferAmt + " C（当前 " + Math.round(onlineTarget.credits) + " C）。");
                return;
            }
            Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
            String offlineKey = null;
            for (String key : profiles.keySet()) {
                if (targetName.equalsIgnoreCase(key)) {
                    offlineKey = key;
                    break;
                }
            }
            if (offlineKey == null) {
                sendPrivateSystemChat(slot.playerId, "未找到玩家档案：" + targetName);
                return;
            }
            HashMap<String, Object> prof = profiles.get(offlineKey);
            float curTarget = readFloat(prof, "credits", defaultStartingCredits(sector));
            slot.credits -= transferAmt;
            prof.put("credits", Float.valueOf(curTarget + transferAmt));
            saveSlotProfile(sector, slot);
            sendPrivateSystemChat(slot.playerId, "已向离线玩家 " + offlineKey + " 转账 " + (int) transferAmt
                    + " C（剩余 " + Math.round(slot.credits) + " C）。");
            return;
        }
        sendPrivateSystemChat(slot.playerId, "未知指令：" + trimmed + "（发送 /help 查看可用指令）");
    }

    private void sendPrivateSystemChat(int playerId, String msg) {
        if (playerId <= 0 || msg == null || msg.isEmpty()) return;
        ShadowCampaignState.ShadowCmd chat = new ShadowCampaignState.ShadowCmd();
        chat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
        chat.paramByte = 2;
        chat.fromPlayerId = playerId;
        chat.fromPlayerName = "系统";
        chat.targetEntityId = msg;
        net.sendLocalShadowCmd(playerId, chat);
    }

    public synchronized String getBountiesSummary(boolean forceRefresh) {
        if (!isActive()) {
            return "Campaign: INACTIVE";
        }
        SectorAPI sector = engine.getSector();
        if (forceRefresh) {
            refreshServerBounties(sector, true);
            broadcastBountiesToAll(sector);
        }
        if (activeBounties.isEmpty()) {
            return "[ss-server] No active server bounties.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("[ss-server] Active Bounties (").append(activeBounties.size()).append("):\n");
        for (ServerBounty b : activeBounties.values()) {
            sb.append("  #").append(b.bountyId).append(": ").append(b.targetName)
                    .append(" @ ").append(b.locationName)
                    .append(" (").append(Math.round(b.x)).append(",").append(Math.round(b.y)).append(")")
                    .append(" | ships=").append(b.shipCount)
                    .append(" | reward=").append(b.rewardCredits).append(" C")
                    .append(" | accepted=").append(b.acceptedByPlayers.size()).append('\n');
        }
        return sb.toString().trim();
    }

    private PlayerSlot findOnlineSlotByName(String playerName) {
        if (playerName == null || playerName.isEmpty()) return null;
        for (PlayerSlot s : slots.values()) {
            if (playerName.equalsIgnoreCase(s.playerName)) return s;
        }
        return null;
    }

    private ServerBounty findBountyByFleetId(String fleetId) {
        if (fleetId == null || fleetId.isEmpty()) return null;
        for (ServerBounty b : activeBounties.values()) {
            if (fleetId.equals(b.fleetId)) return b;
        }
        return null;
    }

    private static CampaignFleetAPI findLiveFleetById(SectorAPI sector, String fleetId) {
        if (sector == null || fleetId == null || fleetId.isEmpty()) return null;
        for (LocationAPI loc : collectAllLocations(sector)) {
            if (loc == null) continue;
            SectorEntityToken tok = loc.getEntityById(fleetId);
            if (tok instanceof CampaignFleetAPI && tok.isAlive()) {
                return (CampaignFleetAPI) tok;
            }
        }
        return null;
    }

    private boolean refreshServerBounties(SectorAPI sector, boolean force) {
        if (sector == null) return false;
        long nowMs = System.currentTimeMillis();
        if (!force && nowMs - lastBountyRefreshMs < 2_000L && !activeBounties.isEmpty()) {
            return false;
        }
        lastBountyRefreshMs = nowMs;
        boolean changed = false;

        Iterator<Map.Entry<Integer, ServerBounty>> it = activeBounties.entrySet().iterator();
        while (it.hasNext()) {
            ServerBounty b = it.next().getValue();
            if (nowMs - b.createdAtMs > 1_800_000L && b.acceptedByPlayers.isEmpty()) {
                it.remove();
                changed = true;
                continue;
            }
            CampaignFleetAPI live = findLiveFleetById(sector, b.fleetId);
            if (live == null || selectCombatMembers(live).isEmpty()) {
                it.remove();
                changed = true;
                continue;
            }
            LocationAPI loc = live.getContainingLocation();
            boolean newHyper = loc != null && loc.isHyperspace();
            String newLocId = newHyper ? "hyperspace" : (loc != null && loc.getId() != null ? loc.getId() : "unknown");
            if (!newLocId.equals(b.locationId)) {
                changed = true;
            }
            b.hyperspace = newHyper;
            b.locationId = newLocId;
            b.locationName = newHyper ? "超空间" : (loc != null && loc.getName() != null ? loc.getName() : b.locationId);
            if (live.getLocation() != null) {
                float dx = live.getLocation().x - b.x;
                float dy = live.getLocation().y - b.y;
                if (dx * dx + dy * dy > 800f * 800f) {
                    changed = true;
                }
                b.x = live.getLocation().x;
                b.y = live.getLocation().y;
            }
            int newCount = selectCombatMembers(live).size();
            if (newCount != b.shipCount) {
                changed = true;
            }
            b.shipCount = newCount;
        }

        if (activeBounties.size() < 4) {
            FactionAPI playerFaction = sector.getFaction(Factions.PLAYER);
            CampaignFleetAPI hostFleet = sector.getPlayerFleet();
            List<LocationAPI> ordered = new ArrayList<>();
            if (sector.getStarSystems() != null) ordered.addAll(sector.getStarSystems());
            Collections.shuffle(ordered);
            if (sector.getHyperspace() != null) ordered.add(sector.getHyperspace());
            for (LocationAPI loc : ordered) {
                if (activeBounties.size() >= 4) break;
                if (loc == null || loc.getFleets() == null) continue;
                for (CampaignFleetAPI f : loc.getFleets()) {
                    if (activeBounties.size() >= 4) break;
                    if (f == null || !f.isAlive() || f.isHidden() || f == hostFleet
                            || f.hasTag(TAG_TASK_FORCE) || f.isStationMode()
                            || f.getBattle() != null || findEncounterByEnemy(f) != null) {
                        continue;
                    }
                    String fid = f.getId();
                    if (fid == null || fid.isEmpty() || findBountyByFleetId(fid) != null
                            || completedBountyFleetIds.contains(fid)) {
                        continue;
                    }
                    boolean hostile = (playerFaction != null && f.getFaction() != null)
                            ? playerFaction.isHostileTo(f.getFaction())
                            : (hostFleet != null && f.isHostileTo(hostFleet));
                    if (!hostile) continue;
                    List<FleetMemberAPI> combat = selectCombatMembers(f);
                    if (combat.isEmpty()) continue;

                    float dp = 0f;
                    for (FleetMemberAPI m : combat) {
                        dp += Math.max(4f, m.getDeploymentPointsCost());
                    }
                    ServerBounty nb = new ServerBounty();
                    nb.bountyId = nextBountyId++;
                    nb.fleetId = fid;
                    nb.targetName = (f.getName() != null && !f.getName().isEmpty()) ? f.getName() : "敌对悬赏目标";
                    nb.factionId = f.getFaction() != null && f.getFaction().getId() != null ? f.getFaction().getId() : "";
                    nb.issuerFactionId = Factions.INDEPENDENT;
                    nb.hyperspace = loc.isHyperspace();
                    nb.locationId = nb.hyperspace ? "hyperspace" : (loc.getId() != null ? loc.getId() : "unknown");
                    nb.locationName = nb.hyperspace ? "超空间" : (loc.getName() != null ? loc.getName() : nb.locationId);
                    nb.x = f.getLocation() != null ? f.getLocation().x : 0f;
                    nb.y = f.getLocation() != null ? f.getLocation().y : 0f;
                    nb.shipCount = combat.size();
                    nb.totalDp = dp;
                    nb.rewardCredits = Math.max(15000, Math.min(250000, Math.round(dp * 1200f / 1000f) * 1000));
                    nb.createdAtMs = nowMs;
                    activeBounties.put(nb.bountyId, nb);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private void syncBountiesToPlayer(SectorAPI sector, PlayerSlot slot) {
        if (sector == null || slot == null) return;
        ShadowCampaignState.ShadowCmd clear = new ShadowCampaignState.ShadowCmd();
        clear.cmdType = ShadowCampaignState.CMD_BOUNTY_SYNC;
        clear.paramByte = 0;
        clear.locationSeq = 0;
        net.sendLocalShadowCmd(slot.playerId, clear);
        for (ServerBounty b : activeBounties.values()) {
            net.sendLocalShadowCmd(slot.playerId, buildBountySyncCmd(b, slot.playerName));
        }
    }

    private void broadcastBountiesToAll(SectorAPI sector) {
        for (PlayerSlot s : slots.values()) {
            syncBountiesToPlayer(sector, s);
        }
    }

    private static ShadowCampaignState.ShadowCmd buildBountySyncCmd(ServerBounty b, String playerName) {
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_BOUNTY_SYNC;
        cmd.paramByte = (byte) (playerName != null && b.acceptedByPlayers.contains(playerName) ? 2 : 1);
        cmd.locationSeq = b.bountyId;
        cmd.x = b.x;
        cmd.y = b.y;
        cmd.fromPlayerId = b.rewardCredits;
        String safeLocName = (b.locationName != null ? b.locationName : "未知星域").replace('|', '/');
        String safeLocId = (b.locationId != null ? b.locationId : "unknown").replace('|', '/');
        String safeTarget = (b.targetName != null ? b.targetName : "敌对舰队").replace('|', '/');
        cmd.fromPlayerName = safeLocName + "|" + (b.hyperspace ? "1" : "0") + "|" + safeLocId;
        cmd.targetEntityId = safeTarget + "|" + b.shipCount + "|" + b.acceptedByPlayers.size();
        return cmd;
    }

    private void handleBountyAction(SectorAPI sector, PlayerSlot slot, byte action, int bountyId) {
        if (sector == null || slot == null) return;
        if (action == 0) {
            refreshServerBounties(sector, true);
            syncBountiesToPlayer(sector, slot);
            return;
        }
        ServerBounty b = activeBounties.get(bountyId);
        if (b == null) {
            sendPrivateSystemChat(slot.playerId, "未找到悬赏编号 #" + bountyId + "（可能已被清剿或过期）。");
            syncBountiesToPlayer(sector, slot);
            return;
        }
        if (action == 1) {
            b.acceptedByPlayers.add(slot.playerName);
            refreshServerBounties(sector, false);
            sendBattleNotice(slot.playerId, "[SS-MP] 已接取全服悬赏 #" + b.bountyId + "：" + b.targetName
                    + " | 坐标：" + b.locationName + " (" + Math.round(b.x) + ", " + Math.round(b.y)
                    + ") | 赏金 " + b.rewardCredits + " C");
            sendPrivateSystemChat(slot.playerId, "已接取悬赏 #" + b.bountyId + "：" + b.targetName
                    + " @ " + b.locationName + " (" + Math.round(b.x) + "," + Math.round(b.y) + ")，击毁全额赏金 " + b.rewardCredits + " C。");
            broadcastBountiesToAll(sector);
        } else if (action == 2) {
            b.acceptedByPlayers.remove(slot.playerName);
            sendPrivateSystemChat(slot.playerId, "已放弃悬赏 #" + b.bountyId + "：" + b.targetName + "。");
            broadcastBountiesToAll(sector);
        }
    }

    private void handleMissionReward(SectorAPI sector, PlayerSlot slot, ShadowCampaignState.ShadowCmd cmd) {
        if (sector == null || slot == null || cmd == null) return;
        long nowMs = System.currentTimeMillis();
        if (nowMs - slot.missionRewardWindowMs >= 5_000L) {
            slot.missionRewardWindowMs = nowMs;
            slot.missionRewardCount = 0;
        }
        if (slot.missionRewardCount >= 10) return;
        slot.missionRewardCount++;

        float delta = cmd.x;
        if (!Float.isFinite(delta) || Math.abs(delta) < 1f) return;
        delta = Math.max(-500_000f, Math.min(500_000f, delta));
        adjustEffectiveCredits(sector, slot, delta);
        String label = (cmd.targetEntityId != null && !cmd.targetEntityId.trim().isEmpty())
                ? cmd.targetEntityId.trim() : "任务/探索结算";
        System.out.println("[ss-server] Mission/non-market credit sync for " + slot.playerName
                + ": delta=" + Math.round(delta) + " C (" + label + ")");
    }

    private static void addFallbackShip(FleetDataAPI fd, String variantId, boolean flagship) {
        try {
            ShipVariantAPI v = Global.getSettings().getVariant(variantId);
            if (v == null) return;
            v = v.clone();
            v.setSource(VariantSource.REFIT);
            FleetMemberAPI m = Global.getSettings().createFleetMember(FleetMemberType.SHIP, v);
            m.setOwner(0);
            m.setAlly(false);
            m.setFlagship(flagship, false);
            fd.addFleetMember(m);
        } catch (Throwable ignored) {
        }
    }

    private CampaignFleetAPI findExistingFleetFor(SectorAPI sector, PlayerSlot slot) {
        if (sector == null || slot == null) return null;
        for (LocationAPI loc : collectAllLocations(sector)) {
            for (CampaignFleetAPI f : loc.getFleets()) {
                if (f != null && f.hasTag(TAG_TASK_FORCE) && matchesSlotTags(f, slot)) {
                    ensureTaskForceFlags(f, findEncounterByTaskForce(f) == null);
                    return f;
                }
            }
        }
        return null;
    }

    private static boolean matchesSlotTags(CampaignFleetAPI fleet, PlayerSlot slot) {
        if (slot.playerName != null && !slot.playerName.isEmpty()) {
            return fleet.hasTag(TAG_NAME_PREFIX + slot.playerName);
        }
        return fleet.hasTag(TAG_PLAYER_PREFIX + slot.playerId);
    }

    private static List<LocationAPI> collectAllLocations(SectorAPI sector) {
        List<LocationAPI> list = new ArrayList<>();
        if (sector.getHyperspace() != null) list.add(sector.getHyperspace());
        if (sector.getStarSystems() != null) list.addAll(sector.getStarSystems());
        return list;
    }

    private static void ensureTaskForceFlags(CampaignFleetAPI tf, boolean vulnerableToEnemies) {
        tf.setNoFactionInName(true);
        tf.setDoNotAdvanceAI(true);
        tf.setNoAutoDespawn(true);
        tf.clearAssignments();
        if (tf.getAI() != null) {
            tf.setAI(null);
        }
        tf.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        tf.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
        tf.setNoEngaging(999999f);
        String[] abilities = new String[] {
                Abilities.SUSTAINED_BURN,
                Abilities.EMERGENCY_BURN,
                Abilities.GO_DARK,
                Abilities.SENSOR_BURST,
                Abilities.TRANSPONDER
        };
        for (String id : abilities) {
            if (tf.getAbility(id) == null) tf.addAbility(id);
        }
    }

    private void startDetachedEncounter(SectorAPI sector, PlayerSlot slot, CampaignFleetAPI enemy) {
        CampaignFleetAPI tf = slot.fleet;
        if (tf == null || !tf.isAlive() || enemy == null || !enemy.isAlive()
                || findEncounterByTaskForce(tf) != null || findEncounterByEnemy(enemy) != null) {
            return;
        }

        List<FleetMemberAPI> teamAMembers = selectCombatMembers(tf);
        List<FleetMemberAPI> teamBMembers = selectCombatMembers(enemy);
        if (teamAMembers.isEmpty() || teamBMembers.isEmpty()) {
            sendBattleNotice(slot.playerId, "[SS-MP] 双方无可出战的作战舰船，无法开战。");
            return;
        }

        int encounterId = ++nextEncounterId;
        ActiveDetachedEncounter enc = new ActiveDetachedEncounter();
        enc.encounterId = encounterId;
        enc.initiatorPlayerId = slot.playerId;
        enc.initiatorName = slot.playerName;
        enc.enemyName = enemy.getName() != null ? enemy.getName() : "敌方舰队";
        enc.title = (tf.getName() != null ? tf.getName() : slot.playerName) + " vs " + enc.enemyName;
        enc.taskForce = tf;
        enc.enemyFleet = enemy;
        enc.enemyPrevDoNotAdvanceAI = Boolean.TRUE.equals(enemy.isDoNotAdvanceAI());
        enc.enemyPrevIgnores = enemy.getMemoryWithoutUpdate().is(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        enc.enemyPrevIgnoredBy = enemy.getMemoryWithoutUpdate().is(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
        enc.baseTeamAMembers.addAll(teamAMembers);
        enc.baseTeamBMembers.addAll(teamBMembers);

        CampaignBattleBundle bundle = buildDetachedEncounterBundle(tf, enemy, enc);

        enemy.setDoNotAdvanceAI(true);
        enemy.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
        enemy.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
        holdFleetFrozen(enemy);
        holdFleetFrozen(tf);

        boolean canRunInProcess = !net.isCampaignBattleActive() && findFirstInProcessEncounter() == null;
        if (canRunInProcess) {
            enc.onWorker = false;
            activeEncounters.put(encounterId, enc);
            if (net.startLocalDetachedBattle(encounterId, slot.playerId, slot.playerName, enc.title, bundle)) {
                enc.inviteSent = true;
                return;
            }
            activeEncounters.remove(encounterId);
            unfreezeEncounter(enc, false);
            sendBattleNotice(slot.playerId, "[SS-MP] 主战局准备失败，请稍后重试。");
            return;
        }

        if (config.campaignMaxBattleWorkers <= 0) {
            unfreezeEncounter(enc, false);
            sendBattleNotice(slot.playerId, "[SS-MP] 当前已有一场战役联机战局正在进行，且服务端未启用并发战斗 Worker。");
            return;
        }

        int workerPort = workerManager.dispatchEncounter(encounterId, slot.playerId, slot.playerName, enc.title, bundle);
        if (workerPort <= 0) {
            unfreezeEncounter(enc, false);
            sendBattleNotice(slot.playerId, "[SS-MP] 当前并发战斗服务器槽位已满，请稍后再发起拦截。");
            return;
        }
        enc.onWorker = true;
        enc.workerPort = workerPort;
        enc.inviteSent = false;
        activeEncounters.put(encounterId, enc);
        sendBattleNotice(slot.playerId, "[SS-MP] 正在为你的特遣队准备独立并发战斗分服（场次 #" + encounterId + "）...");
    }

    private ActiveDetachedEncounter findEncounterByTaskForce(CampaignFleetAPI tf) {
        if (tf == null) return null;
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.taskForce == tf) return enc;
        }
        return null;
    }

    private ActiveDetachedEncounter findEncounterByEnemy(CampaignFleetAPI enemy) {
        if (enemy == null) return null;
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.enemyFleet == enemy) return enc;
        }
        return null;
    }

    private ActiveDetachedEncounter findEncounterByInitiator(int playerId) {
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.initiatorPlayerId == playerId) return enc;
        }
        return null;
    }

    private ActiveDetachedEncounter findFirstInProcessEncounter() {
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (!enc.onWorker) return enc;
        }
        return null;
    }

    private void broadcastWorkerEncounterInvite(ActiveDetachedEncounter enc) {
        for (Integer subId : net.getShadowSubscriberIds()) {
            ShadowCampaignState.ShadowCmd invite = new ShadowCampaignState.ShadowCmd();
            invite.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
            invite.paramByte = (byte) (subId == enc.initiatorPlayerId ? 1 : 2);
            invite.locationSeq = enc.encounterId;
            invite.targetEntityId = enc.title;
            net.sendLocalShadowCmd(subId, invite);
        }
    }

    private void broadcastCloseInvite(int encounterId) {
        ShadowCampaignState.ShadowCmd close = new ShadowCampaignState.ShadowCmd();
        close.cmdType = ShadowCampaignState.CMD_BATTLE_INVITE;
        close.paramByte = 3;
        close.locationSeq = encounterId;
        close.targetEntityId = "";
        net.sendLocalShadowCmd(0, close);
    }

    private void abortSingleEncounter(ActiveDetachedEncounter enc, boolean calmEnemy) {
        if (enc == null) return;
        activeEncounters.remove(enc.encounterId);
        unfreezeEncounter(enc, calmEnemy);
        broadcastCloseInvite(enc.encounterId);
        if (enc.onWorker) {
            workerManager.abortEncounter(enc.encounterId);
            sendBattleNotice(0, "[SS-MP] " + enc.initiatorName + " 的特遣队独立战局已取消，双方舰队恢复行动。");
        } else {
            net.abortLocalDetachedBattle(enc.encounterId);
        }
    }

    private void abortAndUnfreezeAllEncounters() {
        if (activeEncounters.isEmpty()) return;
        List<ActiveDetachedEncounter> snapshot = new ArrayList<>(activeEncounters.values());
        for (ActiveDetachedEncounter enc : snapshot) {
            abortSingleEncounter(enc, true);
        }
    }

    private void unfreezeEncounter(ActiveDetachedEncounter enc, boolean calmEnemy) {
        if (enc == null) return;
        long nowMs = System.currentTimeMillis();
        CampaignFleetAPI enemy = enc.enemyFleet;
        if (enemy != null && enemy.isAlive()) {
            if (enemy.getId() != null) {
                enemyCooldownUntilMs.put(enemy.getId(), nowMs + 8000L);
            }
            enemy.setDoNotAdvanceAI(enc.enemyPrevDoNotAdvanceAI);
            if (enc.enemyPrevIgnores) {
                enemy.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORES_OTHER_FLEETS, true);
            } else {
                enemy.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
            }
            if (enc.enemyPrevIgnoredBy) {
                enemy.getMemoryWithoutUpdate().set(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS, true);
            } else {
                enemy.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS);
            }
            if (calmEnemy) {
                enemy.setNoEngaging(6f);
            }
        }
    }

    private static List<FleetMemberAPI> selectCombatMembers(CampaignFleetAPI fleet) {
        List<FleetMemberAPI> all = fleet.getFleetData().getMembersListCopy();
        List<FleetMemberAPI> sorted = new ArrayList<>();
        FleetMemberAPI flagship = fleet.getFlagship();
        if (flagship != null && !flagship.isMothballed() && !flagship.isFighterWing() && flagship.canBeDeployedForCombat()) {
            sorted.add(flagship);
        }
        List<FleetMemberAPI> rest = new ArrayList<>();
        for (FleetMemberAPI m : all) {
            if (m == null || m == flagship || m.isMothballed() || m.isFighterWing()) continue;
            if (!m.canBeDeployedForCombat()) continue;
            rest.add(m);
        }
        rest.sort((a, b) -> Float.compare(b.getDeploymentPointsCost(), a.getDeploymentPointsCost()));
        sorted.addAll(rest);
        if (sorted.isEmpty()) {
            for (FleetMemberAPI m : all) {
                if (m != null && !m.isMothballed() && !m.isFighterWing()) {
                    sorted.add(m);
                    break;
                }
            }
        }

        List<FleetMemberAPI> chosen = new ArrayList<>();
        float dpSum = 0f;
        for (FleetMemberAPI m : sorted) {
            float dp = Math.max(2f, m.getDeploymentPointsCost());
            if (!chosen.isEmpty() && (chosen.size() >= 12 || dpSum + dp > 240f)) break;
            chosen.add(m);
            dpSum += dp;
        }
        return chosen;
    }

    private static CampaignBattleBundle buildDetachedEncounterBundle(
            CampaignFleetAPI tf, CampaignFleetAPI enemy, ActiveDetachedEncounter enc) {
        enc.teamAMembersByShipId.clear();
        enc.teamBMembersByShipId.clear();

        CampaignBattleBundle bundle = new CampaignBattleBundle();
        bundle.mapHalfWidth = 7000f;
        bundle.mapHalfHeight = 6000f;
        bundle.teamACommander = MemberCodec.capturePerson(tf.getCommander());
        bundle.teamBCommander = MemberCodec.capturePerson(enemy.getCommander());

        int nextShipId = 1;
        nextShipId = appendLineMembers(bundle, enc.baseTeamAMembers, (byte) 0, -2100f, 90f, nextShipId, false, "[特遣队] ", enc.teamAMembersByShipId);
        appendLineMembers(bundle, enc.baseTeamBMembers, (byte) 1, 2200f, 270f, nextShipId, false, "", enc.teamBMembersByShipId);
        return bundle;
    }

    private static int appendLineMembers(
            CampaignBattleBundle bundle, List<FleetMemberAPI> members,
            byte teamId, float baseY, float facing, int nextShipId,
            boolean allyFlag, String namePrefix,
            Map<Integer, FleetMemberAPI> mapOut) {
        int count = members.size();
        float spacing = 520f;
        float startX = -0.5f * (count - 1) * spacing;
        for (int i = 0; i < count; i++) {
            FleetMemberAPI m = members.get(i);
            int shipId = nextShipId++;
            int row = i / 6;
            int col = i % 6;
            int rowSize = Math.min(6, count - row * 6);
            float rowStartX = -0.5f * (rowSize - 1) * spacing;
            float x = (count <= 6) ? (startX + i * spacing) : (rowStartX + col * spacing);
            float y = baseY + (teamId == 0 ? -row * 520f : row * 520f);
            CampaignBattleBundle.MemberData md = MemberCodec.captureFleetMember(shipId, teamId, m, x, y, facing, allyFlag);
            if (namePrefix != null && !namePrefix.isEmpty() && !md.shipName.startsWith(namePrefix)) {
                md.shipName = namePrefix + md.shipName;
            }
            if (md.memberId.isEmpty()) {
                md.memberId = "mp_det_" + shipId;
            }
            bundle.members.add(md);
            mapOut.put(shipId, m);
        }
        return nextShipId;
    }

    private void syncSlot(SectorAPI sector, PlayerSlot slot, long nowNs) {
        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        CampaignFleetAPI tf = slot.fleet;
        LocationAPI loc = (tf != null && tf.getContainingLocation() != null)
                ? tf.getContainingLocation()
                : (hostFleet != null ? hostFleet.getContainingLocation() : sector.getHyperspace());
        if (loc == null) return;

        String locId = loc.getId() != null ? loc.getId() : (loc.isHyperspace() ? "hyperspace" : loc.getName());
        Vector2f refPos = (tf != null && tf.getLocation() != null)
                ? tf.getLocation()
                : (hostFleet != null && hostFleet.getLocation() != null ? hostFleet.getLocation() : new Vector2f());
        if (!locId.equals(slot.lastLocationId)) {
            slot.lastLocationId = locId;
            slot.locationSeq++;
            slot.lastOrbitSyncNs = nowNs;
            ShadowCampaignState.ShadowSystemData sysData = captureSameSaveOrbitSync(loc, slot.playerId, slot.locationSeq, refPos);
            net.sendLocalShadowSystem(slot.playerId, sysData);
        } else if (slot.sameSaveMode) {
            long orbitIntervalNs = engine.isFastForward() ? 500_000_000L : 2_000_000_000L;
            if (nowNs - slot.lastOrbitSyncNs >= orbitIntervalNs) {
                slot.lastOrbitSyncNs = nowNs;
                net.sendLocalShadowSystem(slot.playerId,
                        captureSameSaveOrbitSync(loc, slot.playerId, slot.locationSeq, refPos));
            }
        }

        net.sendLocalShadowTick(slot.playerId, captureTick(sector, loc, slot));
    }

    private ShadowCampaignState.ShadowTickData captureTick(SectorAPI sector, LocationAPI loc, PlayerSlot slot) {
        ShadowCampaignState.ShadowTickData t = new ShadowCampaignState.ShadowTickData();
        t.targetPlayerId = slot.playerId;
        t.locationSeq = slot.locationSeq;
        t.clockPaused = engine.isPaused();
        t.clockFastForward = engine.isFastForward();
        if (sector.getClock() != null) {
            t.dateText = sector.getClock().getShortDate();
            t.clockTimestamp = sector.getClock().getCal() != null
                    ? sector.getClock().getCal().getTimeInMillis()
                    : sector.getClock().getTimestamp();
        }
        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        t.credits = getEffectiveCredits(sector, slot);

        CampaignFleetAPI tf = slot.fleet;
        t.hasTaskForce = tf != null && tf.isAlive();
        Vector2f refPos = (t.hasTaskForce && tf.getLocation() != null)
                ? tf.getLocation()
                : (hostFleet != null && hostFleet.getLocation() != null ? hostFleet.getLocation() : new Vector2f());

        if (t.hasTaskForce) {
            t.tfSupplies = tf.getCargo().getSupplies();
            t.tfMaxSupplies = Math.max(1f, tf.getCargo().getMaxCapacity());
            t.tfFuel = tf.getCargo().getFuel();
            t.tfMaxFuel = Math.max(1f, tf.getCargo().getMaxFuel());
            t.tfBurnLevel = tf.getFleetData().getBurnLevel();
            t.tfShipCount = tf.getFleetData().getNumMembers();
            t.tfAbilityFlags = captureAbilityFlags(tf);
            ActiveDetachedEncounter tfEnc = findEncounterByTaskForce(tf);
            t.tfStatusText = tfEnc != null
                    ? ("独立交战中：" + tfEnc.enemyName)
                    : "服务器实时同步中";
            t.fleets.add(captureFleetEntry(tf, ShadowCampaignState.ROLE_SELF, false));
        } else {
            t.tfStatusText = "待分配舰船";
        }

        Set<String> addedAllyIds = new HashSet<>();
        for (PlayerSlot other : slots.values()) {
            if (other.playerId == slot.playerId || other.fleet == null || !other.fleet.isAlive()) continue;
            if (other.fleet.getContainingLocation() == loc && t.fleets.size() < ShadowCampaignState.MAX_FLEETS) {
                ShadowCampaignState.FleetEntry fe = captureFleetEntry(other.fleet, ShadowCampaignState.ROLE_ALLY_TF, false);
                if (findEncounterByTaskForce(other.fleet) != null && !fe.name.startsWith("[交战中]")) {
                    fe.name = "[交战中] " + fe.name;
                }
                if (fe.id != null && !fe.id.isEmpty()) addedAllyIds.add(fe.id);
                t.fleets.add(fe);
            }
        }
        for (ActiveDetachedEncounter enc : activeEncounters.values()) {
            if (enc.taskForce == null || !enc.taskForce.isAlive() || enc.taskForce == tf) continue;
            if (enc.taskForce.getContainingLocation() == loc && t.fleets.size() < ShadowCampaignState.MAX_FLEETS) {
                String tfId = enc.taskForce.getId() != null ? enc.taskForce.getId() : "";
                if (!tfId.isEmpty() && addedAllyIds.add(tfId)) {
                    ShadowCampaignState.FleetEntry fe = captureFleetEntry(enc.taskForce, ShadowCampaignState.ROLE_ALLY_TF, false);
                    if (!fe.name.startsWith("[交战中]")) {
                        fe.name = "[交战中] " + fe.name;
                    }
                    t.fleets.add(fe);
                }
            }
        }

        List<CampaignFleetAPI> npcs = new ArrayList<>();
        FactionAPI playerFaction = sector.getFaction(Factions.PLAYER);
        for (CampaignFleetAPI f : loc.getFleets()) {
            if (f == null || !f.isAlive() || f.isHidden() || f == hostFleet || f.hasTag(TAG_TASK_FORCE)) {
                continue;
            }
            if (loc.isHyperspace() && Misc.getDistance(refPos, f.getLocation()) > 14000f) {
                continue;
            }
            npcs.add(f);
        }
        npcs.sort(Comparator.comparingDouble(f -> Misc.getDistance(refPos, f.getLocation())));
        for (CampaignFleetAPI f : npcs) {
            if (t.fleets.size() >= ShadowCampaignState.MAX_FLEETS) break;
            boolean hostile = (playerFaction != null && f.getFaction() != null)
                    ? playerFaction.isHostileTo(f.getFaction())
                    : (hostFleet != null && f.isHostileTo(hostFleet));
            ShadowCampaignState.FleetEntry fe = captureFleetEntry(f, ShadowCampaignState.ROLE_NPC, hostile);
            if (findEncounterByEnemy(f) != null && !fe.name.startsWith("[交战中]")) {
                fe.name = "[交战中] " + fe.name;
            }
            t.fleets.add(fe);
        }
        return t;
    }

    private static ShadowCampaignState.ShadowSystemData captureSameSaveOrbitSync(
            LocationAPI loc, int targetPlayerId, int seq, Vector2f refCenter) {
        ShadowCampaignState.ShadowSystemData d = new ShadowCampaignState.ShadowSystemData();
        d.targetPlayerId = targetPlayerId;
        d.locationSeq = seq;
        d.hyperspace = loc.isHyperspace();
        d.locationId = loc.getId() != null ? loc.getId() : (loc.isHyperspace() ? "hyperspace" : "");
        d.locationName = loc.isHyperspace() ? "超空间 (Hyperspace)" : (loc.getName() != null ? loc.getName() : "未知星系");
        Set<String> seenIds = new HashSet<>();
        if (loc.isHyperspace()) {
            List<SectorEntityToken> hyperJumps = new ArrayList<>();
            for (SectorEntityToken tok : loc.getJumpPoints()) {
                if (tok == null) continue;
                if (refCenter != null && Misc.getDistance(refCenter, tok.getLocation()) > 18000f) continue;
                hyperJumps.add(tok);
            }
            if (refCenter != null) {
                hyperJumps.sort(Comparator.comparingDouble(e -> Misc.getDistance(refCenter, e.getLocation())));
            }
            for (SectorEntityToken tok : hyperJumps) {
                appendSameSaveBody(d.bodies, seenIds, tok);
                if (d.bodies.size() >= ShadowCampaignState.MAX_BODIES) return d;
            }
            List<SectorEntityToken> hyperCustoms = new ArrayList<>();
            for (CustomCampaignEntityAPI ce : loc.getCustomEntities()) {
                if (ce == null) continue;
                if (refCenter != null && Misc.getDistance(refCenter, ce.getLocation()) > 18000f) continue;
                hyperCustoms.add(ce);
            }
            if (refCenter != null) {
                hyperCustoms.sort(Comparator.comparingDouble(e -> Misc.getDistance(refCenter, e.getLocation())));
            }
            for (SectorEntityToken ce : hyperCustoms) {
                appendSameSaveBody(d.bodies, seenIds, ce);
                if (d.bodies.size() >= ShadowCampaignState.MAX_BODIES) return d;
            }
            return d;
        }
        for (PlanetAPI p : loc.getPlanets()) {
            if (p == null) continue;
            appendSameSaveBody(d.bodies, seenIds, p);
        }
        for (SectorEntityToken tok : loc.getJumpPoints()) {
            appendSameSaveBody(d.bodies, seenIds, tok);
        }
        for (SectorEntityToken tok : loc.getOrbitalStations()) {
            appendSameSaveBody(d.bodies, seenIds, tok);
        }
        for (CustomCampaignEntityAPI ce : loc.getCustomEntities()) {
            appendSameSaveBody(d.bodies, seenIds, ce);
        }
        for (CampaignTerrainAPI terrain : loc.getTerrainCopy()) {
            if (terrain != null && terrain.getOrbit() != null && terrain.getCircularOrbitRadius() > 0f) {
                appendSameSaveBody(d.bodies, seenIds, terrain);
            }
        }
        return d;
    }

    private static void appendSameSaveBody(
            List<ShadowCampaignState.BodyEntry> out, Set<String> seenIds, SectorEntityToken e) {
        if (out.size() >= ShadowCampaignState.MAX_BODIES || e == null) return;
        String id = e.getId();
        if (id == null || id.isEmpty() || !seenIds.add(id)) return;
        ShadowCampaignState.BodyEntry b = new ShadowCampaignState.BodyEntry();
        b.id = id;
        b.x = e.getLocation().x;
        b.y = e.getLocation().y;
        float orbitRadius = e.getOrbit() != null ? e.getCircularOrbitRadius() : 0f;
        b.radius = orbitRadius;
        b.angle = orbitRadius > 0f ? e.getCircularOrbitAngle() : e.getFacing();
        out.add(b);
    }

    private void sendCoopRoster(SectorAPI sector, PlayerSlot slot, boolean forceTeleport) {
        if (sector == null || slot == null || !slot.sameSaveMode) return;
        CampaignFleetAPI hostFleet = sector.getPlayerFleet();
        SameSaveState.CoopRosterData data = new SameSaveState.CoopRosterData();
        data.targetPlayerId = slot.playerId;
        data.rosterVersion = ++slot.rosterVersion;
        data.forceTeleport = forceTeleport;
        data.credits = getEffectiveCredits(sector, slot);

        CampaignFleetAPI tf = slot.fleet;
        if (tf != null && tf.isAlive() && tf.getFleetData() != null && tf.getFleetData().getNumMembers() > 0) {
            data.hasTaskForce = true;
            LocationAPI loc = tf.getContainingLocation() != null
                    ? tf.getContainingLocation()
                    : (hostFleet != null ? hostFleet.getContainingLocation() : sector.getHyperspace());
            data.hyperspace = loc != null && loc.isHyperspace();
            data.locationId = loc != null && loc.getId() != null ? loc.getId() : (data.hyperspace ? "hyperspace" : "");
            data.x = tf.getLocation().x;
            data.y = tf.getLocation().y;
            if (tf.getCargo() != null) {
                data.supplies = tf.getCargo().getSupplies();
                data.fuel = tf.getCargo().getFuel();
                data.crew = tf.getCargo().getCrew();
            }
            CampaignBattleBundle bundle = new CampaignBattleBundle();
            int sid = 1;
            for (FleetMemberAPI m : tf.getFleetData().getMembersListCopy()) {
                if (m == null) continue;
                CampaignBattleBundle.MemberData md = MemberCodec.captureFleetMember(sid++, (byte) 0, m, 0f, 0f, 0f, false);
                bundle.members.add(md);
            }
            try {
                byte[] raw = bundle.toCompressedBytes();
                if (raw.length <= SameSaveState.MAX_BUNDLE_BYTES) {
                    data.bundleBytes = raw;
                }
            } catch (Exception ignored) {
            }
        } else {
            data.hasTaskForce = false;
            LocationAPI loc = hostFleet != null ? hostFleet.getContainingLocation() : sector.getHyperspace();
            data.hyperspace = loc != null && loc.isHyperspace();
            data.locationId = loc != null && loc.getId() != null ? loc.getId() : (data.hyperspace ? "hyperspace" : "");
            data.x = hostFleet != null && hostFleet.getLocation() != null ? hostFleet.getLocation().x + 120f : 0f;
            data.y = hostFleet != null && hostFleet.getLocation() != null ? hostFleet.getLocation().y - 60f : 0f;
        }
        net.sendLocalCoopRoster(slot.playerId, data);
    }

    private void broadcastEconDeltaIfNeeded(SectorAPI sector, boolean fullSync, int targetPlayerId) {
        if (sector == null || sector.getEconomy() == null) return;
        List<MarketAPI> markets = sector.getEconomy().getMarketsCopy();
        if (markets == null || markets.isEmpty()) return;

        List<EconSyncState.MarketDelta> dirty = new ArrayList<>();
        for (MarketAPI m : markets) {
            if (m == null || m.isPlanetConditionMarketOnly() || m.isHidden()) continue;
            String marketId = m.getId();
            if (marketId == null || marketId.isEmpty()) continue;
            List<CommodityOnMarketAPI> comms = m.getAllCommodities();
            if (comms == null || comms.isEmpty()) continue;
            Map<String, Float> prevMap = lastMarketStockpiles.get(marketId);
            if (prevMap == null) {
                prevMap = new HashMap<>();
                lastMarketStockpiles.put(marketId, prevMap);
            }
            EconSyncState.MarketDelta md = null;
            for (CommodityOnMarketAPI com : comms) {
                if (com == null || com.getId() == null || com.getId().isEmpty()) continue;
                float stock = com.getStockpile();
                if (!Float.isFinite(stock) || stock < 0f) stock = 0f;
                Float prev = prevMap.get(com.getId());
                boolean changed = fullSync || prev == null || Math.abs(stock - prev) >= 0.5f;
                if (changed) {
                    if (!fullSync || prev == null || Math.abs(stock - prev) >= 0.5f) {
                        prevMap.put(com.getId(), stock);
                    }
                    if (md == null) {
                        md = new EconSyncState.MarketDelta();
                        md.marketId = marketId;
                    }
                    if (md.commodities.size() < EconSyncState.MAX_COMMODITIES_PER_MARKET) {
                        EconSyncState.CommodityStock cs = new EconSyncState.CommodityStock();
                        cs.commodityId = com.getId();
                        cs.stockpile = stock;
                        md.commodities.add(cs);
                    }
                }
            }
            if (md != null && !md.commodities.isEmpty()) {
                dirty.add(md);
            }
        }
        if (dirty.isEmpty()) return;

        EconSyncState.EconDeltaPacket batch = new EconSyncState.EconDeltaPacket();
        batch.targetPlayerId = targetPlayerId;
        batch.seq = ++econSyncSeq;
        batch.fullSync = fullSync;
        int estBytes = 16;
        for (EconSyncState.MarketDelta md : dirty) {
            int mBytes = 4 + md.marketId.length() + 1;
            for (EconSyncState.CommodityStock cs : md.commodities) {
                mBytes += 2 + cs.commodityId.length() + 4;
            }
            if (!batch.markets.isEmpty() && (batch.markets.size() >= 80 || estBytes + mBytes > 28000)) {
                net.sendLocalEconDelta(targetPlayerId, batch);
                batch = new EconSyncState.EconDeltaPacket();
                batch.targetPlayerId = targetPlayerId;
                batch.seq = ++econSyncSeq;
                batch.fullSync = fullSync;
                estBytes = 16;
            }
            batch.markets.add(md);
            estBytes += mBytes;
        }
        if (!batch.markets.isEmpty()) {
            net.sendLocalEconDelta(targetPlayerId, batch);
        }
    }

    private void broadcastRelDeltaIfNeeded(SectorAPI sector, boolean fullSync, int targetPlayerId) {
        if (sector == null) return;
        List<FactionAPI> allFactions = sector.getAllFactions();
        if (allFactions == null || allFactions.isEmpty()) return;

        List<FactionRelState.RelEntry> dirty = new ArrayList<>();
        for (FactionAPI f : allFactions) {
            if (f == null || f.getId() == null || f.getId().isEmpty()) continue;
            if (Factions.PLAYER.equals(f.getId())) continue;
            float val = f.getRelationship(Factions.PLAYER);
            if (!Float.isFinite(val)) val = 0f;
            String key = f.getId() + ">" + Factions.PLAYER;
            Float prev = lastFactionRels.get(key);
            if (fullSync || prev == null || Math.abs(val - prev) >= 0.005f) {
                if (!fullSync || prev == null || Math.abs(val - prev) >= 0.005f) {
                    lastFactionRels.put(key, val);
                }
                FactionRelState.RelEntry re = new FactionRelState.RelEntry();
                re.factionA = f.getId();
                re.factionB = Factions.PLAYER;
                re.value = val;
                dirty.add(re);
            }
        }
        if (sector.getEconomy() != null && sector.getEconomy().getMarketsCopy() != null) {
            Set<String> marketFactions = new LinkedHashSet<>();
            for (MarketAPI m : sector.getEconomy().getMarketsCopy()) {
                if (m == null || m.isPlanetConditionMarketOnly() || m.isHidden()) continue;
                String fid = m.getFactionId();
                if (fid != null && !fid.isEmpty() && !Factions.PLAYER.equals(fid)) {
                    marketFactions.add(fid);
                }
            }
            List<String> sortedMf = new ArrayList<>(marketFactions);
            sortedMf.sort(String::compareTo);
            for (int i = 0; i < sortedMf.size(); i++) {
                String idA = sortedMf.get(i);
                FactionAPI fa = sector.getFaction(idA);
                if (fa == null) continue;
                for (int j = i + 1; j < sortedMf.size(); j++) {
                    String idB = sortedMf.get(j);
                    float val = fa.getRelationship(idB);
                    if (!Float.isFinite(val)) val = 0f;
                    String key = idA + ">" + idB;
                    Float prev = lastFactionRels.get(key);
                    if (fullSync || prev == null || Math.abs(val - prev) >= 0.005f) {
                        if (!fullSync || prev == null || Math.abs(val - prev) >= 0.005f) {
                            lastFactionRels.put(key, val);
                        }
                        FactionRelState.RelEntry re = new FactionRelState.RelEntry();
                        re.factionA = idA;
                        re.factionB = idB;
                        re.value = val;
                        dirty.add(re);
                    }
                }
            }
        }
        if (dirty.isEmpty()) return;

        FactionRelState.RelDeltaPacket batch = new FactionRelState.RelDeltaPacket();
        batch.targetPlayerId = targetPlayerId;
        batch.seq = ++relSyncSeq;
        batch.fullSync = fullSync;
        for (FactionRelState.RelEntry re : dirty) {
            if (batch.entries.size() >= 256) {
                net.sendLocalRelDelta(targetPlayerId, batch);
                batch = new FactionRelState.RelDeltaPacket();
                batch.targetPlayerId = targetPlayerId;
                batch.seq = ++relSyncSeq;
                batch.fullSync = fullSync;
            }
            batch.entries.add(re);
        }
        if (!batch.entries.isEmpty()) {
            net.sendLocalRelDelta(targetPlayerId, batch);
        }
    }

    private void sendWorldFingerprint(int targetPlayerId, String fp) {
        if (fp == null || fp.isEmpty()) return;
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_WORLD_FINGERPRINT;
        cmd.fromPlayerId = targetPlayerId;
        cmd.targetEntityId = fp;
        net.sendLocalShadowCmd(targetPlayerId, cmd);
    }

    private void sendBattleNotice(int playerId, String msg) {
        if (msg == null || msg.isEmpty()) return;
        ShadowCampaignState.ShadowCmd notice = new ShadowCampaignState.ShadowCmd();
        notice.cmdType = ShadowCampaignState.CMD_BATTLE_NOTICE;
        notice.fromPlayerId = playerId;
        notice.targetEntityId = msg;
        net.sendLocalShadowCmd(playerId, notice);
    }

    private static void holdFleetFrozen(CampaignFleetAPI fleet) {
        if (fleet == null || !fleet.isAlive()) return;
        fleet.getVelocity().set(0f, 0f);
        if (fleet.getLocation() != null) {
            fleet.setMoveDestinationOverride(fleet.getLocation().x, fleet.getLocation().y);
        }
    }

    private static byte captureAbilityFlags(CampaignFleetAPI fleet) {
        byte f = 0;
        if (isAbilityOn(fleet, Abilities.SUSTAINED_BURN)) f |= ShadowCampaignState.ABILITY_SUSTAINED_BURN;
        if (isAbilityOn(fleet, Abilities.EMERGENCY_BURN)) f |= ShadowCampaignState.ABILITY_EMERGENCY_BURN;
        if (isAbilityOn(fleet, Abilities.GO_DARK)) f |= ShadowCampaignState.ABILITY_GO_DARK;
        if (isAbilityOn(fleet, Abilities.SENSOR_BURST)) f |= ShadowCampaignState.ABILITY_SENSOR_BURST;
        if (fleet.isTransponderOn()) f |= ShadowCampaignState.ABILITY_TRANSPONDER;
        return f;
    }

    private static boolean isAbilityOn(CampaignFleetAPI fleet, String id) {
        AbilityPlugin a = fleet.getAbility(id);
        return a != null && a.isActiveOrInProgress();
    }

    private static void applyRemoteAbilitiesToTf(CampaignFleetAPI tf, byte flags) {
        tf.setTransponderOn((flags & ShadowCampaignState.ABILITY_TRANSPONDER) != 0);
        boolean sustained = (flags & ShadowCampaignState.ABILITY_SUSTAINED_BURN) != 0;
        boolean emergency = (flags & ShadowCampaignState.ABILITY_EMERGENCY_BURN) != 0;
        boolean goDark = (flags & ShadowCampaignState.ABILITY_GO_DARK) != 0;
        boolean sensor = (flags & ShadowCampaignState.ABILITY_SENSOR_BURST) != 0;
        if (!sustained) syncTfAbilityState(tf, Abilities.SUSTAINED_BURN, false);
        if (!emergency) syncTfAbilityState(tf, Abilities.EMERGENCY_BURN, false);
        if (!goDark) syncTfAbilityState(tf, Abilities.GO_DARK, false);
        if (!sensor) syncTfAbilityState(tf, Abilities.SENSOR_BURST, false);
        if (sustained) syncTfAbilityState(tf, Abilities.SUSTAINED_BURN, true);
        if (emergency) syncTfAbilityState(tf, Abilities.EMERGENCY_BURN, true);
        if (goDark) syncTfAbilityState(tf, Abilities.GO_DARK, true);
        if (sensor) syncTfAbilityState(tf, Abilities.SENSOR_BURST, true);
    }

    private static void syncTfAbilityState(CampaignFleetAPI tf, String id, boolean active) {
        AbilityPlugin a = tf.getAbility(id);
        if (a == null) {
            tf.addAbility(id);
            a = tf.getAbility(id);
        }
        if (a == null) return;
        if (active && !a.isActiveOrInProgress() && a.isUsable()) {
            a.activate();
        } else if (!active && a.isActive()) {
            a.deactivate();
        }
    }

    private static ShadowCampaignState.FleetEntry captureFleetEntry(CampaignFleetAPI f, byte role, boolean hostile) {
        ShadowCampaignState.FleetEntry e = new ShadowCampaignState.FleetEntry();
        e.id = f.getId() != null ? f.getId() : "";
        e.name = f.getName() != null ? f.getName() : "";
        e.factionId = f.getFaction() != null ? f.getFaction().getId() : Factions.INDEPENDENT;
        e.role = role;
        e.hostile = (byte) (hostile ? 1 : 0);
        e.abilityFlags = captureAbilityFlags(f);
        e.x = f.getLocation().x;
        e.y = f.getLocation().y;
        e.vx = f.getVelocity().x;
        e.vy = f.getVelocity().y;
        e.facing = f.getFacing();
        List<FleetMemberAPI> members = f.getFleetData().getMembersListCopy();
        for (int i = 0; i < members.size() && e.hullIds.size() < ShadowCampaignState.MAX_HULL_PREVIEW; i++) {
            FleetMemberAPI m = members.get(i);
            if (m.getHullSpec() != null && m.getHullSpec().getHullId() != null) {
                e.hullIds.add(m.getHullSpec().getHullId());
            }
        }
        return e;
    }

    private static CargoStackAPI findMatchingStack(CargoAPI cargo, ShadowMarketState.ItemEntry req) {
        if (cargo == null || req == null) return null;
        for (CargoStackAPI s : cargo.getStacksCopy()) {
            if (s == null || s.getSize() <= 0f) continue;
            if (req.kind == ShadowMarketState.ITEM_COMMODITY && s.isCommodityStack()
                    && req.itemId.equals(s.getCommodityId())) {
                return s;
            }
            if (req.kind == ShadowMarketState.ITEM_WEAPON && s.isWeaponStack()
                    && s.getWeaponSpecIfWeapon() != null
                    && req.itemId.equals(s.getWeaponSpecIfWeapon().getWeaponId())) {
                return s;
            }
            if (req.kind == ShadowMarketState.ITEM_FIGHTER && s.isFighterWingStack()
                    && s.getFighterWingSpecIfWing() != null
                    && req.itemId.equals(s.getFighterWingSpecIfWing().getId())) {
                return s;
            }
            if (req.kind == ShadowMarketState.ITEM_SPECIAL && s.isSpecialStack()
                    && s.getSpecialDataIfSpecial() != null
                    && req.itemId.equals(s.getSpecialDataIfSpecial().getId())) {
                String data = s.getSpecialDataIfSpecial().getData() != null
                        ? s.getSpecialDataIfSpecial().getData() : "";
                if (data.equals(req.specialParam)) return s;
            }
        }
        return null;
    }

    private static void addItemToCargo(CargoAPI cargo, ShadowMarketState.ItemEntry entry, int qty) {
        if (cargo == null || entry == null || qty <= 0) return;
        switch (entry.kind) {
            case ShadowMarketState.ITEM_COMMODITY:
                cargo.addCommodity(entry.itemId, qty);
                break;
            case ShadowMarketState.ITEM_WEAPON:
                cargo.addWeapons(entry.itemId, qty);
                break;
            case ShadowMarketState.ITEM_FIGHTER:
                cargo.addFighters(entry.itemId, qty);
                break;
            case ShadowMarketState.ITEM_SPECIAL:
                cargo.addSpecial(new SpecialItemData(entry.itemId, entry.specialParam.isEmpty() ? null : entry.specialParam), qty);
                break;
            default:
                break;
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

    private static String safeSeedString(SectorAPI sector) {
        if (sector == null || sector.getSeedString() == null) return "";
        return sector.getSeedString();
    }

    private static LocationAPI resolveLocation(SectorAPI sector, String locationId, boolean hyperspace) {
        if (sector == null) return null;
        if (hyperspace || "hyperspace".equals(locationId)) {
            return sector.getHyperspace();
        }
        if (locationId == null || locationId.isEmpty()) return null;
        for (StarSystemAPI sys : sector.getStarSystems()) {
            if (sys != null && locationId.equals(sys.getId())) {
                return sys;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, HashMap<String, Object>> getOrCreateProfileMap(SectorAPI sector) {
        if (sector == null || sector.getPersistentData() == null) {
            return new HashMap<>();
        }
        Object raw = sector.getPersistentData().get(PERSIST_PROFILES_KEY);
        if (raw instanceof Map) {
            return (Map<String, HashMap<String, Object>>) raw;
        }
        HashMap<String, HashMap<String, Object>> created = new HashMap<>();
        sector.getPersistentData().put(PERSIST_PROFILES_KEY, created);
        return created;
    }

    private float defaultStartingCredits(SectorAPI sector) {
        if (config.campaignStartingCredits > 0f) {
            return config.campaignStartingCredits;
        }
        CampaignFleetAPI anchor = sector != null ? sector.getPlayerFleet() : null;
        if (anchor != null && anchor.getCargo() != null) {
            return anchor.getCargo().getCredits().get();
        }
        return 50000f;
    }

    private void loadOrInitSlotProfile(SectorAPI sector, PlayerSlot slot) {
        if (sector == null || slot == null || slot.playerName.isEmpty()) return;
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        HashMap<String, Object> prof = profiles.get(slot.playerName);
        if (prof == null) {
            prof = new HashMap<>();
            prof.put("credits", Float.valueOf(defaultStartingCredits(sector)));
            prof.put("battles", Integer.valueOf(0));
            prof.put("wins", Integer.valueOf(0));
            prof.put("lastSeenMs", Long.valueOf(System.currentTimeMillis()));
            profiles.put(slot.playerName, prof);
        }
        slot.credits = readFloat(prof, "credits", defaultStartingCredits(sector));
        slot.battles = readInt(prof, "battles", 0);
        slot.wins = readInt(prof, "wins", 0);
        slot.pendingRespawnNotice = Boolean.TRUE.equals(prof.get("needsEmergencyNotice"));
        prof.put("lastSeenMs", Long.valueOf(System.currentTimeMillis()));
    }

    private void saveSlotProfile(SectorAPI sector, PlayerSlot slot) {
        if (sector == null || slot == null || slot.playerName.isEmpty()) return;
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        HashMap<String, Object> prof = profiles.get(slot.playerName);
        if (prof == null) {
            prof = new HashMap<>();
            profiles.put(slot.playerName, prof);
        }
        prof.put("credits", Float.valueOf(slot.credits));
        prof.put("battles", Integer.valueOf(slot.battles));
        prof.put("wins", Integer.valueOf(slot.wins));
        prof.put("needsEmergencyNotice", Boolean.valueOf(slot.pendingRespawnNotice));
        prof.put("lastSeenMs", Long.valueOf(System.currentTimeMillis()));
    }

    private void adjustOfflineProfileResult(SectorAPI sector, String playerName, boolean won, float creditsDelta) {
        if (sector == null || playerName == null || playerName.isEmpty()) return;
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        HashMap<String, Object> prof = profiles.get(playerName);
        if (prof == null) {
            prof = new HashMap<>();
            prof.put("credits", Float.valueOf(defaultStartingCredits(sector)));
            prof.put("battles", Integer.valueOf(0));
            prof.put("wins", Integer.valueOf(0));
            profiles.put(playerName, prof);
        }
        prof.put("battles", Integer.valueOf(readInt(prof, "battles", 0) + 1));
        if (won) {
            prof.put("wins", Integer.valueOf(readInt(prof, "wins", 0) + 1));
        }
        if (creditsDelta != 0f) {
            float cur = readFloat(prof, "credits", defaultStartingCredits(sector));
            prof.put("credits", Float.valueOf(Math.max(0f, cur + creditsDelta)));
        }
        prof.put("lastSeenMs", Long.valueOf(System.currentTimeMillis()));
    }

    private void adjustOfflineProfileCredits(SectorAPI sector, String playerName, float delta) {
        if (sector == null || playerName == null || playerName.isEmpty() || !Float.isFinite(delta) || Math.abs(delta) < 0.001f) {
            return;
        }
        Map<String, HashMap<String, Object>> profiles = getOrCreateProfileMap(sector);
        HashMap<String, Object> prof = profiles.get(playerName);
        if (prof == null) {
            prof = new HashMap<>();
            prof.put("credits", Float.valueOf(defaultStartingCredits(sector)));
            prof.put("battles", Integer.valueOf(0));
            prof.put("wins", Integer.valueOf(0));
            profiles.put(playerName, prof);
        }
        float cur = readFloat(prof, "credits", defaultStartingCredits(sector));
        prof.put("credits", Float.valueOf(Math.max(0f, cur + delta)));
        prof.put("lastSeenMs", Long.valueOf(System.currentTimeMillis()));
    }

    private void recordCompletedBountyFleetId(String fleetId) {
        if (fleetId == null || fleetId.isEmpty()) return;
        completedBountyFleetIds.add(fleetId);
        if (completedBountyFleetIds.size() > 256) {
            Iterator<String> it = completedBountyFleetIds.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    private void flushAllProfilesToSector(SectorAPI sector) {
        if (sector == null) return;
        for (PlayerSlot s : slots.values()) {
            saveSlotProfile(sector, s);
        }
    }

    private float getEffectiveCredits(SectorAPI sector, PlayerSlot slot) {
        if (config.campaignSharedWallet) {
            CampaignFleetAPI anchor = sector != null ? sector.getPlayerFleet() : null;
            return (anchor != null && anchor.getCargo() != null) ? anchor.getCargo().getCredits().get() : 0f;
        }
        return slot != null ? slot.credits : 0f;
    }

    private void adjustEffectiveCredits(SectorAPI sector, PlayerSlot slot, float delta) {
        if (!Float.isFinite(delta) || Math.abs(delta) < 0.001f) return;
        if (config.campaignSharedWallet) {
            CampaignFleetAPI anchor = sector != null ? sector.getPlayerFleet() : null;
            if (anchor != null && anchor.getCargo() != null) {
                float next = Math.max(0f, anchor.getCargo().getCredits().get() + delta);
                anchor.getCargo().getCredits().set(next);
                anchor.forceSync();
            }
            return;
        }
        if (slot != null) {
            slot.credits = Math.max(0f, slot.credits + delta);
            saveSlotProfile(sector, slot);
        }
    }

    private static float readFloat(Map<String, Object> map, String key, float fallback) {
        if (map == null) return fallback;
        Object val = map.get(key);
        if (val instanceof Number) {
            float f = ((Number) val).floatValue();
            return Float.isFinite(f) ? f : fallback;
        }
        return fallback;
    }

    private static int readInt(Map<String, Object> map, String key, int fallback) {
        if (map == null) return fallback;
        Object val = map.get(key);
        if (val instanceof Number) {
            return ((Number) val).intValue();
        }
        return fallback;
    }

    private static String extractHardFp(String fp) {
        if (fp == null || fp.isEmpty()) return "";
        String[] parts = fp.split("\\|");
        if (parts.length != 4 || !parts[0].startsWith("S:") || !parts[2].startsWith("C:")) {
            return "";
        }
        return parts[0] + "|" + parts[2];
    }
}
