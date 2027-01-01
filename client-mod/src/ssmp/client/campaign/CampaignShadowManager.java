package ssmp.client.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.input.InputEventAPI;
import java.awt.Color;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import org.lwjgl.input.Keyboard;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.client.MpCombatClientPlugin;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.ShadowCampaignState;

public final class CampaignShadowManager implements EveryFrameScript, CampaignInputListener {
    public static final byte MODE_IDLE = 0;
    public static final byte MODE_FRIEND = 2;

    private static final byte FRIEND_SUB_WAIT_META = 0;
    private static final byte FRIEND_SUB_SAME_SAVE = 2;

    static final class ChatEntry {
        final byte kind;
        final String sender;
        final String text;
        final String timeLabel;

        ChatEntry(byte kind, String sender, String text, String timeLabel) {
            this.kind = kind;
            this.sender = sender;
            this.text = text;
            this.timeLabel = timeLabel;
        }
    }

    private static CampaignShadowManager activeInstance;
    private static byte suspendedResumeMode = MODE_IDLE;
    private static volatile boolean pendingShadowBattleClient = false;
    private static volatile int pendingShadowBattleEncounterId = 0;
    private static volatile long pendingShadowBattleLaunchNs = 0L;

    private byte mode = MODE_IDLE;
    private byte friendSubState = FRIEND_SUB_WAIT_META;
    private MpClientNetwork network;
    private boolean connectNotified = false;
    private int lastConnectedPlayerId = -1;
    private long lastObservedStatusReqId = 0L;
    private long pendingFriendDownloadReqId = 0L;
    private long pendingFriendDownloadAtMs = 0L;
    private long pendingBgDownloadReqId = 0L;
    private int pendingBgDownloadSaveId = 0;
    private long lastStatusPollNs = 0L;
    private final FriendSameSaveController sameSaveController = new FriendSameSaveController();
    private final ArrayDeque<ChatEntry> chatHistory = new ArrayDeque<>();
    private final List<ShadowCampaignState.ShadowCmd> deferredPreMetaCmds = new ArrayList<>();
    private int stateVersion = 0;
    private int chatVersion = 0;

    private CampaignShadowManager() {}

    static CampaignShadowManager getActiveInstance() {
        return activeInstance;
    }

    public static void attachToSector() {
        MpCombatClientPlugin.forceClearBattleState();
        suspendedResumeMode = MODE_IDLE;
        pendingShadowBattleClient = false;
        pendingShadowBattleEncounterId = 0;
        pendingShadowBattleLaunchNs = 0L;
        SectorAPI sector = Global.getSector();
        if (sector == null) return;
        restorePlayerFleetVisibilityOnLoad(sector);
        purgeStaleMirrorSystemsOnLoad(sector);
        FriendSameSaveController.purgeStaleReplicaFleetsOnLoad(sector);
        purgeStaleDummyFleetsOnLoad(sector);
        if (activeInstance != null) {
            activeInstance.detachForGameReload();
        }
        sector.removeTransientScriptsOfClass(CampaignShadowManager.class);
        sector.unregisterPlugin(TaskForceCampaignPlugin.PLUGIN_ID);
        sector.registerPlugin(new TaskForceCampaignPlugin());
        CampaignShadowManager mgr = new CampaignShadowManager();
        activeInstance = mgr;
        sector.addTransientScript(mgr);
        sector.getListenerManager().addListener(mgr, true);

        String seed = sector.getSeedString() != null ? sector.getSeedString() : "";
        if (SameSaveAutoSyncBridge.consumeMatchingAutoJoin(seed)) {
            mgr.startFriendMode();
            if (sector.getCampaignUI() != null) {
                sector.getCampaignUI().addMessage("[SS-MP] 已载入服务端共享存档槽位，正在自动接入 v0.3 无头联机...", Color.GREEN);
            }
        }
    }

    private static void restorePlayerFleetVisibilityOnLoad(SectorAPI sector) {
        CampaignFleetAPI pf = sector.getPlayerFleet();
        if (pf == null) return;
        pf.setHidden(false);
        pf.setDoNotAdvanceAI(false);
        pf.setNoEngaging(0f);
        pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORES_OTHER_FLEETS);
        pf.getMemoryWithoutUpdate().unset(MemFlags.FLEET_IGNORED_BY_OTHER_FLEETS);
        if (pf.getLocation() != null) {
            pf.setMoveDestination(pf.getLocation().x, pf.getLocation().y);
        }
    }

    private static void purgeStaleMirrorSystemsOnLoad(SectorAPI sector) {
        if (sector == null || sector.getStarSystems() == null) return;
        for (StarSystemAPI sys : new ArrayList<>(sector.getStarSystems())) {
            if (sys != null && sys.getId() != null && sys.getId().startsWith("ssmp_shadow_mirror_")) {
                try {
                    sector.removeStarSystem(sys);
                } catch (Throwable ignored) {}
            }
        }
    }

    private static void purgeStaleDummyFleetsOnLoad(SectorAPI sector) {
        List<LocationAPI> locs = new ArrayList<>();
        if (sector.getHyperspace() != null) locs.add(sector.getHyperspace());
        if (sector.getStarSystems() != null) {
            for (StarSystemAPI sys : sector.getStarSystems()) locs.add(sys);
        }
        for (LocationAPI loc : locs) {
            for (CampaignFleetAPI f : new ArrayList<>(loc.getFleets())) {
                if (f != null && f.hasTag(ShadowBattleLauncherDialogPlugin.TAG_DUMMY_BATTLE)) {
                    loc.removeEntity(f);
                }
            }
        }
    }

    public static boolean consumePendingShadowBattleClient() {
        boolean val = pendingShadowBattleClient;
        pendingShadowBattleClient = false;
        pendingShadowBattleLaunchNs = 0L;
        return val;
    }

    public static int consumePendingShadowBattleEncounterId() {
        int val = pendingShadowBattleEncounterId;
        pendingShadowBattleEncounterId = 0;
        return val;
    }

    public static void suspendForCombat() {
        if (activeInstance == null) return;
        byte cur = activeInstance.mode;
        if (cur != MODE_IDLE) {
            suspendedResumeMode = cur;
            activeInstance.suspendNetworkOnly();
        }
    }

    static void onTaskForceInterceptedByEnemy(CampaignFleetAPI tf, CampaignFleetAPI enemy) {
        if (tf != null) tf.setNoEngaging(5f);
        if (enemy != null) enemy.setNoEngaging(5f);
    }

    public static void onBeforeGameSave() {
        SectorAPI sector = Global.getSector();
        if (sector == null) return;
        purgeStaleDummyFleetsOnLoad(sector);
        if (activeInstance != null && activeInstance.mode == MODE_FRIEND
                && activeInstance.friendSubState == FRIEND_SUB_SAME_SAVE) {
            activeInstance.sameSaveController.suspendReplicasForSave(sector);
        }
        FriendSameSaveController.purgeStaleReplicaFleetsOnLoad(sector);
    }

    static void onIncomingChatCmd(SectorAPI sector, ShadowCampaignState.ShadowCmd cmd) {
        if (activeInstance == null || cmd == null || cmd.targetEntityId == null || cmd.targetEntityId.isEmpty()) return;
        String sender = (cmd.fromPlayerName != null && !cmd.fromPlayerName.isEmpty()) ? cmd.fromPlayerName : "玩家";
        activeInstance.appendChatEntry(cmd.paramByte, sender, cmd.targetEntityId);
        if (sector != null && sector.getCampaignUI() != null) {
            if (cmd.paramByte == 1) {
                sector.getCampaignUI().addMessage(cmd.targetEntityId, Color.GREEN);
            } else if (cmd.paramByte == 2) {
                sector.getCampaignUI().addMessage("[SS-MP] " + cmd.targetEntityId, Color.CYAN);
            } else {
                sector.getCampaignUI().addMessage("[联机聊天] " + sender + "：" + cmd.targetEntityId, new Color(210, 240, 255));
            }
        }
    }

    private void appendChatEntry(byte kind, String sender, String text) {
        String timeLabel = new SimpleDateFormat("HH:mm").format(new Date());
        synchronized (chatHistory) {
            while (chatHistory.size() >= 30) {
                chatHistory.pollFirst();
            }
            chatHistory.addLast(new ChatEntry(kind, sender, text, timeLabel));
            chatVersion++;
        }
    }

    List<ChatEntry> getChatHistory() {
        synchronized (chatHistory) {
            return new ArrayList<>(chatHistory);
        }
    }

    int getChatVersion() {
        synchronized (chatHistory) {
            return chatVersion;
        }
    }

    int getStateVersion() {
        return stateVersion;
    }

    boolean sendChatMessage(String text) {
        if (mode == MODE_IDLE || network == null || !network.isConnected() || text == null) return false;
        String clean = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (clean.isEmpty()) return false;
        if (clean.length() > 80) clean = clean.substring(0, 80);
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
        cmd.paramByte = 0;
        cmd.fromPlayerName = MpClientConfig.load().playerName;
        cmd.targetEntityId = clean;
        network.sendShadowCmd(cmd);
        return true;
    }

    boolean requestFriendAutoDownload() {
        SectorAPI sector = Global.getSector();
        CampaignUIAPI ui = sector != null ? sector.getCampaignUI() : null;
        long reqId = SameSaveAutoSyncBridge.writeFriendDownloadRequest(true);
        if (reqId <= 0L) {
            if (ui != null) {
                ui.addMessage("[SS-MP] 写入自动拉取请求失败。", Color.RED);
            }
            return false;
        }
        pendingFriendDownloadReqId = reqId;
        pendingFriendDownloadAtMs = System.currentTimeMillis();
        if (ui != null) {
            if (SameSaveAutoSyncBridge.isDaemonAlive("friend")) {
                ui.addMessage("[SS-MP] 正在后台全自动拉取服务端最新共享存档，完成后将自动打开读档界面...", Color.CYAN);
            } else {
                ui.addMessage("[SS-MP] 已写入同步请求，但未检测到后台同步守护；请用 start-coop-client.bat 启动或运行 sync-save.bat 下载。", Color.ORANGE);
            }
        }
        return true;
    }

    boolean requestFriendBackgroundDownload(int saveId) {
        if (!SameSaveAutoSyncBridge.isDaemonAlive("friend")) return false;
        long reqId = SameSaveAutoSyncBridge.writeFriendDownloadRequest(false);
        if (reqId <= 0L) return false;
        pendingBgDownloadReqId = reqId;
        pendingBgDownloadSaveId = saveId;
        return true;
    }

    boolean canSafeQuickLoadCoopSlot(SectorAPI sector) {
        if (sector == null || !isFriendSameSaveActive()) return false;
        String localSeed = sector.getSeedString() != null ? sector.getSeedString() : "";
        String metaSeed = FriendSameSaveController.readCommonMetaSeed();
        return !localSeed.isEmpty() && localSeed.equals(metaSeed);
    }

    void prepareBeforeHotAlignLoad(SectorAPI sector) {
        if (isFriendSameSaveActive()) {
            sameSaveController.prepareBeforeHotAlignLoad(sector, network);
        }
    }

    void openAlignGuideDialog(int saveId, int kb, String hostName, String seed, String driftReason) {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null || sector.getCampaignUI() == null) return;
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui.isShowingDialog() || ui.getCurrentCoreTab() != null || ui.isShowingMenu()) return;
        boolean canQuick = canSafeQuickLoadCoopSlot(sector);
        ui.showInteractionDialog(
                new SameSaveAlignDialogPlugin(this, kb, hostName, seed, driftReason, canQuick),
                sector.getPlayerFleet()
        );
    }

    static boolean isServerAllowAttackNeutral() {
        if (activeInstance == null || activeInstance.sameSaveController == null) {
            return true;
        }
        return activeInstance.sameSaveController.isServerAllowAttackNeutral();
    }

    static void engageSameSaveReplica(String hostFleetId) {
        engageSameSaveReplica(hostFleetId, false);
    }

    static void engageSameSaveReplica(String hostFleetId, boolean forceHostile) {
        if (activeInstance == null || activeInstance.mode != MODE_FRIEND
                || activeInstance.friendSubState != FRIEND_SUB_SAME_SAVE
                || activeInstance.network == null || !activeInstance.network.isConnected()
                || hostFleetId == null || hostFleetId.isEmpty()) {
            return;
        }
        activeInstance.sameSaveController.flushLocalRosterIfDirty(Global.getSector(), activeInstance.network);
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
        cmd.paramByte = (byte) (forceHostile ? 1 : 0);
        cmd.locationSeq = activeInstance.sameSaveController.getSyncedLocationSeq();
        cmd.targetEntityId = hostFleetId;
        activeInstance.network.sendShadowCmd(cmd);
    }

    void prepareForShadowBattleClient(int encounterId) {
        pendingShadowBattleClient = true;
        pendingShadowBattleEncounterId = Math.max(0, encounterId);
        pendingShadowBattleLaunchNs = System.nanoTime();
        if (mode != MODE_IDLE) {
            suspendedResumeMode = mode;
            suspendNetworkOnly();
        }
    }

    void cancelPendingShadowBattleClient() {
        pendingShadowBattleClient = false;
        pendingShadowBattleEncounterId = 0;
        pendingShadowBattleLaunchNs = 0L;
        if (mode == MODE_IDLE && suspendedResumeMode != MODE_IDLE) {
            byte resume = suspendedResumeMode;
            suspendedResumeMode = MODE_IDLE;
            resumeModeAfterBattle(resume);
        }
    }

    byte getMode() {
        return mode;
    }

    boolean isNetworkConnected() {
        return network != null && network.isConnected();
    }

    MpClientNetwork getNetwork() {
        return network;
    }

    RoomState getCurrentRoomState() {
        return network != null ? network.getRoom() : null;
    }

    FriendSameSaveController getSameSaveController() {
        return sameSaveController;
    }

    boolean isFriendSameSaveActive() {
        return mode == MODE_FRIEND && friendSubState == FRIEND_SUB_SAME_SAVE && sameSaveController.isActive();
    }

    boolean isFriendWaitingHostMeta() {
        return mode == MODE_FRIEND && friendSubState == FRIEND_SUB_WAIT_META;
    }

    void startFriendMode() {
        stopMode();
        mode = MODE_FRIEND;
        friendSubState = FRIEND_SUB_WAIT_META;
        deferredPreMetaCmds.clear();
        stateVersion++;
        ensureNetworkStarted();
    }

    private void resumeModeAfterBattle(byte resume) {
        mode = resume;
        if (resume == MODE_FRIEND) {
            friendSubState = FRIEND_SUB_WAIT_META;
        }
        deferredPreMetaCmds.clear();
        connectNotified = false;
        stateVersion++;
        ensureNetworkStarted();
    }

    private void suspendNetworkOnly() {
        if (mode == MODE_FRIEND) {
            if (friendSubState == FRIEND_SUB_SAME_SAVE) {
                sameSaveController.onDeactivate(Global.getSector(), network, false);
            }
            friendSubState = FRIEND_SUB_WAIT_META;
        }
        deferredPreMetaCmds.clear();
        mode = MODE_IDLE;
        connectNotified = false;
        lastConnectedPlayerId = -1;
        stateVersion++;
        if (network != null) {
            network.stop();
            network = null;
        }
    }

    void stopMode() {
        suspendedResumeMode = MODE_IDLE;
        stopModeInternal(true);
    }

    private void detachForGameReload() {
        if (network != null && connectNotified && mode == MODE_FRIEND) {
            ShadowCampaignState.ShadowCmd unsub = new ShadowCampaignState.ShadowCmd();
            unsub.cmdType = ShadowCampaignState.CMD_UNSUBSCRIBE_FRIEND;
            network.sendShadowCmd(unsub);
        }
        deferredPreMetaCmds.clear();
        mode = MODE_IDLE;
        connectNotified = false;
        lastConnectedPlayerId = -1;
        stateVersion++;
        if (network != null) {
            network.stop();
            network = null;
        }
    }

    private void stopModeInternal(boolean showNotice) {
        boolean wasSameSave = (mode == MODE_FRIEND && friendSubState == FRIEND_SUB_SAME_SAVE);
        if (mode == MODE_FRIEND) {
            if (friendSubState == FRIEND_SUB_SAME_SAVE) {
                sameSaveController.onDeactivate(Global.getSector(), network, true);
            } else if (connectNotified && network != null && network.isConnected()) {
                ShadowCampaignState.ShadowCmd unsub = new ShadowCampaignState.ShadowCmd();
                unsub.cmdType = ShadowCampaignState.CMD_UNSUBSCRIBE_FRIEND;
                network.sendShadowCmd(unsub);
            }
            friendSubState = FRIEND_SUB_WAIT_META;
        }
        deferredPreMetaCmds.clear();
        mode = MODE_IDLE;
        connectNotified = false;
        lastConnectedPlayerId = -1;
        stateVersion++;
        if (network != null) {
            network.stop();
            network = null;
        }
        if (showNotice && wasSameSave && Global.getSector() != null && Global.getSector().getCampaignUI() != null) {
            Global.getSector().getCampaignUI().addMessage("[SS-MP] 已断开联机大地图连接。", Color.YELLOW);
        }
    }

    void sendAbortDetachedBattle(int encounterId) {
        if (mode == MODE_IDLE || network == null || !network.isConnected()) return;
        ShadowCampaignState.ShadowCmd cmd = new ShadowCampaignState.ShadowCmd();
        cmd.cmdType = ShadowCampaignState.CMD_ABORT_DETACHED_BATTLE;
        cmd.locationSeq = encounterId;
        network.sendShadowCmd(cmd);
    }

    void openBattleLauncherDialog(String title, String detail, int encounterId, boolean canAbortDetached) {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null || sector.getCampaignUI() == null) return;
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui.isShowingDialog()) return;
        ui.showInteractionDialog(
                new ShadowBattleLauncherDialogPlugin(this, title, detail, encounterId, canAbortDetached),
                sector.getPlayerFleet()
        );
    }

    private void ensureNetworkStarted() {
        if (network != null) return;
        MpClientConfig cfg = MpClientConfig.load();
        MpClientConfig campCfg = new MpClientConfig();
        campCfg.playerName = "__ssmp_camp__:" + (cfg.playerName != null && !cfg.playerName.isEmpty() ? cfg.playerName : "Pilot");
        campCfg.serverHost = cfg.serverHost;
        campCfg.serverPort = cfg.serverPort;
        campCfg.serverCertificateSha256 = cfg.serverCertificateSha256;
        campCfg.accessToken = cfg.accessToken;
        network = new MpClientNetwork(campCfg);
        connectNotified = false;
        lastConnectedPlayerId = -1;
        network.start();
    }

    @Override
    public boolean isDone() {
        return false;
    }

    @Override
    public boolean runWhilePaused() {
        return true;
    }

    @Override
    public void advance(float amount) {
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null) return;
        if (MpCombatClientPlugin.isMpBattleActive()) return;
        if (pendingShadowBattleClient) {
            if (System.nanoTime() - pendingShadowBattleLaunchNs < 10_000_000_000L) {
                return;
            }
            pendingShadowBattleClient = false;
            pendingShadowBattleEncounterId = 0;
            pendingShadowBattleLaunchNs = 0L;
        }

        if (mode == MODE_IDLE && suspendedResumeMode != MODE_IDLE) {
            byte resume = suspendedResumeMode;
            suspendedResumeMode = MODE_IDLE;
            resumeModeAfterBattle(resume);
        }

        long nowNs = System.nanoTime();
        if (nowNs - lastStatusPollNs >= 500_000_000L) {
            lastStatusPollNs = nowNs;
            pollAutoSyncStatus(sector);
        }

        if (mode == MODE_IDLE || network == null) return;

        if (network.isJoinRejected()) {
            String err = network.getLastError();
            CampaignUIAPI ui = sector.getCampaignUI();
            if (ui != null && err != null && !err.isEmpty()) {
                ui.addMessage("[SS-MP] 联机连接被服务端拒绝：" + err, Color.RED);
            }
            stopModeInternal(false);
            return;
        }

        if (!network.isConnected()) {
            connectNotified = false;
            lastConnectedPlayerId = -1;
            return;
        }
        NetProtocol.JoinAck curAck = network.getJoinAck();
        if (curAck != null && curAck.playerId != lastConnectedPlayerId) {
            connectNotified = false;
            lastConnectedPlayerId = curAck.playerId;
        }
        if (!connectNotified) {
            connectNotified = true;
            stateVersion++;
            if (mode == MODE_FRIEND) {
                friendSubState = FRIEND_SUB_WAIT_META;
                ShadowCampaignState.ShadowCmd sub = new ShadowCampaignState.ShadowCmd();
                sub.cmdType = ShadowCampaignState.CMD_SUBSCRIBE_FRIEND;
                network.sendShadowCmd(sub);
            }
        }

        if (mode == MODE_FRIEND) {
            if (friendSubState == FRIEND_SUB_WAIT_META) {
                advanceFriendWaitMeta(sector);
            }
            if (friendSubState == FRIEND_SUB_SAME_SAVE) {
                sameSaveController.advance(amount, network, this);
            }
        }
    }

    private void pollAutoSyncStatus(SectorAPI sector) {
        if (pendingFriendDownloadReqId > 0L
                && System.currentTimeMillis() - pendingFriendDownloadAtMs > 60_000L) {
            pendingFriendDownloadReqId = 0L;
        }
        SameSaveAutoSyncBridge.SyncStatus st = SameSaveAutoSyncBridge.readStatus();
        if (st == null || st.requestId <= 0L || "idle".equals(st.state) || "retrying".equals(st.state)) return;
        if (lastObservedStatusReqId == 0L && System.currentTimeMillis() - st.updatedAtMs > 15_000L) {
            lastObservedStatusReqId = st.requestId;
            return;
        }
        if (st.requestId <= lastObservedStatusReqId) return;
        lastObservedStatusReqId = st.requestId;

        CampaignUIAPI ui = sector.getCampaignUI();
        if ("friend".equals(st.role) || "auto".equals(st.role) || "client".equals(st.role)) {
            boolean wasRequested = pendingFriendDownloadReqId > 0L && st.requestId >= pendingFriendDownloadReqId;
            boolean wasBg = !wasRequested && pendingBgDownloadReqId > 0L && st.requestId >= pendingBgDownloadReqId;
            if (wasRequested) {
                pendingFriendDownloadReqId = 0L;
            }
            int bgSaveId = pendingBgDownloadSaveId;
            if (wasBg) {
                pendingBgDownloadReqId = 0L;
                pendingBgDownloadSaveId = 0;
            }
            if ("ok".equals(st.state) || "up_to_date".equals(st.state)) {
                SameSaveAutoSyncBridge.armAutoJoinAfterLoad(st.seedString);
                int kb = Math.max(1, st.totalBytes / 1024);
                if (wasBg) {
                    if (mode == MODE_FRIEND && friendSubState == FRIEND_SUB_SAME_SAVE) {
                        sameSaveController.onBackgroundSaveDownloaded(bgSaveId, kb, st.hostName, st.seedString);
                    } else if (ui != null) {
                        ui.addMessage("[SS-MP] 服务端最新共享存档已后台下载到位（" + kb + " KB），按 F7 选择「一键拉取并读档」即可进入联机！", Color.GREEN);
                    }
                } else if (ui != null) {
                    String hostLabel = (st.hostName != null && !st.hostName.isEmpty()) ? (" [SSMP联机] " + st.hostName) : " [SSMP联机]";
                    if ("ok".equals(st.state)) {
                        ui.addMessage("[SS-MP] 服务端最新共享存档已自动同步到位（" + hostLabel + "）！请在读档界面点击该存档，读入后将自动连入。", Color.GREEN);
                    } else {
                        ui.addMessage("[SS-MP] 本地共享存档已是最新版本！请在读档界面点击" + hostLabel + " 存档，读入后将自动连入。", Color.GREEN);
                    }
                    if (wasRequested && !ui.isShowingDialog()) {
                        ui.cmdLoad();
                    }
                }
            } else if ("no_save".equals(st.state)) {
                if (ui != null && !wasBg) {
                    ui.addMessage("[SS-MP] 服务端当前尚未发布共享存档（请检查服务端 server.properties 的 campaign-save 配置）。", Color.ORANGE);
                }
            } else if ("error".equals(st.state)) {
                if (ui != null) {
                    ui.addMessage("[SS-MP] 自动拉取服务端存档失败：" + st.message, Color.RED);
                }
            }
        }
    }

    private void advanceFriendWaitMeta(SectorAPI sector) {
        String localSeed = sector.getSeedString() != null ? sector.getSeedString() : "";
        CampaignUIAPI ui = sector.getCampaignUI();
        ShadowCampaignState.ShadowCmd cmd;
        while ((cmd = network.pollShadowCmd()) != null) {
            if (cmd.cmdType == ShadowCampaignState.CMD_HOST_META) {
                String hostSeed = cmd.targetEntityId != null ? cmd.targetEntityId : "";
                if (!hostSeed.isEmpty() && hostSeed.equals(localSeed)) {
                    friendSubState = FRIEND_SUB_SAME_SAVE;
                    stateVersion++;
                    sameSaveController.onActivate(sector, network, hostSeed, cmd.paramByte);
                    for (ShadowCampaignState.ShadowCmd deferred : deferredPreMetaCmds) {
                        sameSaveController.acceptDeferredCmd(sector, this, network, deferred);
                    }
                    deferredPreMetaCmds.clear();
                    return;
                }
                deferredPreMetaCmds.clear();
                if (ui != null) {
                    ui.addMessage("[SS-MP] 当前存档与服务端世界不一致，请按 F7 点击「一键拉取服务端最新共享存档」并读档加入！", Color.ORANGE);
                }
                stopModeInternal(false);
                return;
            }
            if (cmd.cmdType == ShadowCampaignState.CMD_HOST_OFFLINE) {
                deferredPreMetaCmds.clear();
                if (ui != null) {
                    ui.addMessage("[SS-MP] 服务端未启用无头战役存档模式（请检查服务端 server.properties 的 campaign-save）。", Color.ORANGE);
                }
                stopModeInternal(false);
                return;
            }
            if (cmd.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE && cmd.targetEntityId != null) {
                if (ui != null) {
                    ui.addMessage(cmd.targetEntityId, Color.CYAN);
                }
            } else if (deferredPreMetaCmds.size() < 512) {
                deferredPreMetaCmds.add(cmd);
            }
        }
    }

    @Override
    public int getListenerInputPriority() {
        return 500;
    }

    @Override
    public void processCampaignInputPreCore(List<InputEventAPI> events) {
        if (events == null || MpCombatClientPlugin.isMpBattleActive()) return;
        SectorAPI sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() == null) return;
        CampaignUIAPI ui = sector.getCampaignUI();
        if (ui == null || ui.isShowingDialog()) return;

        for (int i = 0; i < events.size(); i++) {
            InputEventAPI ev = events.get(i);
            if (!ev.isConsumed() && ev.isKeyDownEvent() && !ev.isRepeat()) {
                int key = ev.getEventValue();
                if (key == Keyboard.KEY_F7) {
                    ev.consume();
                    ui.showInteractionDialog(new TaskForceDialogPlugin(this), sector.getPlayerFleet());
                    break;
                }
                if (key == Keyboard.KEY_F6 && mode != MODE_IDLE) {
                    ev.consume();
                    ui.showInteractionDialog(CampaignChatDialogDelegate.createQuickDialogPlugin(this), sector.getPlayerFleet());
                    break;
                }
            }
        }
    }

    @Override
    public void processCampaignInputPreFleetControl(List<InputEventAPI> events) {}

    @Override
    public void processCampaignInputPostCore(List<InputEventAPI> events) {}
}
