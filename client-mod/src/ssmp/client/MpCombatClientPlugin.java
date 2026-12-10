package ssmp.client;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.AdmiralAIPlugin;
import com.fs.starfarer.api.combat.ArmorGridAPI;
import com.fs.starfarer.api.combat.AssignmentTargetAPI;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CollisionClass;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.FluxTrackerAPI;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipEngineControllerAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.mission.FleetSide;
import java.awt.Color;
import java.util.ArrayDeque;
import java.util.ArrayList;
import com.fs.starfarer.api.loading.WeaponGroupType;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.util.vector.Vector2f;
import ssmp.protocol.FleetRoster;
import ssmp.combat.ModuleSlots;
import ssmp.combat.EngineDamage;
import ssmp.combat.MemberCodec;
import ssmp.combat.TargetedSystems;
import com.fs.starfarer.api.ui.LabelAPI;
import org.lwjgl.opengl.GL11;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.MirrorMath;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.RoomState;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;

public final class MpCombatClientPlugin extends BaseEveryFrameCombatPlugin {
    private static volatile boolean mpBattleActive = false;
    private static volatile MpClientNetwork activeNetwork = null;

    private static final long INPUT_INTERVAL_NORMAL_NS = 50_000_000L;
    private static final float MAX_EXTRAPOLATE_SEC = 0.065f;
    private static final float MAX_MISSILE_EXTRAPOLATE_SEC = 0.25f;
    private static final String PROJECTILE_FACTORY_WEAPON = "lightmg";
    private static final String REPLAYED_ORDNANCE = "ssmp_replayed_ordnance";
    private static final String OBSERVED_LOCAL_SHOT = "ssmp_observed_local_shot";
    private static final ShipSystemAPI.SystemState[] SYSTEM_STATES = ShipSystemAPI.SystemState.values();

    private static final class ShipPoseSample {
        int tick;
        long timeNs;
        float x;
        float y;
        float vx;
        float vy;
        float facing;
        float angVel;
        float shieldFacing;
        float shieldArc;
        short engineMask;
        byte flags;
        float[] weaponAngles;
        byte[] weaponFlags;

    }

    private static final class ShipInterpBuffer {
        final List<ShipPoseSample> samples = new ArrayList<ShipPoseSample>(10);

        void push(WorldSnapshot.ShipState st, int tick, long timeNs) {
            if (!samples.isEmpty()) {
                ShipPoseSample last = samples.get(samples.size() - 1);
                if (tick <= last.tick) return;
            }
            ShipPoseSample s = new ShipPoseSample();
            s.tick = tick;
            s.timeNs = timeNs;
            s.x = st.x;
            s.y = st.y;
            s.vx = st.vx;
            s.vy = st.vy;
            s.facing = st.facing;
            s.angVel = st.angVel;
            s.shieldFacing = st.shieldFacing;
            s.shieldArc = st.shieldArc;
            s.engineMask = st.engineMask;
            s.flags = st.flags;
            int wc = st.weapons.size();
            s.weaponAngles = new float[wc];
            s.weaponFlags = new byte[wc];
            for (int i = 0; i < wc; i++) {
                WorldSnapshot.WeaponState ws = st.weapons.get(i);
                s.weaponAngles[i] = ws.currAngle;
                s.weaponFlags[i] = ws.flags;
            }
            samples.add(s);
            while (samples.size() > 32) {
                samples.remove(0);
            }
        }
    }

    private static final class MissilePoseSample {
        int tick;
        long timeNs;
        float x;
        float y;
        float vx;
        float vy;
        float facing, angularVelocity;
        byte flags;
    }

    private static final class MissileInterpBuffer {
        final List<MissilePoseSample> samples = new ArrayList<MissilePoseSample>(8);

        void push(WorldSnapshot.MissileState ms, int tick, long timeNs) {
            if (!samples.isEmpty()) {
                MissilePoseSample last = samples.get(samples.size() - 1);
                if (tick <= last.tick) return;
                timeNs = Math.max(last.timeNs, timeNs);
            }
            MissilePoseSample s = new MissilePoseSample();
            s.tick = tick;
            s.timeNs = timeNs;
            s.x = ms.x;
            s.y = ms.y;
            s.vx = ms.vx;
            s.vy = ms.vy;
            s.facing = ms.facing;
            s.angularVelocity = ms.angularVelocity;
            s.flags = ms.flags;
            samples.add(s);
            while (samples.size() > 32) {
                samples.remove(0);
            }
        }
    }

    public static boolean isMpBattleActive() {
        if (mpBattleActive && Global.getCurrentState() != GameState.COMBAT) {
            forceClearBattleState();
        }
        return mpBattleActive;
    }

    public static void forceClearBattleState() {
        mpBattleActive = false;
        MpClientNetwork net = activeNetwork;
        activeNetwork = null;
        if (net != null) {
            net.stop();
        }
    }

    private static final AdmiralAIPlugin NOOP_ADMIRAL = new AdmiralAIPlugin() {
        @Override public void preCombat() {}
        @Override public void advance(float amount) {}
    };

    private CombatEngineAPI engine;
    private MpClientConfig config;
    private ServerConnectOverlay connectOverlay;
    private final RoomOverlay roomOverlay = new RoomOverlay();
    private final BeamInterceptRenderer intercepts = new BeamInterceptRenderer();
    private final Map<ShipAPI, ShipSystemAPI.SystemState> replicaSystems = new HashMap<>();
    private FleetRoster roster = new FleetRoster();

    private boolean inRoom() {
        if (network == null) return false;
        NetProtocol.JoinAck ack = network.getJoinAck();
        return ack == null || ack.roster.ships.isEmpty();
    }
    private MpClientNetwork network;

    private int frameCount = 0;
    private int activeBattleEpoch = -1;
    private byte myTeamId = 0;
    private int myControlledShipId = -1;
    private byte pendingSwitchSlot = -1;
    private int inputSeq = 0;
    private long lastInputSendNs = 0L;
    private float tacticalPollAccum = 0f;
    private int pendingTacticalAck;
    private TacticalState submittedOrders;
    private TacticalState lastLocalOrders = new TacticalState();
    private int lastLocalTacticalHash = 0;
    private int lastAppliedServerTacticalVersion = -1;
    private boolean surrenderSubmitted;
    private long retreatArmedUntilNs;
    private LabelAPI retreatLabel;
    private static final int RETREAT_WIDTH = 176, RETREAT_HEIGHT = 30;
    private byte lastAnnouncedState = -1;
    private boolean connectAttempted = false;
    private boolean serverAutopilotEnabled = false;
    private boolean localShipOverloaded = false;
    private boolean needInitialPositionSnap = true;
    private boolean prevMouseFireDown = false;

    private boolean receivedControlledState;
    private boolean suppressMouseUntilRelease;
    private final ArrayDeque<NetProtocol.FirePress> pendingFirePresses = new ArrayDeque<>();
    private final ArrayDeque<MpClientNetwork.CombatEvents> eventTimeline = new ArrayDeque<>();
    private boolean localMotionLocked;
    private boolean localShipFlamedOut;
    private int lastSplitEventId;
    private NetProtocol.JoinAck appliedJoin;
    private final Set<Integer> ventingShips = new HashSet<>();
    private final ArrayDeque<WorldSnapshot> poseTimeline = new ArrayDeque<>();
    private final ArrayDeque<PlayerInputFrame.ActionPress> pendingActions = new ArrayDeque<>();
    private boolean urgentInputPending = false;
    private long localSystemGraceUntilMs = 0L;

    private final Map<Integer, ShipInterpBuffer> shipInterpById = new HashMap<Integer, ShipInterpBuffer>();
    private final Map<Integer, MissileInterpBuffer> missileInterpById = new HashMap<Integer, MissileInterpBuffer>();
    private final Set<Integer> fighterIds = new HashSet<>();
    private boolean hasCarrier;
    private final Map<ShipAPI, CollisionClass> spareFighters = new HashMap<>();
    private final Map<Integer, ShipAPI> shipsById = new HashMap<Integer, ShipAPI>();
    private final Map<ShipAPI, Integer> idsByShip = new HashMap<ShipAPI, Integer>();
    private final Map<Integer, RemoteShipReplicaAI> replicaAiByShipId = new HashMap<Integer, RemoteShipReplicaAI>();
    private final Map<Integer, ClientDamageBlocker> blockerByShipId = new HashMap<Integer, ClientDamageBlocker>();
    private final Map<Integer, ShotReplica> projectilesById = new HashMap<>();
    private final Map<Integer, MissileAPI> missilesById = new HashMap<Integer, MissileAPI>();
    private final Map<Integer, ReplicaMissileAI> replicaMissileAiById = new HashMap<Integer, ReplicaMissileAI>();
    private final Set<Integer> deadMissileIds = new HashSet<Integer>();
    private final Set<Integer> killedShipIds = new HashSet<Integer>();
    private final Set<Integer> retreatedShipIds = new HashSet<Integer>();
    private final Set<Integer> seenProjIds = new HashSet<Integer>();
    private final Map<String, String> weaponSoundCache = new HashMap<String, String>();
    private long presentedCombatEvents;
    private WorldSnapshot presentedFull;
    private final List<DamagingProjectileAPI> retireAfterDisplay = new ArrayList<>();
    private boolean prevLocalShieldOn = false;
    private boolean serverTimeoutWarned = false;

    private boolean f9Held = false, f10Held = false;

    private boolean shadowClientMode = false;
    private int shadowTargetEncounterId = 0;
    private boolean shadowClientFinished = false;
    private boolean shadowSawActiveRoom = false;
    private long shadowWaitingRoomSinceNs = 0L;
    private float shadowEndDelay = 0f;
    private long lastReinforceBlockedHintNs = 0L;

    public MpCombatClientPlugin() {
    }

    public boolean isShadowClientFinished() {
        return shadowClientFinished;
    }

    @Override
    public void init(CombatEngineAPI engine) {
        this.engine = engine;
        this.roomOverlay.setShadowClientOverlay(shadowClientMode);
        if (shadowClientMode) {
            this.roomOverlay.setAbortCampaignCallback(() -> finishShadowClientBattle(WorldSnapshot.STATE_DRAW));
        } else {
            this.roomOverlay.setAbortCampaignCallback(null);
        }
        if (activeNetwork != null) {
            activeNetwork.stop();
            activeNetwork = null;
        }
        mpBattleActive = true;
        this.config = MpClientConfig.load();
        this.connectOverlay = new ServerConnectOverlay(this.config);
        this.network = null;
        this.connectAttempted = false;
        this.activeBattleEpoch = -1;
        this.frameCount = 0;
        this.lastLocalTacticalHash = 0;
        this.lastAppliedServerTacticalVersion = -1;
        pendingActions.clear();
        this.urgentInputPending = false;
        this.needInitialPositionSnap = true;

        engine.addLayeredRenderingPlugin(intercepts);
        engine.setDoNotEndCombat(true);
        engine.setPaused(true);

        CombatFleetManagerAPI fmPlayer = engine.getFleetManager(FleetSide.PLAYER);
        CombatFleetManagerAPI fmEnemy = engine.getFleetManager(FleetSide.ENEMY);
        preventNativeFullRetreat(fmPlayer);
        fmPlayer.setAdmiralAI(NOOP_ADMIRAL);
        fmEnemy.setAdmiralAI(NOOP_ADMIRAL);
        fmPlayer.setSuppressDeploymentMessages(true);
        fmEnemy.setSuppressDeploymentMessages(true);

        List<FleetMemberAPI> playerReserves = fmPlayer.getReservesCopy();
        for (int i = 1; i < playerReserves.size(); i++) {
            fmPlayer.removeFromReserves(playerReserves.get(i));
        }
        List<FleetMemberAPI> enemyReserves = fmEnemy.getReservesCopy();
        for (int i = 0; i < enemyReserves.size(); i++) {
            fmEnemy.removeFromReserves(enemyReserves.get(i));
        }
    }

    public void attachShadowClient(CombatEngineAPI engine) {
        attachShadowClient(engine, 0);
    }

    public void attachShadowClient(CombatEngineAPI engine, int encounterId) {
        this.shadowClientMode = true;
        this.shadowTargetEncounterId = Math.max(0, encounterId);
        this.shadowClientFinished = false;
        this.shadowSawActiveRoom = false;
        this.shadowWaitingRoomSinceNs = 0L;
        this.shadowEndDelay = 0f;
        init(engine);
        if (config.serverHost != null && !config.serverHost.isEmpty() && config.serverPort > 0) {
            connectOverlay.hide();
            startConnecting(config.playerName, config.serverHost, config.serverPort);
        } else {
            connectOverlay.show();
        }
    }

    private void startConnecting(String playerName, String host, int port) {
        String cleanName = (playerName != null && !playerName.isEmpty()) ? playerName : "Pilot";
        String certificate = connectOverlay.certificateFor(host);
        boolean sameIdentity = network != null && config.playerName.equals(cleanName) && config.serverHost.equalsIgnoreCase(host)
                && config.serverPort == port && config.serverCertificateSha256.equalsIgnoreCase(certificate);
        long token = 0L;
        if (this.network != null) {
            this.network.stop();
            if (sameIdentity) token = this.network.resumeToken();
            if (activeNetwork == this.network) activeNetwork = null;
            this.network = null;
        }
        if (activeNetwork != null) {
            activeNetwork.stop();
            activeNetwork = null;
        }
        String accessToken = MpClientConfig.load().accessToken;
        this.config = new MpClientConfig();
        this.config.playerName = cleanName;
        this.config.serverHost = host;
        this.config.serverPort = port;
        this.config.serverCertificateSha256 = certificate;
        this.config.accessToken = accessToken;
        MpClientConfig.remember(cleanName, host, port, certificate);
        MpClientConfig netCfg = new MpClientConfig();
        netCfg.playerName = (shadowClientMode && shadowTargetEncounterId > 0)
                ? ("__ssmp_enc__:" + shadowTargetEncounterId + ":" + cleanName)
                : cleanName;
        netCfg.serverHost = host;
        netCfg.serverPort = port;
        netCfg.serverCertificateSha256 = certificate;
        netCfg.accessToken = accessToken;
        this.activeBattleEpoch = -1;
        this.lastAnnouncedState = -1;
        this.connectAttempted = true;
        this.lastAppliedServerTacticalVersion = -1;
        this.needInitialPositionSnap = true;

        if (!sameIdentity || token == 0L) roomOverlay.reset();
        this.network = new MpClientNetwork(netCfg, token);
        activeNetwork = this.network;
        this.network.attachPresentation();
        this.network.notifyPluginAlive();
        this.network.start();
        this.serverTimeoutWarned = false;
        if (this.connectOverlay != null) {
            this.connectOverlay.setCanDisconnect(true);
        }

        if (engine != null) {
            engine.setPaused(false);
        }
        safeAddMessage(Color.CYAN, "[SS-MP] Connecting as " + cleanName + " -> " + host + ":" + port
                + (shadowTargetEncounterId > 0 ? (" (enc #" + shadowTargetEncounterId + ")") : "") + " ...");
    }

    private void disconnectFromServer(String reason) {
        if (shadowClientMode) {
            finishShadowClientBattle(WorldSnapshot.STATE_DRAW);
            return;
        }
        if (this.network != null) {
            this.network.stop();
            this.network = null;
        }
        if (activeNetwork != null) {
            activeNetwork.stop();
            activeNetwork = null;
        }
        this.connectAttempted = false;
        this.activeBattleEpoch = -1;
        this.lastAnnouncedState = -1;
        this.serverTimeoutWarned = false;
        if (this.connectOverlay != null) {
            this.connectOverlay.setCanDisconnect(false);
            this.connectOverlay.show();
        }
        if (this.engine != null) {
            this.engine.setPaused(true);
        }
        safeAddMessage(Color.ORANGE, "[SS-MP] " + reason);
    }

    @Override
    public void processInputPreCoreControls(float amount, List<InputEventAPI> events) {
        if (engine == null || events == null || shadowClientFinished) return;

        if (shadowClientMode) {
            for (int i = 0; i < events.size(); i++) {
                InputEventAPI ev = events.get(i);
                if (!ev.isConsumed() && ev.isKeyDownEvent() && ev.getEventValue() == Keyboard.KEY_G) {
                    ev.consume();
                    long nowNs = System.nanoTime();
                    if (nowNs - lastReinforceBlockedHintNs >= 2_000_000_000L) {
                        lastReinforceBlockedHintNs = nowNs;
                        safeAddMessage(Color.YELLOW, "[SS-MP] 联机合战期间禁用原版 G 键增援（同星系特遣队战舰已自动编入参战）。");
                    }
                }
            }
        }

        boolean commandUiOpen = engine.getCombatUI() != null && engine.getCombatUI().isShowingCommandUI();
        if (connectOverlay != null && connectOverlay.isVisible()) {
            if (commandUiOpen) return;
            if (Mouse.isButtonDown(0)) suppressMouseUntilRelease = true;
            if (engine.getCombatUI() != null) engine.getCombatUI().setDisablePlayerShipControlOneFrame(true);
            connectOverlay.setCanDisconnect(network != null);
            connectOverlay.processInput(amount, events, new ServerConnectOverlay.ConnectCallback() {
                @Override
                public void onConnect(String playerName, String host, int port) {
                    startConnecting(playerName, host, port);
                }

                @Override
                public void onDisconnect() {
                    if (shadowClientMode) {
                        finishShadowClientBattle(WorldSnapshot.STATE_DRAW);
                    } else {
                        disconnectFromServer("Disconnected from server.");
                    }
                }
            });
            return;
        }

        if (inRoom()) {
            if (commandUiOpen) return;
            if (engine.getCombatUI() != null) engine.getCombatUI().setDisablePlayerShipControlOneFrame(true);
            roomOverlay.input(network, events);
            return;
        }
        if (appliedJoin != null && engine.isPaused()) engine.setPaused(false);
        engine.getTimeMult().unmodify();

        boolean showRetreat = canOrderRetreat();
        if (!showRetreat) retreatArmedUntilNs = 0;
        long nowMs = System.currentTimeMillis();
        float sh = Global.getSettings().getScreenHeight();
        for (int i = 0; i < events.size(); i++) {
            InputEventAPI ev = events.get(i);
            if (ev.isLMBUpEvent()) suppressMouseUntilRelease = false;
            if (ev.isLMBDownEvent() && (ev.isConsumed() || !canIssueManualInput())) suppressMouseUntilRelease = true;
            if (ev.isConsumed()) continue;
            if (showRetreat && handleRetreatButton(ev)) continue;

            if (ev.isKeyboardEvent()) {
                int key = ev.getEventValue();
                if (key >= Keyboard.KEY_F1 && key <= Keyboard.KEY_F8) {
                    if (ev.isKeyDownEvent() && !ev.isRepeat()) {
                        triggerSlotOrCampaignSwitch((byte) (key - Keyboard.KEY_F1));
                    }
                    ev.consume();
                    continue;
                }
                if (key == Keyboard.KEY_U) {
                    if (ev.isKeyDownEvent() && !ev.isRepeat()) {
                        toggleServerAutopilot();
                    }
                    ev.consume();
                    continue;
                }
            }
            if (canIssueManualInput() && !ev.isRepeat()) {
                if (ev.isControlDownEvent("SHIP_USE_SYSTEM")) {
                    captureAction(PlayerInputFrame.CMD_USE_SYSTEM);
                    ShipAPI source = shipsById.get(myControlledShipId);
                    if (source != null && TargetedSystems.supported(source.getSystem())) ev.consume();
                    urgentInputPending = true;
                    localSystemGraceUntilMs = nowMs + 800L;
                    continue;
                } else if (ev.isControlDownEvent("SHIP_VENT_FLUX")) {
                    captureAction(PlayerInputFrame.CMD_VENT_FLUX);
                    urgentInputPending = true;
                    ev.consume();
                } else if (ev.isControlDownEvent("SHIP_PULL_BACK_FIGHTERS")) {
                    captureAction(PlayerInputFrame.CMD_PULL_BACK_FIGHTERS);
                    urgentInputPending = true;
                    continue;
                }
            }
            if (ev.isConsumed()) continue;
            if (ev.isKeyboardEvent() && (ev.getEventValue() == Keyboard.KEY_SPACE
                    || ev.getEventValue() == Keyboard.KEY_PAUSE || ev.getEventValue() == Keyboard.KEY_G)) {
                ev.consume();
                continue;
            }

            if (ev.isMouseDownEvent() && ev.getX() <= 54 && ev.getY() >= sh * 0.38f && ev.getY() <= sh * 0.62f) {
                if (ev.isLMBDownEvent()) suppressMouseUntilRelease = true;
                ev.consume();
            } else if (ev.isLMBDownEvent() && canIssueManualInput() && !suppressMouseUntilRelease) {
                captureFirePress(ev);
            }
        }
    }

    private boolean combatUiHasFocus() {
        return (connectOverlay != null && connectOverlay.isVisible()) || engine.isUIShowingDialog()
                || (engine.getCombatUI() != null && engine.getCombatUI().isShowingCommandUI());
    }

    private boolean canIssueManualInput() {
        return receivedControlledState && myControlledShipId > 0 && network != null && appliedJoin != null
                && network.getJoinAck() == appliedJoin && !localShipOverloaded && !isLocalFlagshipAutopilot()
                && !combatUiHasFocus();
    }

    private void captureAction(int command) {
        ShipAPI ship = shipsById.get(myControlledShipId);
        if (ship == null) return;
        ViewportAPI view = engine.getViewport();
        Vector2f aim = ship.getMouseTarget();
        if (view == null && aim == null) return;
        float x = view == null ? aim.x : view.convertScreenXToWorldX(Mouse.getX());
        float y = view == null ? aim.y : view.convertScreenYToWorldY(Mouse.getY());
        int target = idsByShip.getOrDefault(ship.getShipTarget(), -1);
        pendingActions.addLast(new PlayerInputFrame.ActionPress(command, activeBattleEpoch, myControlledShipId, target, x, y));
    }

    private void captureFirePress(InputEventAPI event) {
        ShipAPI ship = shipsById.get(myControlledShipId);
        if (ship == null || !ship.isAlive() || ship.isHulk() || ship.isHoldFire()) return;
        List<WeaponGroupAPI> groups = ship.getWeaponGroupsCopy();
        WeaponGroupAPI selected = ship.getSelectedGroupAPI();
        int group = 0;
        while (group < groups.size() && groups.get(group) != selected) group++;
        ViewportAPI view = engine.getViewport();
        if (selected == null || group >= groups.size() || group >= 8 || view == null) return;
        NetProtocol.FirePress press = new NetProtocol.FirePress();
        press.battleEpoch = activeBattleEpoch;
        press.shipId = myControlledShipId;
        press.group = (byte) group;
        Integer locked = idsByShip.get(ship.getShipTarget());
        press.targetShipId = locked == null ? -1 : locked;
        press.viewTick = network.visibleTick();
        press.x = view.convertScreenXToWorldX(event.getX());
        press.y = view.convertScreenYToWorldY(event.getY());
        pendingFirePresses.addLast(press);
        urgentInputPending = true;
    }

    private boolean isLocalFlagshipAutopilot() {
        return serverAutopilotEnabled || (engine.getCombatUI() != null && engine.getCombatUI().isAutopilotOn());
    }

    private void toggleServerAutopilot() {
        serverAutopilotEnabled = !serverAutopilotEnabled;
        urgentInputPending = true;
        ShipAPI myShip = shipsById.get(myControlledShipId);
        needInitialPositionSnap = true;
        if (!serverAutopilotEnabled && myShip != null) {
            shipInterpById.remove(myControlledShipId);
            forgetVisuals(myShip);
            restoreManualWeaponControl(myShip);
        }
        if (serverAutopilotEnabled) {
            safeAddMessage(Color.YELLOW, "[SS-MP] Autopilot ON: Flagship handed over to SERVER AI (Press U to resume manual control)");
        } else {
            safeAddMessage(Color.GREEN, "[SS-MP] Autopilot OFF: Manual control resumed");
        }
    }

    private static void restoreManualWeaponControl(ShipAPI ship) {
        if (ship == null) return;
        List<WeaponAPI> wpns = ship.getAllWeapons();
        for (int i = 0; i < wpns.size(); i++) {
            WeaponAPI w = wpns.get(i);
            w.setSuspendAutomaticTurning(false);
            w.setForceNoFireOneFrame(false);
            w.setForceFireOneFrame(false);
        }
    }

    @Override
    public void advance(float amount, List<InputEventAPI> events) {
        if (engine == null || shadowClientFinished) return;
        frameCount++;
        intercepts.beginFrame();
        missilesCreatedThisFrame.clear();
        if (network != null) {
            network.notifyPluginAlive();
        }

        if (engine.isCombatOver()) {
            mpBattleActive = false;
            if (network != null) {
                network.stop();
                network = null;
                activeNetwork = null;
            }
            return;
        }

        pollHotkeys();
        if (inRoom()) {
            engine.setPaused(true);
            appliedJoin = null;
            receivedControlledState = false;
            myControlledShipId = -1;
            clearInputLatches();
            if (network != null) {
                if (shadowClientMode && network.isJoinRejected()) {
                    safeAddMessage(Color.YELLOW, "[SS-MP] 当前战局已结束或拒绝加入，返回联机大地图。");
                    finishShadowClientBattle(WorldSnapshot.STATE_DRAW);
                    return;
                }
                network.drainBattleUpdateIfWaiting();
                if (shadowClientMode) {
                    RoomState r = network.getRoom();
                    if (r != null) {
                        if (r.phase == RoomState.CAMPAIGN_CLAIM || r.phase == RoomState.IN_BATTLE) {
                            shadowSawActiveRoom = true;
                            shadowWaitingRoomSinceNs = 0L;
                        } else if (r.phase == RoomState.WAITING) {
                            if (shadowSawActiveRoom) {
                                finishShadowClientBattle(WorldSnapshot.STATE_DRAW);
                                return;
                            }
                            long nowNs = System.nanoTime();
                            if (shadowWaitingRoomSinceNs == 0L) {
                                shadowWaitingRoomSinceNs = nowNs;
                            }
                            if (nowNs - shadowWaitingRoomSinceNs >= 10_000_000_000L) {
                                safeAddMessage(Color.YELLOW, "[SS-MP] 当前联机战局已结束，返回联机大地图。");
                                finishShadowClientBattle(WorldSnapshot.STATE_DRAW);
                                return;
                            }
                        }
                    }
                }
            }
            return;
        }

        boolean panelOpen = connectOverlay != null && connectOverlay.isVisible();
        if (panelOpen && (network == null || !network.isConnected())) {
            if (!engine.isPaused()) {
                engine.setPaused(true);
            }
            updateStatusHud(null, null);
            return;
        }

        if (appliedJoin == null) {
            if (!engine.isPaused()) engine.setPaused(true);
        } else if (engine.isPaused()) {
            engine.setPaused(false);
        }
        engine.getTimeMult().unmodify();

        if ((panelOpen || serverAutopilotEnabled || localShipOverloaded || !receivedControlledState || myControlledShipId <= 0) && engine.getCombatUI() != null) {
            engine.getCombatUI().setDisablePlayerShipControlOneFrame(true);
        }

        ShipAPI localShip = shipsById.get(myControlledShipId);
        if (localShip != null && localShip.isAlive() && !localShip.isHulk() && !killedShipIds.contains(myControlledShipId)) {
            if (localShipFlamedOut) blockLocalThrusters(localShip);
            if (localShipOverloaded) {
                enforceLocalOverloadLockout(localShip);
            } else {
                if (!isLocalFlagshipAutopilot()) {
                    localShip.blockCommandForOneFrame(ShipCommand.VENT_FLUX);
                    suppressLocalMissileWeaponFire(localShip);
                }
            }
        }

        if (network == null) {
            updateStatusHud(null, null);
            return;
        }

        MpClientNetwork.BattleUpdate update = network.drainBattleUpdate();
        NetProtocol.JoinAck ack = update.join;
        WorldSnapshot latestSnap = update.latest;

        if (ack == null || ack.roster.ships.isEmpty()) {
            engine.setPaused(true);
            appliedJoin = null;
            myControlledShipId = -1;
            receivedControlledState = false;
            updateStatusHud(null, null);
            return;
        }
        if (ack != appliedJoin) {
            if (ack.campaignMode && ack.roster.campaignBundle == null) {
                CampaignBattleBundle cached = network.getCampaignBundle(ack.campaignBundleId);
                if (cached == null) {
                    engine.setPaused(true);
                    updateStatusHud(ack, latestSnap);
                    return;
                }
                ack.roster.campaignBundle = cached;
            }
            appliedJoin = ack;
            roster = ack.roster;
            myTeamId = ack.teamId;
            myControlledShipId = ack.controlledShipId;
            network.beginDeployment();
            try {
                spawnOrResetClientShips(ack.battleEpoch);
            } finally {
                network.endDeployment();
            }
            String sideLabel = myTeamId < 0 ? "SPECTATOR" : myTeamId == 0 ? "TEAM A" : "TEAM B";
            safeAddMessage(Color.GREEN, "[SS-MP] Connected to " + sideLabel
                    + " | Tab=Tactical Orders | U=Server AI | F9=Reset | F10=Server/Leave");
        }

        List<String> notices = update.notices;
        for (int i = 0; i < notices.size(); i++) {
            safeAddMessage(Color.ORANGE, notices.get(i));
        }

        if (ack != null) {
            long lastRxMs = network.getLastSnapshotReceivedMs();
            if (lastRxMs > 0L && (System.currentTimeMillis() - lastRxMs > 5000L)) {
                if (!serverTimeoutWarned) {
                    serverTimeoutWarned = true;
                    safeAddMessage(Color.RED, "[SS-MP] Lost connection to server (timed out). Press F10 to reconnect or leave.");
                }
            } else {
                serverTimeoutWarned = false;
            }
        }

        if (lastInputSendNs != 0L && System.nanoTime() - lastInputSendNs > 500_000_000L) needInitialPositionSnap = true;
        observeLocalAmmo();
        observeLocalShots();
        for (WorldSnapshot snap : update.live) {
            if (snap.controlledShipId != myControlledShipId) switchLocalControlledShip(snap.controlledShipId);
            ingestLiveControl(snap);
        }
        for (WorldSnapshot snap : update.snapshots) ingestSnapshot(snap);
        eventTimeline.addAll(update.events);
        if (hasCarrier) hideUnassignedFighters();

        if (latestSnap != null) {
            long renderNs = update.renderNs;
            advanceCombatTimeline(renderNs);
            advanceProjectileReplicas(renderNs);
            cleanupUntrackedOrdnance();
            interpolateRemoteEntities(renderNs);
            presentVisualEdges();
            smoothLocalFlagshipFlux(latestSnap, amount);
            if (!panelOpen && myTeamId >= 0) syncTacticalOrders(latestSnap, amount);
            if (presentedFull != null) {
                announceStateChange(presentedFull);
                if (shadowClientMode && !shadowClientFinished && isTerminalState(presentedFull.battleState)) {
                    shadowEndDelay += amount;
                    if (shadowEndDelay >= 1.5f) {
                        finishShadowClientBattle(presentedFull.battleState);
                        return;
                    }
                }
            }
        }

        boolean buttonDown = Mouse.isButtonDown(0);
        if (!buttonDown) suppressMouseUntilRelease = false;
        else if (!canIssueManualInput()) suppressMouseUntilRelease = true;
        boolean mouseFire = canIssueManualInput() && !suppressMouseUntilRelease && buttonDown;
        if (mouseFire != prevMouseFireDown) {
            prevMouseFireDown = mouseFire;
            urgentInputPending = true;
        }
        ShipAPI myShipForUrgent = shipsById.get(myControlledShipId);
        if (myShipForUrgent != null && !isLocalFlagshipAutopilot()
                && myShipForUrgent.isAlive() && !myShipForUrgent.isHulk()
                && myShipForUrgent.getHitpoints() > 0f && !killedShipIds.contains(myControlledShipId)) {
            ShieldAPI mySh = myShipForUrgent.getShield();
            boolean curShieldOn = (mySh != null && mySh.isOn()) || myShipForUrgent.isPhased();
            if (curShieldOn != prevLocalShieldOn) {
                prevLocalShieldOn = curShieldOn;
                urgentInputPending = true;
            }
        }
        long nowNs = System.nanoTime();
        if (!canIssueManualInput()) clearManualActions();
        if (urgentInputPending || !pendingActions.isEmpty() || !pendingFirePresses.isEmpty() || nowNs - lastInputSendNs >= INPUT_INTERVAL_NORMAL_NS) {
            lastInputSendNs = nowNs;
            urgentInputPending = false;
            sendLocalInputFrame();
        }

        updateStatusHud(ack, latestSnap);
    }

    private void registerReplica(int id, ShipAPI ship) {
        ClientDamageBlocker blocker = new ClientDamageBlocker();
        ship.addListener(blocker);

        RemoteShipReplicaAI replicaAI = new RemoteShipReplicaAI(ship);
        ship.setShipAI(replicaAI);

        shipsById.put(id, ship);
        idsByShip.put(ship, id);
        replicaAiByShipId.put(id, replicaAI);
        blockerByShipId.put(id, blocker);
    }

    private void reconcileFighters(WorldSnapshot snap) {
        if (!hasCarrier) return;
        Set<Integer> gone = new HashSet<>(fighterIds);
        for (WorldSnapshot.ShipState state : snap.ships) {
            if (state.carrierId <= 0) continue;
            gone.remove(state.shipId);
            ShipAPI existing = shipsById.get(state.shipId);
            if (existing != null && engine.isEntityInPlay(existing) && existing.isAlive()) continue;
            if (existing != null) removeFighterReplica(state.shipId);
            ShipAPI carrier = shipsById.get(state.carrierId);
            if (carrier == null) continue;
            ShipAPI match = null;
            float closest = Float.POSITIVE_INFINITY;
            for (ShipAPI ship : engine.getShips()) {
                if (!ship.isFighter() || !ship.isAlive() || ship.getWing() == null || idsByShip.containsKey(ship)
                        || ship.getWing().getSourceShip() != carrier
                        || !state.fighterVariant.equals(ship.getWing().getSpec().getVariantId())) continue;
                float dx = ship.getLocation().x - state.x;
                float dy = ship.getLocation().y - state.y;
                float distance = dx * dx + dy * dy;
                if (distance < closest) { closest = distance; match = ship; }
            }
            if (match == null) {
                CombatFleetManagerAPI manager = engine.getFleetManager(state.teamId == 0 ? FleetSide.PLAYER : FleetSide.ENEMY);
                match = manager.spawnShipOrWing(state.fighterVariant, new Vector2f(state.x, state.y), state.facing, 0f);
                if (match == null) continue;
            }
            CollisionClass collision = spareFighters.remove(match);
            if (collision != null) {
                match.setDoNotRender(false);
                match.setCollisionClass(collision);
                match.setHoldFire(false);
            }
            match.getLocation().set(state.x, state.y);
            match.getVelocity().set(state.vx, state.vy);
            match.setFacing(state.facing);
            match.setInvalidTransferCommandTarget(true);
            registerReplica(state.shipId, match);
            fighterIds.add(state.shipId);
        }
        for (int id : gone) removeFighterReplica(id);
    }

    private void hideUnassignedFighters() {
        Iterator<ShipAPI> spare = spareFighters.keySet().iterator();
        while (spare.hasNext()) {
            if (!engine.isEntityInPlay(spare.next())) spare.remove();
        }
        for (ShipAPI ship : engine.getShips()) {
            if (!ship.isFighter() || ship.getWing() == null || !idsByShip.containsKey(ship.getWing().getSourceShip())
                    || idsByShip.containsKey(ship) || spareFighters.containsKey(ship)) continue;
            spareFighters.put(ship, ship.getCollisionClass());
            ship.setCollisionClass(CollisionClass.NONE);
            ship.setDoNotRender(true);
            ship.setHoldFire(true);
            ship.setShipAI(null);
        }
    }

    private void removeFighterReplica(int id) {
        fighterIds.remove(id);
        ShipAPI ship = shipsById.remove(id);
        idsByShip.remove(ship);
        if (ship != null && engine.isEntityInPlay(ship)) engine.removeEntity(ship);
        shipInterpById.remove(id);
        replicaAiByShipId.remove(id);
        blockerByShipId.remove(id);
        ventingShips.remove(id);
        killedShipIds.remove(id);
        if (ship != null) {
            forgetVisuals(ship);
            previousDisplayedPose.remove(id);
        }
    }

    private final Set<Integer> missilesCreatedThisFrame = new HashSet<>();
    private final Set<Integer> earlyLauncherEffects = new HashSet<>();

    private void presentLocalLaunches(WorldSnapshot snap) {
        ShipAPI ship = shipsById.get(myControlledShipId);
        if (ship == null) return;
        for (WorldSnapshot.MissileState ms : snap.missiles) {
            if (ms.sourceShipId != myControlledShipId || (ms.flags & WorldSnapshot.MISSILE_LAUNCHED) == 0
                    || (ms.flags & WorldSnapshot.MISSILE_SUBMUNITION) != 0) continue;
            int slot = ms.weaponIndex & 0xff;
            List<WeaponAPI> weapons = ship.getAllWeapons();
            if (slot == 255 || slot >= weapons.size()) continue;
            WeaponAPI weapon = weapons.get(slot);
            if (!ms.weaponSpecId.equals(weapon.getId()) || !earlyLauncherEffects.add(ms.missileId)) continue;
            Vector2f point = ms.muzzle < 0 ? weapon.getLocation() : weapon.getFirePoint(ms.muzzle);
            if (point == null) point = weapon.getLocation();
            engine.spawnMuzzleFlashOrSmoke(ship, point, weapon.getSpec(), weapon.getCurrAngle());
            playWeaponFireSound(weapon, point, ship.getVelocity());
        }
    }

    private void ingestLiveControl(WorldSnapshot snap) {
        presentLocalLaunches(snap);
        for (WorldSnapshot.ShipState st : snap.ships) {
            if (st.shipId != myControlledShipId) continue;
            ShipAPI ship = shipsById.get(st.shipId);
            if (ship == null) continue;

            boolean srvAlive = (st.flags & WorldSnapshot.SHIP_ALIVE) != 0;
            boolean srvHulk = (st.flags & WorldSnapshot.SHIP_HULK) != 0;
            boolean srvDead = !srvAlive || srvHulk || st.hp < 1.0f;

            if (srvDead) {
                receivedControlledState = false;
                localMotionLocked = false;
                localShipOverloaded = false;
                if (killedShipIds.contains(st.shipId)) enforceDeadShipState(ship);
                continue;
            }

            updateShipLabelAndOwnership(ship, st);
            boolean flamedOut = (st.flags & WorldSnapshot.SHIP_FLAMED_OUT) != 0;
            boolean venting = (st.flags & WorldSnapshot.SHIP_VENTING) != 0;

            boolean srvOverloadedFlag = (st.flags & WorldSnapshot.SHIP_OVERLOADED) != 0;
            boolean firstControlledState = !receivedControlledState;
            receivedControlledState = true;
            boolean wasOverloaded = localShipOverloaded;
            boolean motionLocked = srvOverloadedFlag || venting || flamedOut
                    || combatUiHasFocus() || isLocalFlagshipAutopilot();
            if (firstControlledState || (localMotionLocked && !motionLocked)) {
                List<WeaponAPI> weapons = ship.getAllWeapons();
                for (int i = 0; i < Math.min(weapons.size(), st.weapons.size()); i++) {
                    weapons.get(i).setRemainingCooldownTo(st.weapons.get(i).cooldownRemaining);
                }
            }
            if (firstControlledState) ship.setControlsLocked(srvOverloadedFlag);
            if ((firstControlledState || localMotionLocked) && !motionLocked) {
                forgetVisuals(ship);
                needInitialPositionSnap = true;
                restoreManualWeaponControl(ship);
            }
            localMotionLocked = motionLocked;
            localShipOverloaded = srvOverloadedFlag;
            localShipFlamedOut = flamedOut;
            if (wasOverloaded && !srvOverloadedFlag) {
                ship.setControlsLocked(false);
                shipInterpById.remove(st.shipId);
                restoreManualWeaponControl(ship);
            }

            boolean isLocalControlled = !isLocalFlagshipAutopilot() && !srvOverloadedFlag && !combatUiHasFocus();

            if (isLocalControlled && !localMotionLocked) {
                shipInterpById.remove(st.shipId);
                if (snap.battleState == WorldSnapshot.STATE_WAITING) {
                    ship.getLocation().set(st.x, st.y);
                    ship.getVelocity().set(0f, 0f);
                    ship.setFacing(st.facing);
                    ship.setAngularVelocity(0f);
                    needInitialPositionSnap = false;
                } else if (snap.forcePositionReset || needInitialPositionSnap) {
                    ship.getLocation().set(st.x, st.y);
                    ship.getVelocity().set(st.vx, st.vy);
                    ship.setFacing(st.facing);
                    ship.setAngularVelocity(st.angVel);
                    needInitialPositionSnap = false;
                }
            } else if ((snap.forcePositionReset || needInitialPositionSnap)
                    && !isLocalFlagshipAutopilot() && !srvOverloadedFlag) {
                ship.getLocation().set(st.x, st.y);
                ship.getVelocity().set(st.vx, st.vy);
                ship.setFacing(st.facing);
                ship.setAngularVelocity(st.angVel);
                needInitialPositionSnap = false;
            }
            applyShipCombatState(ship, st, isLocalControlled, snap.lastProcessedInputSeq);
            return;
        }
    }

    private void ingestSnapshot(WorldSnapshot snap) {
        long recvNs = snap.sampleTimeNs;
        for (WorldSnapshot.ShipState st : snap.ships) {
            if ((st.flags & WorldSnapshot.SHIP_ALIVE) != 0 && (st.flags & WorldSnapshot.SHIP_HULK) == 0
                    && (st.shipId != myControlledShipId || localMotionLocked)) queueShipPose(st, snap.tick, recvNs);
        }
        for (WorldSnapshot.MissileState ms : snap.missiles) {
            if (deadMissileIds.contains(ms.missileId)) continue;
            MissileInterpBuffer buffer = missileInterpById.get(ms.missileId);
            if (buffer == null) {
                buffer = new MissileInterpBuffer();
                missileInterpById.put(ms.missileId, buffer);
            }
            buffer.push(ms, snap.tick, recvNs);
        }
        poseTimeline.addLast(snap);
    }

    private void queueShipPose(WorldSnapshot.ShipState st, int tick, long timeNs) {
        ShipInterpBuffer buffer = shipInterpById.get(st.shipId);
        if (buffer == null) {
            buffer = new ShipInterpBuffer();
            shipInterpById.put(st.shipId, buffer);
        }
        buffer.push(st, tick, timeNs);
    }

    private void applyShipCombatState(ShipAPI ship, WorldSnapshot.ShipState st, boolean isLocalControlled, int confirmedInput) {
        ship.setCurrentCR(st.currentCR);
        ShipEngineControllerAPI engines = ship.getEngineController();
        EngineDamage.apply(engines, st.engineDamage);
        if ((st.flags & WorldSnapshot.SHIP_FLAMED_OUT) != 0 && engines != null
                && !engines.isFlamedOut() && !engines.isFlamingOut()) engines.forceFlameout();
        ship.setHitpoints(Math.max(1f, st.hp));
        FluxTrackerAPI flux = ship.getFluxTracker();
        if (flux != null) {
            boolean srvOverloaded = (st.flags & WorldSnapshot.SHIP_OVERLOADED) != 0;
            boolean srvVenting = (st.flags & WorldSnapshot.SHIP_VENTING) != 0;
            if (!isLocalControlled || srvVenting) {
                flux.setCurrFlux(st.currFlux);
                flux.setHardFlux(st.hardFlux);
            }
            if (srvOverloaded && !flux.isOverloaded()) {
                if (flux.isVenting()) {
                    flux.stopVenting();
                }
                ShieldAPI sh = ship.getShield();
                if (sh != null && sh.isOn()) {
                    sh.toggleOff();
                }
                flux.setCurrFlux(Math.max(st.currFlux, flux.getMaxFlux() * 0.99f));
                flux.forceOverload(0f);
                triggerOverloadVfx(ship);
            } else if (!srvOverloaded && flux.isOverloaded()) {
                flux.stopOverload();
            }
            if (srvVenting && ventingShips.add(st.shipId) && !flux.isVenting()) {
                flux.ventFlux();
            } else if (!srvVenting) {
                ventingShips.remove(st.shipId);
                if (flux.isVenting()) flux.stopVenting();
            }
        }

        if (!isLocalControlled && st.cloakState >= 0 && ship.getPhaseCloak() != null) {
            ShipSystemAPI cloak = ship.getPhaseCloak();
            if (st.cloakState < SYSTEM_STATES.length) {
                ShipSystemAPI.SystemState state = SYSTEM_STATES[st.cloakState];
                float progress = state == ShipSystemAPI.SystemState.OUT ? 1f - st.cloakEffect : st.cloakEffect;
                cloak.forceState(state, progress);
                if (state == ShipSystemAPI.SystemState.COOLDOWN) cloak.setCooldownRemaining(st.cloakCooldown);
            }
            boolean phased = (st.flags & WorldSnapshot.SHIP_PHASED) != 0;
            if (ship.isPhased() != phased) ship.setPhased(phased);
        }

        ShieldAPI shield = ship.getShield();
        if (shield != null && shield.getType() != ShieldAPI.ShieldType.NONE && !isLocalControlled) {
            boolean srvShieldOn = (st.flags & WorldSnapshot.SHIP_SHIELD_ON) != 0;
            shieldEdges.computeIfAbsent(shield, ignored -> new VisualEdges()).add(srvShieldOn ? 1 : 0);
        }

        boolean graceElapsed = !isLocalControlled || System.currentTimeMillis() >= localSystemGraceUntilMs;
        ShipSystemAPI sys = ship.getSystem();
        if (sys != null) {
            boolean srvSysActive = (st.flags & WorldSnapshot.SHIP_SYSTEM_ACTIVE) != 0;
            int srvSysOrd = st.systemState & 0xFF;
            boolean srvInCooldown = (srvSysOrd == ShipSystemAPI.SystemState.COOLDOWN.ordinal());

            if (!isLocalControlled || TargetedSystems.supported(sys)) {
                applyReplicaSystem(ship, st);
            } else {
                if (sys.getMaxAmmo() > 0 && graceElapsed && sys.getAmmo() != st.systemAmmo) {
                    sys.setAmmo(st.systemAmmo);
                }
                if (!sys.isActive() && !srvSysActive && graceElapsed
                        && srvInCooldown && st.systemCooldown > 0.1f
                        && Math.abs(sys.getCooldownRemaining() - st.systemCooldown) > 0.45f) {
                    sys.setCooldownRemaining(st.systemCooldown);
                }
            }
        }

        List<WeaponAPI> weapons = ship.getAllWeapons();
        int wCount = Math.min(weapons.size(), st.weapons.size());
        for (int w = 0; w < wCount; w++) {
            WeaponAPI wpn = weapons.get(w);
            WorldSnapshot.WeaponState ws = st.weapons.get(w);
            if (!isLocalControlled && ws.animationFrame >= 0) {
                com.fs.starfarer.api.AnimationAPI animation = wpn.getAnimation();
                if (animation != null && ws.animationFrame < animation.getNumFrames()) {
                    weaponFrames.put(animation, (int) ws.animationFrame);
                }
            }
            boolean disabled = (ws.flags & WorldSnapshot.WPN_DISABLED) != 0;
            if (disabled && !wpn.isDisabled()) wpn.disable(false);
            if (wpn.isForceDisabled() != disabled) wpn.setForceDisabled(disabled);
            if (!disabled && wpn.isDisabled()) wpn.repair();
            if (disabled) wpn.setForceNoFireOneFrame(true);
            if (wpn.usesAmmo()) {
                if (!isLocalControlled) wpn.setAmmo(ws.ammo);
                else ammoPredictions.computeIfAbsent(wpn, ignored -> new AmmoPrediction()).apply(wpn, ws.ammo, confirmedInput);
            }
        }
    }

    private static boolean isTeleportSystem(ShipSystemAPI system) {
        if (system == null) return false;
        if (system.getSpecAPI() != null && system.getSpecAPI().isRenderCopyDuringTeleport()) return true;
        String id = system.getId();
        return "displacer".equals(id) || "displacer_degraded".equals(id) || "displacer_threat".equals(id)
                || "energy_conversion".equals(id) || "skimmer_drone".equals(id) || "phaseteleporter".equals(id);
    }

    private void applyReplicaSystem(ShipAPI ship, WorldSnapshot.ShipState state) {
        ShipSystemAPI system = ship.getSystem();
        int index = state.systemState & 255;
        if (index >= SYSTEM_STATES.length) return;
        ShipSystemAPI.SystemState phase = SYSTEM_STATES[index];
        boolean active = phase == ShipSystemAPI.SystemState.IN || phase == ShipSystemAPI.SystemState.ACTIVE
                || phase == ShipSystemAPI.SystemState.OUT;
        ShipSystemAPI.SystemState previous = replicaSystems.get(ship);
        boolean ignition = active && (previous == ShipSystemAPI.SystemState.IDLE || previous == ShipSystemAPI.SystemState.COOLDOWN)
                && phase != ShipSystemAPI.SystemState.OUT;
        if (isTeleportSystem(system)) {
            replicaSystems.put(ship, phase);
            if (ignition) {
                if (system.getSpecAPI() != null) {
                    String sound = system.getSpecAPI().getUseSound();
                    if (sound != null && !sound.isEmpty()) playHitSound(sound, ship.getLocation(), ship.getVelocity());
                }
                ship.setJitter(ship, new Color(100, 165, 255, 155), 0.8f, 6, 12f);
            } else if (active) {
                ship.setJitter(ship, new Color(100, 165, 255, 120), Math.max(0.2f, state.systemEffectLevel), 4, 8f);
            }
            if (phase == ShipSystemAPI.SystemState.COOLDOWN) system.setCooldownRemaining(state.systemCooldown);
            if (system.getMaxAmmo() > 0) system.setAmmo(state.systemAmmo);
            return;
        }
        boolean targeted = TargetedSystems.supported(system);
        if (targeted && active) {
            ShipAPI target = shipsById.get(state.systemTargetId);
            if (target == null && phase != ShipSystemAPI.SystemState.OUT) return;
            if (target != null) TargetedSystems.bindReplica(engine, ship, target, ignition);
            if (ignition && system.getSpecAPI() != null) {
                String sound = system.getSpecAPI().getUseSound();
                if (sound != null && !sound.isEmpty()) playHitSound(sound, ship.getLocation(), ship.getVelocity());
            }
        } else if (targeted && previous != phase) {
            TargetedSystems.clearReplica(engine, ship);
        }
        replicaSystems.put(ship, phase);
        if (ignition && !targeted && !system.isActive()) {
            if (system.isCoolingDown()) system.forceState(ShipSystemAPI.SystemState.IDLE, 0f);
            if (system.getMaxAmmo() > 0 && system.getAmmo() <= 0) system.setAmmo(1);
            ship.useSystem();
            return;
        }
        float progress = phase == ShipSystemAPI.SystemState.OUT ? 1f - state.systemEffectLevel
                : phase == ShipSystemAPI.SystemState.ACTIVE ? state.systemActiveProgress : state.systemEffectLevel;
        if (system.getState() != phase || (phase == ShipSystemAPI.SystemState.ACTIVE && previous != phase)
                || ((phase == ShipSystemAPI.SystemState.IN || phase == ShipSystemAPI.SystemState.OUT)
                && Math.abs(system.getEffectLevel() - state.systemEffectLevel) > 0.05f)) {
            system.forceState(phase, progress);
        }
        if (phase == ShipSystemAPI.SystemState.COOLDOWN) system.setCooldownRemaining(state.systemCooldown);
        if (system.getMaxAmmo() > 0) system.setAmmo(state.systemAmmo);
    }

    private static final class VisualEdges {
        int last = -1;
        final ArrayDeque<Integer> pending = new ArrayDeque<>();
        void add(int value) {
            if (last != value) pending.addLast(value);
            last = value;
        }
    }
    private final Map<ShieldAPI, VisualEdges> shieldEdges = new HashMap<>();
    private final Map<com.fs.starfarer.api.AnimationAPI, Integer> weaponFrames = new HashMap<>();
    private final Map<Integer, ShipPoseSample> previousDisplayedPose = new HashMap<>();

    private void presentVisualEdges() {
        for (Map.Entry<ShieldAPI, VisualEdges> entry : shieldEdges.entrySet()) {
            VisualEdges edges = entry.getValue();
            int state = edges.pending.isEmpty() ? edges.last : edges.pending.removeFirst();
            ShieldAPI shield = entry.getKey();
            if (state == 1 && shield.isOff()) shield.toggleOn();
            if (state == 0 && shield.isOn()) shield.toggleOff();
        }
        for (Map.Entry<com.fs.starfarer.api.AnimationAPI, Integer> entry : weaponFrames.entrySet()) {
            entry.getKey().setFrame(entry.getValue());
        }
    }

    private void forgetVisuals(ShipAPI ship) {
        replicaSystems.remove(ship);
        intercepts.forget(ship);
        shieldEdges.remove(ship.getShield());
        for (WeaponAPI weapon : ship.getAllWeapons()) {
            weaponFrames.remove(weapon.getAnimation());
            beamPlayback.remove(weapon);
        }
    }

    private void presentJump(WorldSnapshot.ShipState state, ShipAPI ship, long sampleNs) {
        ShipPoseSample prev = previousDisplayedPose.computeIfAbsent(state.shipId, ignored -> new ShipPoseSample());
        float seconds = (sampleNs - prev.timeNs) * 1e-9f;
        float dx = state.x - prev.x, dy = state.y - prev.y;
        double limit = 220f + seconds * Math.max(Math.hypot(prev.vx, prev.vy), Math.hypot(state.vx, state.vy));
        if (prev.timeNs != 0 && dx * dx + dy * dy > limit * limit) {
            ship.addAfterimage(new Color(100, 165, 255, 165), prev.x - ship.getLocation().x, prev.y - ship.getLocation().y,
                    0f, 0f, 4f, 0.05f, 0.15f, 0.35f, true, false, false);
            ship.setCopyLocation(new Vector2f(prev.x, prev.y), 0.65f, prev.facing);
        }
        prev.timeNs = sampleNs;
        prev.x = state.x; prev.y = state.y; prev.vx = state.vx; prev.vy = state.vy; prev.facing = state.facing;
    }

    private static final class BeamPlayback {
        boolean sampled;
        boolean visible;
        int edges;

        void accept(boolean firing) {
            if (sampled != firing) {
                sampled = firing;
                edges++;
            }
        }

        boolean advance() {
            if (edges > 0) {
                edges--;
                visible = !visible;
            }
            return visible;
        }
    }

    private final Map<WeaponAPI, BeamPlayback> beamPlayback = new HashMap<>();

    private void captureBeamTransitions(ShipAPI ship, WorldSnapshot.ShipState state) {
        List<WeaponAPI> weapons = ship.getAllWeapons();
        for (int i = 0; i < Math.min(state.weapons.size(), weapons.size()); i++) {
            byte flags = state.weapons.get(i).flags;
            if ((flags & WorldSnapshot.WPN_IS_BEAM) == 0) continue;
            WeaponAPI weapon = weapons.get(i);
            BeamPlayback beam = beamPlayback.get(weapon);
            if (beam == null) {
                beam = new BeamPlayback();
                beamPlayback.put(weapon, beam);
            }
            beam.accept((flags & (WorldSnapshot.WPN_FIRING | WorldSnapshot.WPN_DISABLED)) == WorldSnapshot.WPN_FIRING);
        }
    }

    private void advanceCombatTimeline(long renderNs) {
        for (DamagingProjectileAPI shot : retireAfterDisplay) if (engine.isEntityInPlay(shot)) engine.removeEntity(shot);
        retireAfterDisplay.clear();
        while (true) {
            MpClientNetwork.CombatEvents events = eventTimeline.peekFirst();
            WorldSnapshot poses = poseTimeline.peekFirst();
            boolean showPose = poses != null && poses.sampleTimeNs <= renderNs && (events == null || poses.tick <= events.tick);
            boolean showEvents = events != null && events.sampleTimeNs <= renderNs && (poses == null || events.tick <= poses.tick);
            if (!showPose && !showEvents) return;
            if (showPose && (!poses.animationOnly || poses.fighterRosterChanged)) reconcileFighters(poses);
            if (showEvents) {
                eventTimeline.removeFirst();
                if (showPose && !events.explosions.isEmpty() && !poses.missiles.isEmpty()) {
                    WorldSnapshot births = new WorldSnapshot();
                    births.missilesComplete = false;
                    Set<Integer> ending = new HashSet<>();
                    for (WorldSnapshot.ExplosionEvent ex : events.explosions) if (ex.missileId > 0) ending.add(ex.missileId);
                    for (WorldSnapshot.MissileState m : poses.missiles)
                        if ((m.flags & WorldSnapshot.MISSILE_LAUNCHED) != 0 && ending.contains(m.missileId)) births.missiles.add(m);
                    if (!births.missiles.isEmpty()) applyMissileFrame(births);
                }
                applyExplosionEvents(events.explosions);
                applyProjSpawns(events.projectiles, events.sampleTimeNs);
                for (int id : events.endedProjectiles) {
                    seenProjIds.remove(id);
                    ShotReplica shot = projectilesById.remove(id);
                    if (shot != null && engine.isEntityInPlay(shot.body)) {
                        if (shot.createdFrame == frameCount) retireAfterDisplay.add(shot.body);
                        else engine.removeEntity(shot.body);
                    }
                }
                applyArmorDeltas(events.armor);
                applyDamageEvents(events.damage);
                presentedCombatEvents += WorldSnapshot.combatEventCount(events.projectiles, events.damage, events.explosions, events.endedProjectiles);
            }
            if (showPose) {
                poseTimeline.removeFirst();
                if (!poses.animationOnly) presentedFull = poses;
                for (WorldSnapshot.ShipState state : poses.ships) {
                    ShipAPI ship = shipsById.get(state.shipId);
                    if (ship == null || killedShipIds.contains(state.shipId) || retreatedShipIds.contains(state.shipId)) continue;
                    intercepts.accept(ship, state);
                    if (state.shipId == myControlledShipId && localMotionLocked) captureBeamTransitions(ship, state);
                    if ((state.flags & WorldSnapshot.SHIP_ALIVE) == 0 || (state.flags & WorldSnapshot.SHIP_HULK) != 0 || state.hp < 1f) {
                        if (state.retreated) {
                            forgetVisuals(ship);
                            retreatedShipIds.add(state.shipId);
                            shipInterpById.remove(state.shipId);
                            if (engine.isEntityInPlay(ship)) engine.removeEntity(ship);
                        } else {
                            ship.getLocation().set(state.x, state.y);
                            ship.getVelocity().set(state.vx, state.vy);
                            ship.setFacing(state.facing);
                            ship.setAngularVelocity(state.angVel);
                            killClientReplicaShip(state.shipId, ship, !poses.initialState);
                        }
                    } else if (state.shipId != myControlledShipId) {
                        updateShipLabelAndOwnership(ship, state);
                        captureBeamTransitions(ship, state);
                        applyShipCombatState(ship, state, false, poses.lastProcessedInputSeq);
                        presentJump(state, ship, poses.sampleTimeNs);
                    }
                }
                for (WorldSnapshot.ProjectilePose pose : poses.projectilePoses) {
                    ShotReplica shot = projectilesById.get(pose.projId);
                    if (shot != null) updateProjectilePose(shot, pose, poses.sampleTimeNs);
                }
                if (poses.missilesComplete || !poses.missiles.isEmpty()) {
                    applyMissileFrame(poses);
                    presentedCombatEvents += poses.missileLaunchCount();
                }
            }
        }
    }

    private void applyMissileFrame(WorldSnapshot snap) {
        Set<Integer> aliveMissileIds = new HashSet<Integer>();
        for (int i = 0; i < snap.missiles.size(); i++) {
            WorldSnapshot.MissileState ms = snap.missiles.get(i);
            aliveMissileIds.add(ms.missileId);
            if (deadMissileIds.contains(ms.missileId)) continue;

            MissileAPI m = missilesById.get(ms.missileId);
            boolean replacing = m != null;
            if (m != null && (m.isExpired() || !engine.isEntityInPlay(m))) {
                if (engine.isEntityInPlay(m)) engine.removeEntity(m);
                missilesById.remove(ms.missileId);
                replicaMissileAiById.remove(ms.missileId);
                m = null;
            }

            if (m == null) {
                ShipAPI src = shipsById.get(ms.sourceShipId);
                List<WeaponAPI> weapons = src == null ? java.util.Collections.<WeaponAPI>emptyList() : src.getAllWeapons();
                int index = ms.weaponIndex & 0xff;
                WeaponAPI weapon = index != 255 && index < weapons.size() ? weapons.get(index) : null;
                boolean child = (ms.flags & WorldSnapshot.MISSILE_SUBMUNITION) != 0;
                if (weapon != null && !ms.weaponSpecId.isEmpty() && !ms.weaponSpecId.equals(weapon.getId())) weapon = null;
                String weaponId = projectileFactoryWeapon(ms.weaponSpecId, weapon, ms.projectileSpecId);
                if (weaponId.isEmpty() || (child && ms.projectileSpecId.isEmpty())) continue;
                Vector2f point = new Vector2f(ms.x, ms.y);
                CombatEntityAPI entity = engine.spawnProjectile(src, weapon, weaponId,
                        ms.projectileSpecId.isEmpty() ? null : ms.projectileSpecId, point, ms.facing, new Vector2f());
                if (!(entity instanceof MissileAPI)) {
                    if (entity != null) engine.removeEntity(entity);
                    continue;
                }
                m = (MissileAPI) entity;
                m.setOwner(ms.teamId);
                m.setCollisionClass(CollisionClass.NONE);
                m.setCustomData(REPLAYED_ORDNANCE, Boolean.TRUE);
                m.getVelocity().set(ms.vx, ms.vy);
                if (!earlyLauncherEffects.remove(ms.missileId) && !replacing && !child && weapon != null
                        && (ms.flags & WorldSnapshot.MISSILE_LAUNCHED) != 0) {
                    Vector2f muzzle = ms.muzzle >= 0 ? weapon.getFirePoint(ms.muzzle) : point;
                    if (muzzle == null) muzzle = point;
                    engine.spawnMuzzleFlashOrSmoke(src, muzzle, weapon.getSpec(), ms.facing);
                    playWeaponFireSound(weapon, muzzle, src.getVelocity());
                }
                missilesById.put(ms.missileId, m);
                missilesCreatedThisFrame.add(ms.missileId);
            }

            m.setFlightTime(ms.flightTime);
            if ((ms.flags & WorldSnapshot.MISSILE_FIZZLING) != 0) {
                if (!m.isFizzling()) m.flameOut();
                m.setTimeSinceFizzling(ms.fizzleTime);
                m.setSpriteAlphaOverride(ms.alpha);
            }
            boolean flamed = (ms.flags & WorldSnapshot.MISSILE_FLAMED_OUT) != 0;
            ShipEngineControllerAPI controller = m.getEngineController();
            if (flamed && controller != null && !controller.isFlamedOut() && !controller.isFlamingOut()) controller.forceFlameout();
            ReplicaMissileAI replica = replicaMissileAiById.get(ms.missileId);
            boolean guided = (ms.flags & WorldSnapshot.MISSILE_GUIDED) != 0;
            if (replica == null || guided != (replica instanceof ReplicaMissileAI.Guided)) {
                replica = guided ? new ReplicaMissileAI.Guided(m) : new ReplicaMissileAI(m);
                replicaMissileAiById.put(ms.missileId, replica);
            }
            if (m.getUnwrappedMissileAI() != replica) m.setMissileAI(replica);
            replica.setFlightFlags(ms.flags);
        }
        for (WorldSnapshot.MissileState ms : snap.missiles) {
            ReplicaMissileAI replica = replicaMissileAiById.get(ms.missileId);
            if (replica instanceof ReplicaMissileAI.Guided guided) {
                CombatEntityAPI target = ms.guidanceTarget < 0 ? missilesById.get(-ms.guidanceTarget) : shipsById.get(ms.guidanceTarget);
                guided.setTarget(target);
            }
        }

        if (!snap.missilesComplete) return;
        Iterator<Map.Entry<Integer, MissileAPI>> mit = missilesById.entrySet().iterator();
        while (mit.hasNext()) {
            Map.Entry<Integer, MissileAPI> e = mit.next();
            if (!aliveMissileIds.contains(e.getKey())) {
                deadMissileIds.add(e.getKey());
                MissileAPI m = e.getValue();
                removeMissileBody(e.getKey(), m);
                missileInterpById.remove(e.getKey());
                replicaMissileAiById.remove(e.getKey());
                mit.remove();
            }
        }
        Iterator<Map.Entry<Integer, MissileInterpBuffer>> buffers = missileInterpById.entrySet().iterator();
        while (buffers.hasNext()) {
            Map.Entry<Integer, MissileInterpBuffer> entry = buffers.next();
            List<MissilePoseSample> samples = entry.getValue().samples;
            if (!aliveMissileIds.contains(entry.getKey()) && !samples.isEmpty() && samples.get(samples.size() - 1).tick <= snap.tick) buffers.remove();
        }
        if (deadMissileIds.size() > 4000) {
            deadMissileIds.clear();
        }
    }

    private void blockLocalThrusters(ShipAPI ship) {
        ship.blockCommandForOneFrame(ShipCommand.ACCELERATE);
        ship.blockCommandForOneFrame(ShipCommand.ACCELERATE_BACKWARDS);
        ship.blockCommandForOneFrame(ShipCommand.DECELERATE);
        ship.blockCommandForOneFrame(ShipCommand.TURN_LEFT);
        ship.blockCommandForOneFrame(ShipCommand.TURN_RIGHT);
        ship.blockCommandForOneFrame(ShipCommand.STRAFE_LEFT);
        ship.blockCommandForOneFrame(ShipCommand.STRAFE_RIGHT);
    }

    private void enforceLocalOverloadLockout(ShipAPI ship) {
        if (ship == null) return;
        ship.setControlsLocked(true);
        ship.setHoldFireOneFrame(true);
        blockLocalThrusters(ship);
        ship.blockCommandForOneFrame(ShipCommand.FIRE);
        ship.blockCommandForOneFrame(ShipCommand.USE_SYSTEM);
        ship.blockCommandForOneFrame(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK);
        ship.blockCommandForOneFrame(ShipCommand.VENT_FLUX);
    }

    private void suppressLocalMissileWeaponFire(ShipAPI ship) {
        if (ship == null) return;
        List<WeaponAPI> wpns = ship.getAllWeapons();
        for (int i = 0; i < wpns.size(); i++) {
            WeaponAPI w = wpns.get(i);
            if (w != null && w.getType() == WeaponAPI.WeaponType.MISSILE) {
                w.setForceNoFireOneFrame(true);
            }
        }
    }

    private void cleanupUntrackedOrdnance() {
        List<CombatEntityAPI> untracked = null;
        for (DamagingProjectileAPI p : engine.getProjectiles()) {
            if (p == null || p instanceof MissileAPI || p.isExpired() || !p.isFromMissile()) continue;
            if (!Boolean.TRUE.equals(p.getCustomData().get(REPLAYED_ORDNANCE))) {
                if (untracked == null) untracked = new ArrayList<>();
                untracked.add(p);
            }
        }
        for (MissileAPI m : engine.getMissiles()) {
            if (m == null || m.isExpired() || Boolean.TRUE.equals(m.getCustomData().get(REPLAYED_ORDNANCE))) continue;
            if (untracked == null) untracked = new ArrayList<>();
            untracked.add(m);
        }
        if (untracked != null) {
            for (CombatEntityAPI entity : untracked) engine.removeEntity(entity);
        }
    }

    private void killClientReplicaShip(int shipId, ShipAPI ship, boolean playEffects) {
        forgetVisuals(ship);
        killedShipIds.add(shipId);
        shipInterpById.remove(shipId);
        RemoteShipReplicaAI rAi = replicaAiByShipId.get(shipId);
        if (rAi != null) {
            rAi.setEngineMask((short) 0);
        }

        ShieldAPI sh = ship.getShield();
        if (sh != null) {
            if (sh.isOn()) sh.toggleOff();
            if (sh.getActiveArc() > 0f) sh.setActiveArc(0f);
        }
        ShipSystemAPI sys = ship.getSystem();
        if (sys != null && sys.isActive()) {
            sys.deactivate();
        }
        FluxTrackerAPI flux = ship.getFluxTracker();
        if (flux != null) {
            if (flux.isVenting()) flux.stopVenting();
            if (flux.isOverloaded()) flux.stopOverload();
        }

        ClientDamageBlocker blocker = blockerByShipId.get(shipId);
        if (blocker != null) blocker.setAllowDamage(true);

        Vector2f loc = new Vector2f(ship.getLocation().x, ship.getLocation().y);
        Vector2f vel = new Vector2f(ship.getVelocity().x, ship.getVelocity().y);
        float expRad = Math.max(ship.getCollisionRadius() * 2.4f, ship.getShipExplosionRadius());

        if (ship.isAlive() && !ship.isHulk()) {
            ship.setHitpoints(0f);
            ship.makeLookDisabled();
            ship.setHulk(true);
            ship.setOwner(100);
            ship.setShipAI(null);
        }

        if (!playEffects) {
            enforceDeadShipState(ship);
            return;
        }
        engine.spawnExplosion(loc, vel, new Color(255, 145, 50, 255), expRad, 1.6f);
        engine.spawnExplosion(loc, vel, Color.WHITE, expRad * 0.55f, 0.55f);
        engine.addHitParticle(loc, vel, expRad * 1.4f, 1.0f, 0.35f, new Color(255, 210, 130, 255));
        engine.addSmokeParticle(loc, vel, expRad * 0.9f, 0.75f, 1.8f, new Color(65, 60, 55, 185));
        engine.playShipExplosionSound(ship);

        try {
            ship.splitShip();
        } catch (Throwable ignored) {}

        enforceDeadShipState(ship);
    }

    private void enforceDeadShipState(ShipAPI ship) {
        if (ship == null) return;
        if (ship.getHitpoints() > 0f) ship.setHitpoints(0f);
        if (!ship.isHulk()) {
            ship.makeLookDisabled();
            ship.setHulk(true);
        }
        if (ship.getOwner() != 100) ship.setOwner(100);
        if (ship.getShipAI() != null) ship.setShipAI(null);
        ship.setDefenseDisabled(true);
        ship.setDoNotRenderShield(true);
        ShieldAPI sh = ship.getShield();
        if (sh != null) {
            if (sh.isOn()) sh.toggleOff();
            if (sh.getActiveArc() > 0f) sh.setActiveArc(0f);
        }
        ShipSystemAPI sys = ship.getSystem();
        if (sys != null && sys.isActive()) {
            sys.deactivate();
        }
        FluxTrackerAPI flux = ship.getFluxTracker();
        if (flux != null) {
            if (flux.isVenting()) flux.stopVenting();
            if (flux.isOverloaded()) flux.stopOverload();
        }
    }

    private void smoothLocalFlagshipFlux(WorldSnapshot latestSnap, float dt) {
        if (isLocalFlagshipAutopilot()) return;
        ShipAPI myShip = shipsById.get(myControlledShipId);
        if (myShip == null || !myShip.isAlive() || myShip.isHulk()
                || myShip.getHitpoints() <= 0f || killedShipIds.contains(myControlledShipId)) return;
        FluxTrackerAPI flux = myShip.getFluxTracker();
        if (flux == null || localMotionLocked || flux.isOverloadedOrVenting()) return;

        for (int i = 0; i < latestSnap.ships.size(); i++) {
            WorldSnapshot.ShipState st = latestSnap.ships.get(i);
            if (st.shipId != myControlledShipId) continue;
            float diffCurr = st.currFlux - flux.getCurrFlux();
            float diffHard = st.hardFlux - flux.getHardFlux();
            float blend = Math.min(1f, dt * 10f);
            if (Math.abs(diffCurr) > 180f) {
                flux.setCurrFlux(st.currFlux);
            } else if (Math.abs(diffCurr) > 4f) {
                flux.setCurrFlux(flux.getCurrFlux() + diffCurr * blend);
            }
            if (Math.abs(diffHard) > 180f) {
                flux.setHardFlux(st.hardFlux);
            } else if (Math.abs(diffHard) > 4f) {
                flux.setHardFlux(flux.getHardFlux() + diffHard * blend);
            }
            break;
        }
    }

    private void interpolateRemoteEntities(long renderNs) {

        for (Map.Entry<Integer, ShipInterpBuffer> entry : shipInterpById.entrySet()) {
            int shipId = entry.getKey().intValue();
            ShipAPI ship = shipsById.get(shipId);
            if (ship == null || !ship.isAlive() || ship.isHulk()
                    || ship.getHitpoints() <= 0f || killedShipIds.contains(shipId)) continue;
            List<ShipPoseSample> list = entry.getValue().samples;
            if (list.isEmpty() || renderNs < list.get(0).timeNs) continue;

            ShipPoseSample poseA = list.get(0);
            ShipPoseSample poseB = poseA;
            float alpha = 0f;

            int n = list.size();
            if (n == 1 || renderNs <= poseA.timeNs) {
                poseB = poseA;
                alpha = 0f;
            } else {
                ShipPoseSample latest = list.get(n - 1);
                if (renderNs >= latest.timeNs) {
                    poseA = latest;
                    poseB = latest;
                    alpha = 1f;
                } else {
                    for (int i = 0; i < n - 1; i++) {
                        ShipPoseSample s0 = list.get(i);
                        ShipPoseSample s1 = list.get(i + 1);
                        if (renderNs >= s0.timeNs && renderNs <= s1.timeNs) {
                            poseA = s0;
                            poseB = s1;
                            long span = Math.max(1L, s1.timeNs - s0.timeNs);
                            alpha = (float) (renderNs - s0.timeNs) / (float) span;
                            break;
                        }
                    }
                }
            }

            float outX;
            float outY;
            float outVx;
            float outVy;
            float outFacing;
            float outAngVel;
            float outShieldFacing;
            float outShieldArc;

            if (poseA == poseB) {
                float extraSec = 0f;
                if (renderNs > poseB.timeNs) {
                    extraSec = Math.min(MAX_EXTRAPOLATE_SEC, (renderNs - poseB.timeNs) * 1e-9f);
                }
                outX = poseB.x + poseB.vx * extraSec;
                outY = poseB.y + poseB.vy * extraSec;
                outVx = poseB.vx;
                outVy = poseB.vy;
                outFacing = (poseB.facing + poseB.angVel * extraSec + 360f) % 360f;
                outAngVel = poseB.angVel;
                outShieldFacing = poseB.shieldFacing;
                outShieldArc = poseB.shieldArc;
            } else {
                float dx = poseB.x - poseA.x;
                float dy = poseB.y - poseA.y;
                float sampleSeconds = (poseB.timeNs - poseA.timeNs) * 1e-9f;
                float speedSquared = Math.max(poseA.vx * poseA.vx + poseA.vy * poseA.vy, poseB.vx * poseB.vx + poseB.vy * poseB.vy);
                float jumpDistance = 220f + sampleSeconds * (float) Math.sqrt(speedSquared);
                if (dx * dx + dy * dy > jumpDistance * jumpDistance) {

                    ShipPoseSample pick = (alpha >= 0.5f) ? poseB : poseA;
                    outX = pick.x;
                    outY = pick.y;
                    outVx = pick.vx;
                    outVy = pick.vy;
                    outFacing = pick.facing;
                    outAngVel = pick.angVel;
                    outShieldFacing = pick.shieldFacing;
                    outShieldArc = pick.shieldArc;
                } else {
                    outX = poseA.x + dx * alpha;
                    outY = poseA.y + dy * alpha;
                    outVx = poseA.vx + (poseB.vx - poseA.vx) * alpha;
                    outVy = poseA.vy + (poseB.vy - poseA.vy) * alpha;
                    float spdSq = outVx * outVx + outVy * outVy;
                    if (spdSq > 580f * 580f) {
                        float s = 580f / (float) Math.sqrt(spdSq);
                        outVx *= s;
                        outVy *= s;
                    }
                    outFacing = (poseA.facing + shortestAngleDiff(poseA.facing, poseB.facing) * alpha + 360f) % 360f;
                    outAngVel = poseA.angVel + (poseB.angVel - poseA.angVel) * alpha;
                    outShieldFacing = (poseA.shieldFacing + shortestAngleDiff(poseA.shieldFacing, poseB.shieldFacing) * alpha + 360f) % 360f;
                    outShieldArc = poseA.shieldArc + (poseB.shieldArc - poseA.shieldArc) * alpha;
                }
            }

            if (ship.getParentStation() == null) {
                ship.getLocation().set(outX, outY);
                ship.getVelocity().set(outVx, outVy);
                ship.setFacing(outFacing);
                ship.setAngularVelocity(outAngVel);
            }

            ShieldAPI shield = ship.getShield();
            if (shield != null && shield.getType() != ShieldAPI.ShieldType.NONE) {
                shield.forceFacing(outShieldFacing);
                shield.setActiveArc(outShieldArc);
            }

            ShipPoseSample played = alpha >= 1f ? poseB : poseA;
            if (shipId == myControlledShipId) {
                if ((played.flags & WorldSnapshot.SHIP_FLAMED_OUT) == 0) replayThrusterCommands(ship, played.engineMask);
            } else {
                RemoteShipReplicaAI rAi = replicaAiByShipId.get(shipId);
                if (rAi != null) rAi.setEngineMask(played.engineMask);
            }

            if (shipId == myControlledShipId && !isLocalFlagshipAutopilot() && !localShipOverloaded) continue;
            List<WeaponAPI> weapons = ship.getAllWeapons();
            int wCount = Math.min(weapons.size(), Math.min(played.weaponFlags.length, poseB.weaponAngles.length));
            for (int w = 0; w < wCount; w++) {
                WeaponAPI wpn = weapons.get(w);
                float angA = (w < poseA.weaponAngles.length) ? poseA.weaponAngles[w] : poseB.weaponAngles[w];
                float angB = poseB.weaponAngles[w];
                float wAng = (angA + shortestAngleDiff(angA, angB) * alpha + 360f) % 360f;
                byte wf = played.weaponFlags[w];
                wpn.setSuspendAutomaticTurning(true);
                wpn.setCurrAngle(wAng);
                boolean isFiring = (wf & WorldSnapshot.WPN_FIRING) != 0;
                boolean isBeam = (wf & WorldSnapshot.WPN_IS_BEAM) != 0;
                if (isBeam) {
                    BeamPlayback beam = beamPlayback.get(wpn);
                    if (beam != null) isFiring = beam.advance();
                    if (isFiring && !wpn.isDisabled() && (wf & WorldSnapshot.WPN_DISABLED) == 0) {
                        wpn.setForceFireOneFrame(true);
                        playBeamSoundLoop(wpn, ship.getVelocity());
                    } else {
                        wpn.setForceNoFireOneFrame(true);
                    }
                } else {
                    wpn.setForceNoFireOneFrame(true);
                }
            }
        }

        for (Map.Entry<Integer, MissileInterpBuffer> entry : missileInterpById.entrySet()) {
            MissileAPI m = missilesById.get(entry.getKey());
            if (m == null || m.isExpired() || !engine.isEntityInPlay(m)) continue;
            List<MissilePoseSample> list = entry.getValue().samples;
            if (list.isEmpty()) continue;

            int n = list.size();
            MissilePoseSample pA = list.get(0);
            MissilePoseSample pB = pA;
            float alpha = 0f;

            if (n > 1 && renderNs > pA.timeNs) {
                MissilePoseSample latest = list.get(n - 1);
                if (renderNs >= latest.timeNs) {
                    pA = latest;
                    pB = latest;
                } else {
                    for (int i = 0; i < n - 1; i++) {
                        MissilePoseSample s0 = list.get(i);
                        MissilePoseSample s1 = list.get(i + 1);
                        if (renderNs >= s0.timeNs && renderNs <= s1.timeNs) {
                            pA = s0;
                            pB = s1;
                            alpha = (float) (renderNs - s0.timeNs) / (float) Math.max(1L, s1.timeNs - s0.timeNs);
                            break;
                        }
                    }
                }
            }

            float mx;
            float my;
            float mvx;
            float mvy;
            float mFacing;

            float angularVelocity;
            if (pA == pB) {
                float extra = Math.min(MAX_MISSILE_EXTRAPOLATE_SEC, Math.max(0f, (renderNs - pA.timeNs) * 1e-9f));
                angularVelocity = pA.angularVelocity;
                float turn = 0f;
                if (n >= 2 && extra > 0f && (pA.flags & WorldSnapshot.MISSILE_GUIDED) != 0) {
                    MissilePoseSample previous = list.get(n - 2);
                    float span = (pA.timeNs - previous.timeNs) * 1e-9f;
                    if (span > 0.001f && span < 0.25f && Math.min(
                            previous.vx * previous.vx + previous.vy * previous.vy,
                            pA.vx * pA.vx + pA.vy * pA.vy) > 1f) {
                        double cross = previous.vx * pA.vy - previous.vy * pA.vx;
                        double dot = previous.vx * pA.vx + previous.vy * pA.vy;
                        turn = (float) Math.atan2(cross, dot) * Math.min(extra, 0.10f) / span;
                        turn = Math.max(-0.65f, Math.min(0.65f, turn));
                    }
                }
                float cos = (float) Math.cos(turn), sin = (float) Math.sin(turn);
                mvx = pA.vx * cos - pA.vy * sin;
                mvy = pA.vx * sin + pA.vy * cos;
                mx = pA.x + (pA.vx + mvx) * 0.5f * extra;
                my = pA.y + (pA.vy + mvy) * 0.5f * extra;
                mFacing = (pA.facing + angularVelocity * extra + 360f) % 360f;
            } else {
                float dx = pB.x - pA.x, dy = pB.y - pA.y;
                mx = pA.x + dx * alpha;
                my = pA.y + dy * alpha;
                float span = (pB.timeNs - pA.timeNs) * 1e-9f;
                if (span > 0f && span <= 0.12f && dx * pA.vx + dy * pA.vy >= 0f && dx * pB.vx + dy * pB.vy >= 0f) {
                    float a = alpha * (1f - alpha) * (1f - alpha);
                    float b = -alpha * alpha * (1f - alpha);
                    float bendX = a * (pA.vx * span - dx) + b * (pB.vx * span - dx);
                    float bendY = a * (pA.vy * span - dy) + b * (pB.vy * span - dy);
                    float bendSq = bendX * bendX + bendY * bendY;
                    float limitSq = (dx * dx + dy * dy) * 0.0625f;
                    float scale = bendSq > limitSq ? (float) Math.sqrt(limitSq / bendSq) : 1f;
                    mx += bendX * scale;
                    my += bendY * scale;
                }
                mvx = pA.vx + (pB.vx - pA.vx) * alpha;
                mvy = pA.vy + (pB.vy - pA.vy) * alpha;
                mFacing = (pA.facing + shortestAngleDiff(pA.facing, pB.facing) * alpha + 360f) % 360f;
                angularVelocity = pA.angularVelocity + (pB.angularVelocity - pA.angularVelocity) * alpha;
            }

            m.setAngularVelocity(angularVelocity);
            m.getLocation().set(mx, my);
            m.getVelocity().set(mvx, mvy);
            m.setFacing(mFacing);
        }
    }

    private static void preventNativeFullRetreat(CombatFleetManagerAPI fleet) {
        CombatTaskManagerAPI main = fleet.getTaskManager(false);
        CombatTaskManagerAPI allied = fleet.getTaskManager(true);
        if (main != null) main.setPreventFullRetreat(true);
        if (allied != null) allied.setPreventFullRetreat(true);
    }

    private boolean canOrderRetreat() {
        WorldSnapshot latest = network == null ? null : network.getLatestSnapshot();
        return engine != null && engine.getCombatUI() != null && engine.getCombatUI().isShowingCommandUI()
                && !engine.isUIShowingDialog() && network != null && appliedJoin != null
                && network.getJoinAck() == appliedJoin && myTeamId >= 0 && latest != null
                && latest.battleEpoch == activeBattleEpoch && latest.battleState == WorldSnapshot.STATE_FIGHTING;
    }

    private float retreatButtonX() { return (Global.getSettings().getScreenWidth() - RETREAT_WIDTH) * 0.5f; }
    private float retreatButtonY() { return Global.getSettings().getScreenHeight() - RETREAT_HEIGHT - 10f; }

    private boolean handleRetreatButton(InputEventAPI event) {
        if (!event.isLMBDownEvent() && !event.isLMBUpEvent()) return false;
        float x = event.getX() - retreatButtonX(), y = event.getY() - retreatButtonY();
        if (x < 0 || x > RETREAT_WIDTH || y < 0 || y > RETREAT_HEIGHT) return false;
        if (event.isLMBDownEvent() && !surrenderSubmitted) {
            long now = System.nanoTime();
            if (retreatArmedUntilNs != 0 && now - retreatArmedUntilNs < 0) {
                network.sendRoomAction(activeBattleEpoch, RoomState.SURRENDER, null);
                surrenderSubmitted = true;
                retreatArmedUntilNs = 0;
            } else {
                retreatArmedUntilNs = now + 3_000_000_000L;
            }
        }
        event.consume();
        return true;
    }

    private void renderRetreatButton() {
        if (retreatLabel == null) retreatLabel = Global.getSettings().createLabel("", "graphics/fonts/insignia15LTaa.fnt");
        float x = retreatButtonX(), y = retreatButtonY();
        boolean armed = retreatArmedUntilNs != 0 && System.nanoTime() - retreatArmedUntilNs < 0;
        String caption = surrenderSubmitted ? "投降已提交" : armed ? "确认投降，本队判负" : "全军撤退（投降）";
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            ServerConnectOverlay.fillRect(x, y, RETREAT_WIDTH, RETREAT_HEIGHT, .14f, .10f, .10f, .96f);
            ServerConnectOverlay.strokeRect(x, y, RETREAT_WIDTH, RETREAT_HEIGHT, 1f, .86f, .58f, .39f, 1f);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            retreatLabel.setText(caption);
            retreatLabel.setColor(surrenderSubmitted ? Color.LIGHT_GRAY : armed ? Color.ORANGE : Color.WHITE);
            float inset = (RETREAT_WIDTH - retreatLabel.computeTextWidth(caption)) * .5f;
            retreatLabel.getPosition().setSize(RETREAT_WIDTH, 21).setLocation(x + inset, y + 4);
            retreatLabel.render(1f);
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    private void syncTacticalOrders(WorldSnapshot snap, float dt) {
        if (surrenderSubmitted || snap.battleState != WorldSnapshot.STATE_FIGHTING) return;
        CombatFleetManagerAPI ownFm = engine.getFleetManager(FleetSide.PLAYER);
        if (ownFm == null) return;
        CombatTaskManagerAPI tm = ownFm.getTaskManager(false);
        if (tm == null) return;

        if (lastAppliedServerTacticalVersion < 0) {
            if (snap.teamTactical == null) return;
            applyServerTacticalToLocal(tm, snap.teamTactical);
            lastAppliedServerTacticalVersion = snap.teamTactical.version;
            lastLocalOrders = extractLocalTacticalState(tm);
            lastLocalTacticalHash = lastLocalOrders.computeContentHash();
            return;
        }
        boolean confirmed = pendingTacticalAck != 0 && snap.tacticalAck >= pendingTacticalAck;
        if (pendingTacticalAck != 0 && !confirmed) return;
        if (snap.teamTactical != null && (confirmed || snap.teamTactical.version > lastAppliedServerTacticalVersion)) {
            TacticalState local = extractLocalTacticalState(tm);
            TacticalState rebased = TacticalState.merge(confirmed ? submittedOrders : lastLocalOrders, local, snap.teamTactical);
            pendingTacticalAck = 0;
            submittedOrders = null;
            int serverHash = snap.teamTactical.computeContentHash();
            lastAppliedServerTacticalVersion = snap.teamTactical.version;
            if (local.computeContentHash() != rebased.computeContentHash()) applyServerTacticalToLocal(tm, rebased);
            lastLocalOrders = extractLocalTacticalState(tm);
            lastLocalTacticalHash = lastLocalOrders.computeContentHash();
            if (rebased.computeContentHash() != serverHash) submitOrders(lastLocalOrders);
            return;
        }

        tacticalPollAccum += dt;
        if (tacticalPollAccum < 0.12f) return;
        tacticalPollAccum = 0f;

        TacticalState localState = extractLocalTacticalState(tm);
        int localHash = localState.computeContentHash();
        if (localHash != lastLocalTacticalHash) {
            lastLocalTacticalHash = localHash;
            lastLocalOrders = localState;
            submitOrders(localState);
        }
    }

    private void submitOrders(TacticalState state) {
        if (state.wireBytes() > TacticalState.MAX_BYTES) {
            safeAddMessage(Color.ORANGE, "战术指令超过本局容量，请减少独立任务后重试。");
            return;
        }
        state.version = lastAppliedServerTacticalVersion;
        pendingTacticalAck = network.submitTacticalSync(activeBattleEpoch, state);
        submittedOrders = state.copyMirrored(false);
    }

    private TacticalState extractLocalTacticalState(CombatTaskManagerAPI tm) {
        TacticalState st = new TacticalState();
        st.fullAssault = tm.isFullAssault();
        List<CombatFleetManagerAPI.AssignmentInfo> list = tm.getAllAssignments();
        if (list == null) return st;

        for (int i = 0; i < list.size(); i++) {
            CombatFleetManagerAPI.AssignmentInfo info = list.get(i);
            if (info == null || info.getType() == null || info.getTarget() == null) continue;

            TacticalState.AssignmentEntry entry = new TacticalState.AssignmentEntry();
            entry.assignmentTypeOrdinal = (byte) info.getType().ordinal();

            AssignmentTargetAPI tgt = info.getTarget();
            int targetShipId = resolveShipIdFromTarget(tgt);
            if (targetShipId > 0) {
                entry.targetKind = TacticalState.TARGET_SHIP;
                entry.targetShipId = targetShipId;
            } else {
                entry.targetKind = TacticalState.TARGET_WAYPOINT;
                Vector2f loc = tgt.getLocation();
                if (loc != null) {
                    entry.targetX = loc.x;
                    entry.targetY = loc.y;
                }
            }

            List<DeployedFleetMemberAPI> members = info.getAssignedMembers();
            if (members != null) {
                for (int j = 0; j < members.size(); j++) {
                    DeployedFleetMemberAPI dfm = members.get(j);
                    if (dfm == null || dfm.getShip() == null) continue;
                    Integer sid = idsByShip.get(dfm.getShip());
                    if (sid != null) {
                        entry.assignedShipIds.add(sid);
                    }
                }
            }
            st.assignments.add(entry);
        }
        return st;
    }

    private int resolveShipIdFromTarget(AssignmentTargetAPI tgt) {
        if (tgt instanceof DeployedFleetMemberAPI) {
            ShipAPI s = ((DeployedFleetMemberAPI) tgt).getShip();
            if (s != null) {
                Integer sid = idsByShip.get(s);
                if (sid != null) return sid.intValue();
            }
        }
        if (tgt instanceof ShipAPI) {
            Integer sid = idsByShip.get((ShipAPI) tgt);
            if (sid != null) return sid.intValue();
        }
        return -1;
    }

    private void applyServerTacticalToLocal(CombatTaskManagerAPI tm, TacticalState srv) {
        CombatFleetManagerAPI ownFm = engine.getFleetManager(FleetSide.PLAYER);
        CombatFleetManagerAPI enemyFm = engine.getFleetManager(FleetSide.ENEMY);
        tm.clearTasks();
        tm.setFullAssault(srv.fullAssault);

        CombatAssignmentType[] allTypes = CombatAssignmentType.values();
        for (int i = 0; i < srv.assignments.size(); i++) {
            TacticalState.AssignmentEntry entry = srv.assignments.get(i);
            int ord = entry.assignmentTypeOrdinal & 0xFF;
            if (ord < 0 || ord >= allTypes.length) continue;
            CombatAssignmentType type = allTypes[ord];

            AssignmentTargetAPI target = null;
            if (entry.targetKind == TacticalState.TARGET_SHIP) {
                ShipAPI s = shipsById.get(entry.targetShipId);
                if (s != null && s.isAlive() && !s.isHulk()) {
                    target = ownFm.getDeployedFleetMember(s);
                    if (target == null) {
                        target = enemyFm.getDeployedFleetMember(s);
                    }
                }
            } else {
                target = tm.createWaypoint2(new Vector2f(entry.targetX, entry.targetY), false);
            }
            if (target == null) continue;

            CombatFleetManagerAPI.AssignmentInfo created = tm.createAssignment(type, target, false);
            if (created == null) continue;

            for (int j = 0; j < entry.assignedShipIds.size(); j++) {
                ShipAPI s = shipsById.get(entry.assignedShipIds.get(j));
                if (s == null || !s.isAlive() || s.isHulk()) continue;
                DeployedFleetMemberAPI dfm = ownFm.getDeployedFleetMember(s);
                if (dfm != null) {
                    tm.giveAssignment(dfm, created, false);
                }
            }
        }
        tm.reassign();
    }

    private void toggleConnectionPanel() {
        if (connectOverlay.isVisible()) {
            if (connectAttempted && network != null) {
                connectOverlay.hide();
                engine.setPaused(false);
            }
        } else {
            connectOverlay.setCanDisconnect(network != null);
            connectOverlay.show();
            clearInputLatches();
            urgentInputPending = true;
            engine.setPaused(network == null || !network.isConnected());
        }
    }

    private void pollHotkeys() {
        boolean f9 = Keyboard.isKeyDown(Keyboard.KEY_F9);
        boolean f10 = Keyboard.isKeyDown(Keyboard.KEY_F10);

        if (f10 && !f10Held && connectOverlay != null) {
            toggleConnectionPanel();
        }

        if (!inRoom() && (connectOverlay == null || !connectOverlay.isVisible())) {
            ssmp.protocol.RoomState room = network == null ? null : network.getRoom();
            if (f9 && !f9Held && room != null && appliedJoin != null && room.hostId == appliedJoin.playerId) {
                network.sendResetRequest();
                safeAddMessage(Color.YELLOW, "[SS-MP] Requested battle reset...");
            }
        }

        f9Held = f9;
        f10Held = f10;
    }

    private void spawnOrResetClientShips(int newEpoch) {
        activeBattleEpoch = newEpoch;
        presentedCombatEvents = 0;
        submittedOrders = null;
        pendingTacticalAck = 0;
        presentedFull = null;
        retireAfterDisplay.clear();
        lastAppliedServerTacticalVersion = -1;
        surrenderSubmitted = false;
        retreatArmedUntilNs = 0;
        tacticalPollAccum = 0f;
        localShipOverloaded = false;
        needInitialPositionSnap = true;

        List<ShipAPI> existingShips = new ArrayList<ShipAPI>(engine.getShips());
        for (int i = 0; i < existingShips.size(); i++) {
            ShipAPI s = existingShips.get(i);
            if (s != null) engine.removeEntity(s);
        }
        Set<CombatEntityAPI> projectiles = new HashSet<>(engine.getProjectiles());
        projectiles.addAll(engine.getMissiles());
        for (CombatEntityAPI projectile : projectiles) {
            if (projectile != null) engine.removeEntity(projectile);
        }

        fighterIds.clear();
        hasCarrier = false;
        spareFighters.clear();
        shipsById.clear();
        idsByShip.clear();
        shipInterpById.clear();
        missileInterpById.clear();
        replicaAiByShipId.clear();
        blockerByShipId.clear();
        projectilesById.clear();
        missilesById.clear();
        replicaMissileAiById.clear();
        deadMissileIds.clear();
        killedShipIds.clear();
        retreatedShipIds.clear();
        seenProjIds.clear();
        beamPlayback.clear();
        earlyLauncherEffects.clear();
        localShots.clear();
        ammoPredictions.clear();
        previousDisplayedPose.clear();
        replicaSystems.clear();
        intercepts.clear();
        shieldEdges.clear();
        weaponFrames.clear();
        ventingShips.clear();
        poseTimeline.clear();
        eventTimeline.clear();
        receivedControlledState = false;
        localShipFlamedOut = false;
        lastSplitEventId = 0;
        localMotionLocked = false;
        lastAnnouncedState = -1;
        serverAutopilotEnabled = false;
        clearInputLatches();
        prevLocalShieldOn = false;

        CombatFleetManagerAPI fmFriendly = engine.getFleetManager(FleetSide.PLAYER);
        CombatFleetManagerAPI fmEnemy = engine.getFleetManager(FleetSide.ENEMY);
        clearMissionReserves(fmFriendly);
        clearMissionReserves(fmEnemy);
        preventNativeFullRetreat(fmFriendly);
        CombatTaskManagerAPI tm = fmFriendly.getTaskManager(false);
        if (tm != null) {
            tm.clearTasks();
            tm.setFullAssault(false);
            tm.getCommandPointsStat().modifyFlat("ssmp_cp", 99f);
            lastLocalOrders = extractLocalTacticalState(tm);
            lastLocalTacticalHash = lastLocalOrders.computeContentHash();
        }

        boolean mirror = (myTeamId == 1);

        if (roster.campaignMode && roster.campaignBundle != null) {
            com.fs.starfarer.api.characters.PersonAPI cmdA = MemberCodec.rebuildPerson(
                    mirror ? roster.campaignBundle.teamBCommander : roster.campaignBundle.teamACommander);
            com.fs.starfarer.api.characters.PersonAPI cmdB = MemberCodec.rebuildPerson(
                    mirror ? roster.campaignBundle.teamACommander : roster.campaignBundle.teamBCommander);
            if (cmdA != null) fmFriendly.setDefaultCommander(cmdA);
            if (cmdB != null) fmEnemy.setDefaultCommander(cmdB);
            Map<Integer, CampaignBattleBundle.MemberData> byId = new HashMap<>();
            for (CampaignBattleBundle.MemberData md : roster.campaignBundle.members) {
                byId.put(md.shipId, md);
            }
            for (FleetRoster.ShipSpecEntry spec : roster.ships) {
                CampaignBattleBundle.MemberData md = byId.get(spec.shipId);
                if (md == null) continue;
                int localOwner = MirrorMath.mapOwner(spec.teamId, mirror);
                CombatFleetManagerAPI fm = (localOwner == 0) ? fmFriendly : fmEnemy;
                float sx = MirrorMath.mapX(spec.spawnX, mirror);
                float sy = MirrorMath.mapY(spec.spawnY, mirror);
                float sf = MirrorMath.mapAngle(spec.spawnFacing, mirror);
                FleetMemberAPI member = MemberCodec.rebuildMember(md, localOwner == 0 ? cmdA : cmdB);
                member.setOwner(localOwner);
                ShipAPI ship = fm.spawnFleetMember(member, new Vector2f(sx, sy), sf, 0f);
                if (ship == null) continue;
                ship.setName(spec.shipName);
                if (ship.hasLaunchBays()) hasCarrier = true;
                float cr = md.cr > 0.001f ? Math.min(1f, md.cr) : 0.7f;
                ship.setCRAtDeployment(cr);
                ship.setCurrentCR(cr);
                if (md.hullFraction < 0.999f) {
                    ship.setHitpoints(Math.max(1f, ship.getMaxHitpoints() * Math.max(0.01f, Math.min(1f, md.hullFraction))));
                }
                ship.setControlsLocked(false);
                ship.setInvalidTransferCommandTarget(true);
                registerReplica(spec.shipId, ship);
                for (Map.Entry<Integer, ShipAPI> module : ModuleSlots.attachedTo(spec.shipId, ship).entrySet()) {
                    registerReplica(module.getKey(), module.getValue());
                }
            }
        } else {
            for (FleetRoster.ShipSpecEntry spec : roster.ships) {
                int localOwner = MirrorMath.mapOwner(spec.teamId, mirror);
                CombatFleetManagerAPI fm = (localOwner == 0) ? fmFriendly : fmEnemy;
                float sx = MirrorMath.mapX(spec.spawnX, mirror);
                float sy = MirrorMath.mapY(spec.spawnY, mirror);
                float sf = MirrorMath.mapAngle(spec.spawnFacing, mirror);

                ShipAPI ship = fm.spawnShipOrWing(spec.variantId, new Vector2f(sx, sy), sf, 0f);
                if (ship == null) continue;
                ship.setName(spec.shipName);
                if (ship.hasLaunchBays()) hasCarrier = true;
                ship.setCRAtDeployment(0.7f);
                ship.setCurrentCR(0.7f);
                ship.setInvalidTransferCommandTarget(true);

                registerReplica(spec.shipId, ship);
                for (Map.Entry<Integer, ShipAPI> module : ModuleSlots.attachedTo(spec.shipId, ship).entrySet()) {
                    registerReplica(module.getKey(), module.getValue());
                }
            }
        }

        if (myControlledShipId > 0) {
            switchLocalControlledShip(myControlledShipId);
        } else {
            for (FleetRoster.ShipSpecEntry teamShip : roster.ships) {
                if (teamShip.teamId != (myTeamId == 1 ? 1 : 0)) continue;
                ShipAPI view = shipsById.get(teamShip.shipId);
                if (view != null) {
                    view.setControlsLocked(true);
                    engine.setPlayerShipExternal(view);
                    break;
                }
            }
        }
    }

    private void clearMissionReserves(CombatFleetManagerAPI manager) {
        List<FleetMemberAPI> reserves = manager.getReservesCopy();
        if (reserves != null) for (FleetMemberAPI member : reserves) manager.removeFromReserves(member);
    }

    private void switchLocalControlledShip(int newShipId) {
        ShipAPI prev = shipsById.get(myControlledShipId);
        if (prev != null && prev.isAlive() && !prev.isHulk()
                && prev.getHitpoints() > 0f && !killedShipIds.contains(myControlledShipId)) {
            RemoteShipReplicaAI prevAi = replicaAiByShipId.get(myControlledShipId);
            if (prevAi != null) prev.setShipAI(prevAi);
        }

        localMotionLocked = false;
        localShipFlamedOut = false;
        localShipOverloaded = false;
        needInitialPositionSnap = true;
        byte requestedSlot = pendingSwitchSlot;
        clearInputLatches();
        pendingSwitchSlot = requestedSlot;
        urgentInputPending = true;
        receivedControlledState = false;
        localSystemGraceUntilMs = 0L;
        ammoPredictions.clear();
        myControlledShipId = newShipId;
        shipInterpById.remove(newShipId);

        ShipAPI target = shipsById.get(newShipId);
        if (target != null && target.isAlive() && !target.isHulk()
                && target.getHitpoints() > 0f && !killedShipIds.contains(newShipId)) {
            forgetVisuals(target);
            previousDisplayedPose.remove(newShipId);
            engine.setPlayerShipExternal(target);
            target.setControlsLocked(true);
            target.setHoldFireOneFrame(true);
        }
    }

    private void clearManualActions() {
        pendingFirePresses.clear();
        pendingActions.clear();
    }

    private void clearInputLatches() {
        clearManualActions();
        pendingSwitchSlot = -1;
    }

    private void sendLocalInputFrame() {
        ShipAPI playerShip = shipsById.get(myControlledShipId);
        PlayerInputFrame f = new PlayerInputFrame();
        f.seq = ++inputSeq;
        f.battleEpoch = activeBattleEpoch;
        f.requestedShipSlot = pendingSwitchSlot;
        pendingSwitchSlot = -1;

        if (receivedControlledState && appliedJoin != null && network.getJoinAck() == appliedJoin
                && playerShip != null && playerShip.isAlive() && !playerShip.isHulk()
                && playerShip.getHitpoints() > 0f && !killedShipIds.contains(myControlledShipId)) {
            boolean overloadedNow = localShipOverloaded
                    || (playerShip.getFluxTracker() != null && playerShip.getFluxTracker().isOverloaded());

            f.clientShipId = myControlledShipId;
            boolean uiFocus = combatUiHasFocus();
            if (!overloadedNow && canIssueManualInput()) {
                ShipEngineControllerAPI eng = playerShip.getEngineController();
                if (eng != null) {
                    f.set(PlayerInputFrame.CMD_ACCELERATE,           eng.isAccelerating());
                    f.set(PlayerInputFrame.CMD_ACCELERATE_BACKWARDS, eng.isAcceleratingBackwards());
                    f.set(PlayerInputFrame.CMD_DECELERATE,           eng.isDecelerating());
                    f.set(PlayerInputFrame.CMD_TURN_LEFT,            eng.isTurningLeft());
                    f.set(PlayerInputFrame.CMD_TURN_RIGHT,           eng.isTurningRight());
                    f.set(PlayerInputFrame.CMD_STRAFE_LEFT,          eng.isStrafingLeft());
                    f.set(PlayerInputFrame.CMD_STRAFE_RIGHT,         eng.isStrafingRight());
                }

                Vector2f mt = playerShip.getMouseTarget();
                if (mt != null) {
                    f.set(PlayerInputFrame.CMD_HAS_AIM, true);
                    f.mouseX = mt.x;
                    f.mouseY = mt.y;
                }
                while (!pendingFirePresses.isEmpty() && f.firePresses.size() < PlayerInputFrame.MAX_FIRE_PRESSES) {
                    NetProtocol.FirePress press = pendingFirePresses.removeFirst();
                    if (press.shipId == f.clientShipId && press.battleEpoch == f.battleEpoch) f.firePresses.add(press);
                }
                f.set(PlayerInputFrame.CMD_FIRE, !suppressMouseUntilRelease && Mouse.isButtonDown(0));
                if (!pendingActions.isEmpty()) {
                    f.action = pendingActions.removeFirst();
                    f.set(f.action.commands, true);
                }
                f.set(PlayerInputFrame.CMD_HOLD_FIRE, playerShip.isHoldFire());


                ShieldAPI sh = playerShip.getShield();
                boolean shieldOn = (sh != null && sh.isOn()) || playerShip.isPhased();
                f.set(PlayerInputFrame.CMD_SHIELD_DESIRED_ON, shieldOn);
            }


            if (uiFocus) {
                f.set(PlayerInputFrame.CMD_HOLD_FIRE, playerShip.isHoldFire() || (connectOverlay != null && connectOverlay.isVisible()));
                ShieldAPI shield = playerShip.getShield();
                f.set(PlayerInputFrame.CMD_SHIELD_DESIRED_ON, playerShip.isPhased() || (shield != null && shield.isOn()));
            }

            boolean autopilot = isLocalFlagshipAutopilot();
            f.set(PlayerInputFrame.CMD_AUTOPILOT_ON, autopilot);

            if (!needInitialPositionSnap && !autopilot && !overloadedNow && !localMotionLocked && !uiFocus
                    && !playerShip.getFluxTracker().isVenting() && !playerShip.getEngineController().isFlamedOut()) {
                f.set(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS, true);
                f.clientX = playerShip.getLocation().x;
                f.clientY = playerShip.getLocation().y;
                f.clientVx = playerShip.getVelocity().x;
                f.clientVy = playerShip.getVelocity().y;
                f.clientFacing = playerShip.getFacing();
                f.clientAngVel = playerShip.getAngularVelocity();
            }

            List<WeaponGroupAPI> groups = playerShip.getWeaponGroupsCopy();
            WeaponGroupAPI sel = playerShip.getSelectedGroupAPI();
            byte selIdx = 0;
            byte autoMask = 0;
            for (int i = 0; i < groups.size() && i < 8; i++) {
                WeaponGroupAPI g = groups.get(i);
                if (g.getType() == WeaponGroupType.ALTERNATING) f.alternatingMask |= (byte) (1 << i);
                if (g == sel) selIdx = (byte) i;
                if (g.isAutofiring()) autoMask |= (byte) (1 << i);
            }
            f.selectedGroup = selIdx;
            f.autofireMask = autoMask;

            ShipAPI tgt = playerShip.getShipTarget();
            Integer tgtId = (tgt != null) ? idsByShip.get(tgt) : null;
            f.targetShipId = (tgtId != null) ? tgtId.intValue() : -1;
            f.viewTick = network.visibleTick();
        }

        network.sendInput(f);
    }

    private void updateShipLabelAndOwnership(ShipAPI ship, WorldSnapshot.ShipState st) {
        FleetRoster.ShipSpecEntry spec = roster.getByShipId(st.shipId);
        String baseName = (spec != null) ? spec.shipName : ("Ship-" + st.shipId);
        String targetName;
        if (st.pilotType == WorldSnapshot.PILOT_SELF) {
            targetName = "[YOU] " + st.pilotName;
            ship.setInvalidTransferCommandTarget(true);
        } else if (st.pilotType == WorldSnapshot.PILOT_ALLY_PLAYER) {
            targetName = "[ALLY] " + st.pilotName;
            ship.setInvalidTransferCommandTarget(true);
        } else if (st.pilotType == WorldSnapshot.PILOT_ENEMY_PLAYER) {
            targetName = "[ENEMY] " + st.pilotName;
            ship.setInvalidTransferCommandTarget(true);
        } else {
            targetName = "[AI] " + baseName;
            ship.setInvalidTransferCommandTarget(true);
        }
        if (!targetName.equals(ship.getName())) {
            ship.setName(targetName);
        }
    }

    private static String projectileFactoryWeapon(String weaponSpecId, WeaponAPI weapon, String projectileSpecId) {
        if (!weaponSpecId.isEmpty()) return weaponSpecId;
        if (weapon != null && weapon.getId() != null) return weapon.getId();
        return projectileSpecId.isEmpty() ? "" : PROJECTILE_FACTORY_WEAPON;
    }

    private static final class ShotReplica {
        DamagingProjectileAPI body;
        final ShipAPI source;
        final WeaponAPI weapon;
        final String weaponId, projectileSpec;
        final boolean child;
        final boolean linear;
        final boolean nativeRay;
        final boolean predicted;
        final long clockOffset;
        long previousAdvanceNs;
        int createdFrame;
        float x, y, vx, vy, facing;
        long sampleNs;
        boolean fresh;

        ShotReplica(DamagingProjectileAPI body, int createdFrame, ShipAPI source, WeaponAPI weapon, String weaponId,
                    String projectileSpec, boolean child, LocalShot prediction, long birthSampleNs) {
            predicted = prediction != null;
            clockOffset = predicted ? prediction.observed - birthSampleNs : 0L;
            this.source = source;
            this.weapon = weapon;
            this.weaponId = weaponId;
            this.projectileSpec = projectileSpec;
            this.child = child;
            this.createdFrame = createdFrame;
            this.body = body;
            nativeRay = body.getSpawnType() == ProjectileSpawnType.BALLISTIC_AS_BEAM;
            linear = !nativeRay && body.getProjectileSpec() != null
                    && body.getProjectileSpec().getBehaviorSpec() == null;
        }

        void setPose(float x, float y, float vx, float vy, float facing, long timeNs) {
            timeNs += clockOffset;
            float span = (timeNs - sampleNs) * 1e-9f;
            if (!nativeRay && vx == 0f && vy == 0f) {
                if (sampleNs != 0L && span > 0f && span < 0.6f) {
                    vx = (x - this.x) / span;
                    vy = (y - this.y) / span;
                } else if (sampleNs == 0L) {
                    vx = body.getVelocity().x;
                    vy = body.getVelocity().y;
                }
            }
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
            this.facing = facing;
            sampleNs = timeNs;
            fresh = true;
        }

        void advance(long renderNs, long nowNs) {
            if (predicted) renderNs = nowNs;
            float step = previousAdvanceNs == 0 ? 0f : Math.min(0.1f, Math.max(0f, (renderNs - previousAdvanceNs) * 1e-9f));
            previousAdvanceNs = renderNs;
            if (nativeRay || (!linear && !fresh)) return;
            float elapsed = Math.max(0f, (renderNs - sampleNs) * 1e-9f);
            if (elapsed > 0.30f) return;
            float targetX = x + vx * elapsed, targetY = y + vy * elapsed;
            Vector2f location = body.getLocation();
            if (predicted) {
                float blend = 1f - (float) Math.exp(-step / .10f);
                float dx = (targetX - location.x) * blend, dy = (targetY - location.y) * blend;
                float speedSquared = vx * vx + vy * vy;
                if (speedSquared > 0f) {
                    float backward = Math.min(0f, (dx * vx + dy * vy) / speedSquared + .5f * step);
                    dx -= backward * vx;
                    dy -= backward * vy;
                }
                location.translate(dx, dy);
            } else {
                location.set(targetX, targetY);
            }
            body.getVelocity().set(vx, vy);
            if (fresh) body.setFacing(facing);
            fresh = false;
        }
    }

    private void advanceProjectileReplicas(long renderNs) {
        long nowNs = System.nanoTime();
        for (ShotReplica shot : projectilesById.values()) {
            if (!shot.body.isExpired() && !shot.body.wasRemoved()) shot.advance(renderNs, nowNs);
        }
    }

    private void updateProjectilePose(ShotReplica shot, WorldSnapshot.ProjectilePose pose, long sampleNs) {
        if (shot.body.wasRemoved() || shot.body.isExpired() || !engine.isEntityInPlay(shot.body)) {
            if (shot.predicted) return;
            CombatEntityAPI entity = spawnReplicaProjectile(shot.source, shot.weapon, shot.weaponId,
                    shot.projectileSpec, shot.child, new Vector2f(pose.x, pose.y), pose.facing, new Vector2f());
            if (!(entity instanceof DamagingProjectileAPI replacement) || replacement instanceof MissileAPI) {
                if (entity != null) engine.removeEntity(entity);
                return;
            }
            replacement.setCollisionClass(CollisionClass.NONE);
            replacement.setCustomData(REPLAYED_ORDNANCE, Boolean.TRUE);
            shot.body = replacement;
            shot.createdFrame = frameCount;
        }
        shot.setPose(pose.x, pose.y, pose.vx, pose.vy, pose.facing, sampleNs);
    }

    private static final class AmmoSpend {
        final int seq;
        final long observed = System.nanoTime();
        int amount;
        AmmoSpend(int seq, int amount) { this.seq = seq; this.amount = amount; }
    }

    private static final class AmmoPrediction {
        int displayed = -1, lastAuthority = -1;
        final ArrayDeque<AmmoSpend> spent = new ArrayDeque<>();

        void observe(WeaponAPI weapon, int seq) {
            int current = weapon.getAmmo();
            if (displayed > current) spent.addLast(new AmmoSpend(seq, displayed - current));
            displayed = current;
        }

        void apply(WeaponAPI weapon, int authority, int ack) {
            int confirmed = Math.max(0, lastAuthority - authority);
            lastAuthority = authority;
            long now = System.nanoTime();
            while (!spent.isEmpty()) {
                AmmoSpend first = spent.peekFirst();
                int matched = Math.min(first.amount, confirmed);
                first.amount -= matched;
                confirmed -= matched;
                if (first.amount > 0 && (ack - first.seq < 0 || now - first.observed < 350_000_000L)) break;
                spent.removeFirst();
            }
            int pending = 0;
            for (AmmoSpend item : spent) pending += item.amount;
            displayed = Math.max(0, authority - pending);
            weapon.setAmmo(displayed);
        }
    }
    private final Map<WeaponAPI, AmmoPrediction> ammoPredictions = new HashMap<>();

    private void observeLocalAmmo() {
        ShipAPI ship = shipsById.get(myControlledShipId);
        if (ship == null || !canIssueManualInput()) return;
        for (WeaponAPI w : ship.getAllWeapons()) if (w.usesAmmo())
            ammoPredictions.computeIfAbsent(w, ignored -> new AmmoPrediction()).observe(w, inputSeq + 1);
    }

    private static final class LocalShot {
        final String spec;
        final DamagingProjectileAPI body;
        final float angle, originX, originY;
        final long observed;

        LocalShot(DamagingProjectileAPI body, long observed) {
            this.body = body;
            this.angle = body.getFacing();
            Vector2f origin = body.getSpawnLocation() == null ? body.getLocation() : body.getSpawnLocation();
            originX = origin.x;
            originY = origin.y;
            this.spec = body.getProjectileSpecId();
            this.observed = observed;
        }
    }

    private final Map<WeaponAPI, ArrayDeque<LocalShot>> localShots = new HashMap<>();

    private void observeLocalShots() {
        long now = System.nanoTime();
        Iterator<ArrayDeque<LocalShot>> batches = localShots.values().iterator();
        while (batches.hasNext()) {
            ArrayDeque<LocalShot> batch = batches.next();
            while (!batch.isEmpty() && now - batch.peek().observed > 1_000_000_000L) batch.remove();
            if (batch.isEmpty()) batches.remove();
        }
        ShipAPI player = shipsById.get(myControlledShipId);
        if (player == null || isLocalFlagshipAutopilot()) return;
        for (DamagingProjectileAPI shot : engine.getProjectiles()) {
            if (shot == null || shot.getSource() != player || shot instanceof MissileAPI || shot.isFromMissile()
                    || shot.getWeapon() == null || shot.getProjectileSpecId() == null
                    || Boolean.TRUE.equals(shot.getCustomData().get(REPLAYED_ORDNANCE))
                    || Boolean.TRUE.equals(shot.getCustomData().get(OBSERVED_LOCAL_SHOT))) continue;
            shot.setCustomData(OBSERVED_LOCAL_SHOT, Boolean.TRUE);
            ArrayDeque<LocalShot> batch = localShots.get(shot.getWeapon());
            if (batch == null) {
                batch = new ArrayDeque<>();
                localShots.put(shot.getWeapon(), batch);
            }
            batch.addLast(new LocalShot(shot, now));
        }
    }

    private LocalShot consumeLocalShot(WeaponAPI weapon, WorldSnapshot.ProjSpawnEvent ev, long sampleNs) {
        ArrayDeque<LocalShot> batch = localShots.get(weapon);
        if (batch == null || network == null) return null;
        long estimate = network.localTriggerEstimate(sampleNs);
        long tolerance = (90L + Math.min(100, Math.max(0, network.getRttMs()) / 2)) * 1_000_000L;
        LocalShot best = null;
        double cost = Double.POSITIVE_INFINITY;
        for (LocalShot shot : batch) {
            long age = Math.abs(shot.observed - estimate);
            float angle = Math.abs(shortestAngleDiff(shot.angle, ev.angle));
            if (!ev.projectileSpecId.equals(shot.spec) || age > tolerance || angle > 45f) continue;
            double score = age * 1e-6 + angle * 2 + 0.25 * Math.hypot(shot.originX - ev.x, shot.originY - ev.y);
            if (score < cost) { best = shot; cost = score; }
        }
        if (best != null) batch.remove(best);
        return best;
    }

    private CombatEntityAPI spawnReplicaProjectile(ShipAPI src, WeaponAPI weapon, String weaponId,
                                                   String spec, boolean child,
                                                   Vector2f point, float angle, Vector2f shipVelocity) {
        try {
            if (!child && !weaponId.equals(PROJECTILE_FACTORY_WEAPON)) {
                return engine.spawnProjectile(src, weapon, weaponId, point, angle, shipVelocity);
            }
            return engine.spawnProjectile(src, weapon, weaponId, spec, point, angle, shipVelocity);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void applyProjSpawns(List<WorldSnapshot.ProjSpawnEvent> spawns, long sampleNs) {
        for (WorldSnapshot.ProjSpawnEvent ev : spawns) {
            if (!seenProjIds.add(ev.projId) || projectilesById.containsKey(ev.projId)) continue;
            boolean child = !ev.childSpecId.isEmpty();
            ShipAPI src = shipsById.get(ev.sourceShipId);
            List<WeaponAPI> weapons = src == null ? java.util.Collections.<WeaponAPI>emptyList() : src.getAllWeapons();
            int index = ev.weaponIndex & 0xff;
            WeaponAPI weapon = index != 255 && index < weapons.size() ? weapons.get(index) : null;
            if (weapon != null && !ev.weaponSpecId.isEmpty() && !ev.weaponSpecId.equals(weapon.getId())) weapon = null;
            LocalShot predicted = !child && !ev.inFlight ? consumeLocalShot(weapon, ev, sampleNs) : null;
            Vector2f point = new Vector2f(ev.x, ev.y);
            Vector2f shipVelocity = new Vector2f(ev.shipVx, ev.shipVy);
            String spec = child ? ev.childSpecId : ev.projectileSpecId;
            String weaponId = projectileFactoryWeapon(ev.weaponSpecId, weapon, spec);
            if (weaponId.isEmpty() || spec.isEmpty()) continue;
            if (predicted != null && (predicted.body.isExpired() || predicted.body.wasRemoved() || !engine.isEntityInPlay(predicted.body))) continue;
            CombatEntityAPI entity = predicted != null ? predicted.body
                    : spawnReplicaProjectile(src, weapon, weaponId, spec, child, point, ev.angle, shipVelocity);
            if (!(entity instanceof DamagingProjectileAPI shot) || entity instanceof MissileAPI) {
                if (entity != null) engine.removeEntity(entity);
                continue;
            }
            shot.setCustomData(REPLAYED_ORDNANCE, Boolean.TRUE);
            shot.setCollisionClass(CollisionClass.NONE);
            ShotReplica replica = new ShotReplica(shot, frameCount, src, weapon, weaponId, spec, child, predicted, sampleNs);
            replica.setPose(ev.x, ev.y, ev.vx, ev.vy, ev.angle, sampleNs);
            projectilesById.put(ev.projId, replica);
            if (predicted == null && !ev.inFlight && !child && weapon != null && src != null) {
                engine.spawnMuzzleFlashOrSmoke(src, point, weapon.getSpec(), ev.angle);
                playWeaponFireSound(weapon, point, shipVelocity);
            }
        }
    }

    private void applyDamageEvents(List<WorldSnapshot.DamageEvent> events) {
        if (events.isEmpty()) return;
        for (int i = 0; i < events.size(); i++) {
            WorldSnapshot.DamageEvent ev = events.get(i);
            ShipAPI target = shipsById.get(ev.targetShipId);
            ShipAPI source = (ev.sourceShipId > 0) ? shipsById.get(ev.sourceShipId) : null;
            Vector2f hitLoc = new Vector2f(ev.x, ev.y);
            if (target != null && ev.targetShipId == myControlledShipId && !localMotionLocked) {
                double angle = Math.toRadians(target.getFacing());
                float cos = (float) Math.cos(angle), sin = (float) Math.sin(angle);
                hitLoc.set(target.getLocation().x + ev.hullX * cos - ev.hullY * sin,
                        target.getLocation().y + ev.hullX * sin + ev.hullY * cos);
            }
            Vector2f tgtVel = target == null ? new Vector2f() : target.getVelocity();
            float size = Math.min(180f, 28f + (float) Math.sqrt(Math.max(1f, ev.amount)) * 4.8f);

            Color color;
            switch (ev.hitType) {
                case WorldSnapshot.DMG_SHIELD:
                    color = new Color(100, 200, 255, 255);
                    engine.addHitParticle(hitLoc, tgtVel, size * 1.15f, 1.0f, 0.16f, new Color(110, 210, 255, 230));
                    engine.addSmoothParticle(hitLoc, tgtVel, size * 0.75f, 1.0f, 0.22f, Color.WHITE);
                    playHitSound(
                            ev.amount >= 250f ? "hit_shield_heavy_gun"
                                    : (ev.amount >= 80f ? "hit_shield_solid_gun" : "hit_shield_light_gun"),
                            hitLoc, tgtVel);
                    break;
                case WorldSnapshot.DMG_ARMOR:
                    color = new Color(255, 210, 75, 255);
                    engine.addHitParticle(hitLoc, tgtVel, size, 1.0f, 0.18f, new Color(255, 195, 70, 240));
                    engine.addSmokeParticle(hitLoc, tgtVel, size * 0.55f, 0.65f, 0.55f, new Color(90, 80, 70, 140));
                    if (ev.amount >= 140f) {
                        engine.spawnExplosion(hitLoc, tgtVel, new Color(255, 155, 55, 220), size * 0.9f, 0.32f);
                    }
                    playHitSound(ev.amount >= 200f ? "hit_heavy" : "hit_solid", hitLoc, tgtVel);
                    break;
                case WorldSnapshot.DMG_HULL:
                    color = new Color(255, 95, 65, 255);
                    engine.spawnExplosion(hitLoc, tgtVel, new Color(255, 105, 45, 235), size, 0.38f);
                    engine.addHitParticle(hitLoc, tgtVel, size * 0.9f, 1.0f, 0.2f, Color.WHITE);
                    engine.addSmokeParticle(hitLoc, tgtVel, size * 0.65f, 0.7f, 0.7f, new Color(65, 55, 50, 165));
                    playHitSound(ev.amount >= 200f ? "hit_hull_heavy" : "hit_hull_solid", hitLoc, tgtVel);
                    break;
                case WorldSnapshot.DMG_EMP:
                    color = new Color(185, 130, 255, 255);
                    float dx = target == null ? 0f : target.getLocation().x - hitLoc.x;
                    float dy = target == null ? 0f : target.getLocation().y - hitLoc.y;
                    float r = target == null ? size : target.getCollisionRadius() * 0.45f;
                    Vector2f arcEnd = new Vector2f(
                            hitLoc.x + dx * 0.5f + (float) ((Math.random() - 0.5) * r),
                            hitLoc.y + dy * 0.5f + (float) ((Math.random() - 0.5) * r)
                    );
                    engine.spawnEmpArcVisual(hitLoc, target, arcEnd, target, 14f, new Color(155, 105, 255, 255), Color.WHITE);
                    engine.addHitParticle(hitLoc, tgtVel, size * 0.8f, 1.0f, 0.18f, new Color(185, 130, 255, 240));
                    playHitSound("system_emp_emitter_impact", hitLoc, tgtVel);
                    break;
                default:
                    color = Color.WHITE;
                    break;
            }
            if (target != null) engine.addFloatingDamageText(hitLoc, ev.amount, color, target, source);
        }
    }

    private void triggerMirvSplit(WorldSnapshot.ExplosionEvent ex) {
        if (ex.eventId <= lastSplitEventId) return;
        lastSplitEventId = ex.eventId;
        Vector2f loc = new Vector2f(ex.x, ex.y);
        Vector2f vel = new Vector2f(ex.vx * 0.25f, ex.vy * 0.25f);
        engine.addHitParticle(loc, vel, Math.max(40f, ex.radius * 0.4f), 1f, 0.14f, new Color(185, 225, 255, 235));
        engine.addSmokeParticle(loc, vel, Math.max(35f, ex.radius * 0.35f), 0.7f, 0.75f, new Color(165, 175, 190, 170));
        if (Global.getSoundPlayer() != null) Global.getSoundPlayer().playSound("sabot_srm_split", 1f, 1f, loc, vel);
    }

    private void retireMissile(int id) {
        if (id <= 0) return;
        deadMissileIds.add(id);
        earlyLauncherEffects.remove(id);
        MissileAPI missile = missilesById.remove(id);
        replicaMissileAiById.remove(id);
        missileInterpById.remove(id);
        removeMissileBody(id, missile);
    }

    private void removeMissileBody(int id, MissileAPI missile) {
        if (missile == null || !engine.isEntityInPlay(missile)) return;
        if (missilesCreatedThisFrame.contains(id)) retireAfterDisplay.add(missile);
        else engine.removeEntity(missile);
    }

    private void applyExplosionEvents(List<WorldSnapshot.ExplosionEvent> explosions) {
        if (explosions.isEmpty()) return;
        for (int i = 0; i < explosions.size(); i++) {
            WorldSnapshot.ExplosionEvent ex = explosions.get(i);
            retireMissile(ex.missileId);
            if (ex.kind == WorldSnapshot.EXPLOSION_MIRV_SPLIT) {
                triggerMirvSplit(ex);
                continue;
            }
            Vector2f loc = new Vector2f(ex.x, ex.y);
            Vector2f vel = new Vector2f(ex.vx, ex.vy);
            Color col = new Color(ex.r & 0xFF, ex.g & 0xFF, ex.b & 0xFF, 235);
            engine.spawnExplosion(loc, vel, col, ex.radius, ex.duration);
            engine.addHitParticle(loc, vel, ex.radius * 0.95f, 1.0f, 0.16f, Color.WHITE);
            engine.addSmokeParticle(loc, vel, ex.radius * 0.65f, 0.7f, 0.85f, new Color(75, 70, 65, 165));
            String soundId = (ex.kind == WorldSnapshot.EXPLOSION_MISSILE_HIT || ex.kind == WorldSnapshot.EXPLOSION_FIGHTER) ? "explosion_from_damage" : "explosion_missile";
            try {
                if (Global.getSoundPlayer() != null) {
                    Global.getSoundPlayer().playSound(soundId, 1.0f, 1.0f, loc, vel);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void triggerOverloadVfx(ShipAPI ship) {
        if (ship == null || engine == null) return;
        float rad = ship.getCollisionRadius();
        engine.spawnExplosion(ship.getLocation(), ship.getVelocity(), new Color(130, 195, 255, 235), rad * 1.45f, 0.7f);
        engine.addHitParticle(ship.getLocation(), ship.getVelocity(), rad * 1.8f, 1.0f, 0.35f, new Color(180, 225, 255, 255));
        float spread = rad * 0.65f;
        for (int a = 0; a < 3; a++) {
            Vector2f p1 = new Vector2f(
                    ship.getLocation().x + (float) ((Math.random() - 0.5) * 2.0 * spread),
                    ship.getLocation().y + (float) ((Math.random() - 0.5) * 2.0 * spread)
            );
            Vector2f p2 = new Vector2f(
                    ship.getLocation().x + (float) ((Math.random() - 0.5) * 2.0 * spread),
                    ship.getLocation().y + (float) ((Math.random() - 0.5) * 2.0 * spread)
            );
            engine.spawnEmpArcVisual(p1, ship, p2, ship, 16f, new Color(130, 195, 255, 255), Color.WHITE);
        }
        engine.addFloatingText(
                new Vector2f(ship.getLocation().x, ship.getLocation().y + rad * 0.5f),
                "OVERLOAD!",
                26f,
                new Color(255, 95, 85, 255),
                ship,
                0.4f,
                1.2f
        );
        try {
            if (Global.getSoundPlayer() != null) {
                Global.getSoundPlayer().playSound("system_emp_emitter_impact", 1.0f, 1.0f, ship.getLocation(), ship.getVelocity());
                Global.getSoundPlayer().playSound("disabled_medium", 1.0f, 0.9f, ship.getLocation(), ship.getVelocity());
            }
        } catch (Throwable ignored) {}
    }

    private void playHitSound(String soundId, Vector2f loc, Vector2f vel) {
        if (soundId == null || soundId.isEmpty() || Global.getSoundPlayer() == null) return;
        try {
            Global.getSoundPlayer().playSound(soundId, 1.0f, 1.0f, loc, vel);
        } catch (Throwable ignored) {}
    }

    private String getWeaponFireSoundId(String weaponId) {
        if (weaponId == null || weaponId.isEmpty()) return "";
        String cached = weaponSoundCache.get(weaponId);
        if (cached != null) return cached;
        String found = "";
        try {
            JSONObject json = Global.getSettings().loadJSON("data/weapons/" + weaponId + ".wpn");
            if (json != null) {
                found = json.optString("fireSoundTwo", "");
                if (found.isEmpty()) {
                    found = json.optString("fireSoundOne", "");
                }
            }
        } catch (Throwable ignored) {
            found = "";
        }
        weaponSoundCache.put(weaponId, found);
        return found;
    }

    private void playWeaponFireSound(WeaponAPI weapon, Vector2f loc, Vector2f vel) {
        if (weapon == null || Global.getSoundPlayer() == null) return;
        String soundId = getWeaponFireSoundId(weapon.getId());
        if (soundId.isEmpty()) return;
        try {
            Global.getSoundPlayer().playSound(soundId, 1.0f, 1.0f, loc, vel);
        } catch (Throwable ignored) {}
    }

    private void playBeamSoundLoop(WeaponAPI weapon, Vector2f vel) {
        if (weapon == null || Global.getSoundPlayer() == null) return;
        String soundId = getWeaponFireSoundId(weapon.getId());
        if (soundId.isEmpty()) return;
        try {
            Global.getSoundPlayer().playLoop(soundId, weapon, 1.0f, 1.0f, weapon.getLocation(), vel);
        } catch (Throwable ignored) {}
    }

    private void applyArmorDeltas(List<WorldSnapshot.ArmorDelta> deltas) {
        if (deltas.isEmpty()) return;
        Set<ShipAPI> touched = new HashSet<ShipAPI>();
        for (int i = 0; i < deltas.size(); i++) {
            WorldSnapshot.ArmorDelta d = deltas.get(i);
            ShipAPI ship = shipsById.get(d.shipId);
            if (ship == null) continue;
            ArmorGridAPI ag = ship.getArmorGrid();
            if (ag == null) continue;
            float[][] g = ag.getGrid();
            int cx = d.cellX & 0xFF;
            int cy = d.cellY & 0xFF;
            if (cx < g.length && cy < g[cx].length) {
                ag.setArmorValue(cx, cy, d.value);
                touched.add(ship);
            }
        }
        for (ShipAPI s : touched) {
            s.syncWithArmorGridState();
        }
    }

    private void announceStateChange(WorldSnapshot snap) {
        if (snap.battleState == lastAnnouncedState) return;
        lastAnnouncedState = snap.battleState;
        switch (snap.battleState) {
            case WorldSnapshot.STATE_WAITING:
                safeAddMessage(Color.YELLOW, "[SS-MP] Waiting for players on both Team A and Team B...");
                break;
            case WorldSnapshot.STATE_FIGHTING:
                safeAddMessage(Color.GREEN, "[SS-MP] BATTLE STARTED! Team A (" + snap.teamACount + ") vs Team B (" + snap.teamBCount + ")");
                break;
            case WorldSnapshot.STATE_TEAM_A_WIN:
            case WorldSnapshot.STATE_TEAM_B_WIN:
                int winner = snap.battleState == WorldSnapshot.STATE_TEAM_A_WIN ? 0 : 1;
                String result = winner == 0 ? "Team A 获胜" : "Team B 获胜";
                if (myTeamId >= 0) result += myTeamId == winner ? "，本局胜利" : "，本局失败";
                safeAddMessage(myTeamId >= 0 && myTeamId != winner ? Color.ORANGE : Color.CYAN, "[SS-MP] " + result + "。");
                break;
            case WorldSnapshot.STATE_DRAW:
                safeAddMessage(Color.LIGHT_GRAY, "[SS-MP] DRAW! Auto-resetting soon (or press F9).");
                break;
            default:
                break;
        }
    }

    private void updateStatusHud(NetProtocol.JoinAck ack, WorldSnapshot snap) {
        String icon = "graphics/icons/hullsys/high_energy_focus.png";
        if (connectOverlay != null && connectOverlay.isVisible() && ack == null) {
            engine.maintainStatusForPlayerShip("SSMP_NET", icon, "SS-MP SERVER", "Enter IP & Port to Connect", true);
            return;
        }
        if (network == null || ack == null) {
            String err = (network != null) ? network.getLastError() : null;
            String msg = (err != null) ? ("Error: " + err) : ("Connecting " + config.serverHost + ":" + config.serverPort + " (F10 edit)");
            engine.maintainStatusForPlayerShip("SSMP_NET", icon, "SS-MP SERVER", msg, true);
            return;
        }
        String teamStr = myTeamId < 0 ? "SPECTATOR" : myTeamId == 0 ? "TEAM A" : "TEAM B";
        String countStr = (snap != null) ? (" (" + snap.teamACount + "v" + snap.teamBCount + ")") : "";
        String pingStr = (network.getRttMs() >= 0) ? (network.getRttMs() + "ms") : "--";
        String modeStr = myControlledShipId <= 0 ? " | OBSERVING" : serverAutopilotEnabled ? " | SERVER AI [U]" : " | MANUAL [U]";
        engine.maintainStatusForPlayerShip("SSMP_NET", icon, "SS-MP " + teamStr + countStr,
                "RTT: " + pingStr + " | Buffer " + network.playbackDelayMs() + "ms | " + ack.tickRate + " Hz" + modeStr + " | Tab | F1-F3 | F9 | F10", serverAutopilotEnabled);

        if (snap != null) {
            if (presentedFull != null) snap = presentedFull;
            String st;
            switch (snap.battleState) {
                case WorldSnapshot.STATE_WAITING:    st = "WAITING FOR BOTH TEAMS"; break;
                case WorldSnapshot.STATE_FIGHTING:   st = String.format("FIGHTING (%.1fs) | Orders:%d", snap.combatTime, snap.teamTactical.assignments.size()); break;
                case WorldSnapshot.STATE_TEAM_A_WIN: st = "TEAM A WINS"; break;
                case WorldSnapshot.STATE_TEAM_B_WIN: st = "TEAM B WINS"; break;
                default:                             st = "DRAW"; break;
            }
            engine.maintainStatusForPlayerShip("SSMP_STATE", icon, "BATTLE #" + snap.battleEpoch,
                    st + " | Events " + presentedCombatEvents + "/" + network.receivedCombatEvents(), snap.battleState == WorldSnapshot.STATE_WAITING);
        }
    }

    private void safeAddMessage(Color color, String msg) {
        if (engine == null || frameCount < 2) return;
        try {
            if (engine.getCombatUI() != null) {
                engine.getCombatUI().addMessage(0, color, msg);
            }
        } catch (Throwable ignored) {}
    }

    private static void replayThrusterCommands(ShipAPI ship, short em) {
        if ((em & PlayerInputFrame.CMD_ACCELERATE) != 0)           ship.giveCommand(ShipCommand.ACCELERATE, null, 0);
        if ((em & PlayerInputFrame.CMD_ACCELERATE_BACKWARDS) != 0) ship.giveCommand(ShipCommand.ACCELERATE_BACKWARDS, null, 0);
        if ((em & PlayerInputFrame.CMD_DECELERATE) != 0)           ship.giveCommand(ShipCommand.DECELERATE, null, 0);
        if ((em & PlayerInputFrame.CMD_TURN_LEFT) != 0)            ship.giveCommand(ShipCommand.TURN_LEFT, null, 0);
        if ((em & PlayerInputFrame.CMD_TURN_RIGHT) != 0)           ship.giveCommand(ShipCommand.TURN_RIGHT, null, 0);
        if ((em & PlayerInputFrame.CMD_STRAFE_LEFT) != 0)          ship.giveCommand(ShipCommand.STRAFE_LEFT, null, 0);
        if ((em & PlayerInputFrame.CMD_STRAFE_RIGHT) != 0)         ship.giveCommand(ShipCommand.STRAFE_RIGHT, null, 0);
    }

    private static float shortestAngleDiff(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg) % 360f;
        if (diff > 180f) diff -= 360f;
        if (diff < -180f) diff += 360f;
        return diff;
    }

    private void triggerSlotOrCampaignSwitch(byte slotIndex) {
        if (roster != null && roster.campaignMode && network != null && myTeamId == 0) {
            List<Integer> friendlyIds = new ArrayList<>();
            for (FleetRoster.ShipSpecEntry spec : roster.ships) {
                if (spec.teamId != 0) continue;
                ShipAPI s = shipsById.get(spec.shipId);
                if (s != null && s.isAlive() && !s.isHulk() && !killedShipIds.contains(spec.shipId)) {
                    friendlyIds.add(spec.shipId);
                }
            }
            if (slotIndex >= 0 && slotIndex < friendlyIds.size()) {
                network.sendCampaignSwitchShip(activeBattleEpoch, friendlyIds.get(slotIndex));
            }
            return;
        }
        pendingSwitchSlot = slotIndex;
        urgentInputPending = true;
    }

    private static boolean isTerminalState(byte state) {
        return state == WorldSnapshot.STATE_TEAM_A_WIN
                || state == WorldSnapshot.STATE_TEAM_B_WIN
                || state == WorldSnapshot.STATE_DRAW;
    }

    private void finishShadowClientBattle(byte finalState) {
        if (!shadowClientMode || shadowClientFinished) return;
        shadowClientFinished = true;
        mpBattleActive = false;
        if (network != null) {
            network.stop();
            network = null;
            activeNetwork = null;
        }
        if (connectOverlay != null) connectOverlay.hide();
        if (engine != null) {
            engine.setDoNotEndCombat(false);
            engine.setPaused(false);
            FleetSide winner = finalState == WorldSnapshot.STATE_TEAM_B_WIN ? FleetSide.ENEMY : FleetSide.PLAYER;
            engine.endCombat(0.5f, winner);
        }
    }

    @Override
    public void renderInUICoords(ViewportAPI viewport) {
        if (shadowClientFinished) return;
        if (network != null) {
            network.notifyPluginAlive();
        }
        if (connectOverlay != null && connectOverlay.isVisible()) {
            connectOverlay.setCanDisconnect(network != null);
            connectOverlay.render();
        } else if (inRoom()) {
            roomOverlay.render(network);
        } else if (canOrderRetreat()) {
            renderRetreatButton();
        } else if (engine != null && engine.isPaused() && appliedJoin != null) {
            engine.setPaused(false);
        }
    }
}
