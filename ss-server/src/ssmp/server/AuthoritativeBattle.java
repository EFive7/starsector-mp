package ssmp.server;

import com.fs.starfarer.api.combat.AdmiralAIPlugin;
import com.fs.starfarer.api.combat.ArmorGridAPI;
import com.fs.starfarer.api.combat.AssignmentTargetAPI;
import com.fs.starfarer.api.combat.BeamAPI;
import com.fs.starfarer.api.combat.CombatAssignmentType;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.CombatTaskManagerAPI;
import com.fs.starfarer.api.combat.DamageAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.DeployedFleetMemberAPI;
import com.fs.starfarer.api.combat.FluxTrackerAPI;
import com.fs.starfarer.api.combat.GuidedMissileAI;
import com.fs.starfarer.api.combat.MissileAIPlugin;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipEngineControllerAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.listeners.ApplyDamageResultAPI;
import com.fs.starfarer.api.combat.listeners.DamageListener;
import com.fs.starfarer.api.combat.listeners.DamageTakenModifier;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.api.mission.FleetSide;
import com.fs.starfarer.api.mission.MissionDefinitionAPI;
import java.awt.Color;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.util.vector.Vector2f;
import ssmp.combat.EngineDamage;
import ssmp.combat.MemberCodec;
import ssmp.combat.ModuleSlots;
import ssmp.combat.TargetedSystems;
import ssmp.protocol.CampaignBattleBundle;
import ssmp.protocol.FleetRoster;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;

public final class AuthoritativeBattle {
    private static final AdmiralAIPlugin NOOP_ADMIRAL = new AdmiralAIPlugin() {
        @Override public void preCombat() {}
        @Override public void advance(float amount) {}
    };

    private static final FleetSide[] COMBAT_SIDES = {FleetSide.PLAYER, FleetSide.ENEMY};
    private final ServerConfig config;
    private CombatEngineAPI engine;
    private Object emptyInputList;
    private Method advanceMethod;
    private Method setPlayerShipMethod;
    private Method animGetInstanceMethod;
    private Method animAdvanceAllMethod;

    private FleetRoster roster = new FleetRoster();
    private int battleEpoch = 0;
    private int tick = 0;
    private float combatTime = 0f;
    private byte battleState = WorldSnapshot.STATE_WAITING;
    private float postWinTimer = 0f;
    private boolean resultSnapshotPending;

    private final Map<com.fs.starfarer.api.fleet.FleetMemberAPI, ShipAPI> deployedMembers = new IdentityHashMap<>();
    private final Set<ShipAPI> retreatedShips = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Integer, ShipAPI> fightersById = new java.util.LinkedHashMap<>();
    private final Map<Integer, ShipAPI> modulesById = new java.util.LinkedHashMap<>();
    private int nextFighterId;
    private final Map<Integer, ShipAPI> shipsById = new HashMap<>();
    private final Map<ShipAPI, Integer> idsByShip = new IdentityHashMap<>();
    private final Map<Integer, ServerPlayerShipAI> humanAiByShipId = new HashMap<>();
    private final Map<Integer, Boolean> usingVanillaAiByShipId = new HashMap<>();
    private final Map<Integer, float[][]> prevArmorByShipId = new HashMap<>();
    private final Map<Integer, String> activePilotNameByShipId = new HashMap<>();

    private final TacticalState[] teamTactical = new TacticalState[] { new TacticalState(), new TacticalState() };
    private final TacticalState[][] tacticalHistory = new TacticalState[2][64];
    private final int[] teamTacticalVersion = new int[] { 0, 0 };

    private static final class TrackedMissileInfo {
        int missileId;
        int bornTick;
        int muzzle;
        int publishedFlags = -1;
        int publishedTarget;
        float lastX;
        float lastY;
        float lastVx;
        float lastVy;
        float lastFacing;
        float explosionRadius;
        byte r;
        byte g;
        byte b;
        boolean isMirv;
        boolean wasFizzling;
        boolean exploded;
    }

    private com.fs.util.container.repo.ObjectRepository repository;
    private com.fs.util.container.repo.ObjectRepository.o originalListener;
    private com.fs.util.container.repo.ObjectRepository.o ordnanceListener;
    private final List<DamagingProjectileAPI> spawnedShots = new ArrayList<>();
    private final Map<MissileAPI, Integer> spawnedMissiles = new java.util.LinkedHashMap<>();

    private void observeOrdnance() {
        repository = ((com.fs.starfarer.combat.CombatEngine) engine).getObjects();
        originalListener = repository.getListener();
        ordnanceListener = new com.fs.util.container.repo.ObjectRepository.o() {
            public void objectAdded(Object object) {
                if (originalListener != null) originalListener.objectAdded(object);
                if (object instanceof MissileAPI missile) spawnedMissiles.put(missile, muzzleIndex(missile));
                else if (object instanceof DamagingProjectileAPI shot) spawnedShots.add(shot);
            }
            public void objectRemoved(Object object) {
                if (originalListener != null) originalListener.objectRemoved(object);
            }
        };
        repository.setListener(ordnanceListener);
    }

    private static int muzzleIndex(MissileAPI missile) {
        WeaponAPI weapon = missile.getWeapon();
        if (weapon == null || weapon.getSpec() == null || weapon.getSlot() == null) return -1;
        List<Vector2f> offsets = weapon.getSlot().isHidden() ? weapon.getSpec().getHiddenFireOffsets()
                : weapon.getSlot().isHardpoint() ? weapon.getSpec().getHardpointFireOffsets() : weapon.getSpec().getTurretFireOffsets();
        if (offsets == null) return -1;
        int count = offsets.size();
        Vector2f origin = missile.getSpawnLocation();
        if (origin == null) origin = missile.getLocation();
        float best = Float.POSITIVE_INFINITY;
        int result = -1;
        for (int i = 0; i < count; i++) {
            Vector2f point = weapon.getFirePoint(i);
            if (point == null) continue;
            float dx = point.x - origin.x, dy = point.y - origin.y;
            if (dx * dx + dy * dy < best) {
                best = dx * dx + dy * dy;
                result = i;
            }
        }
        return result;
    }

    private final List<Integer> endedProjectiles = new ArrayList<>();
    private final Set<DamagingProjectileAPI> liveProjectiles = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<DamagingProjectileAPI, Integer> trackedProjIds = new IdentityHashMap<>();
    private final Map<MissileAPI, Integer> trackedMissileIds = new IdentityHashMap<>();
    private final Map<MissileAPI, TrackedMissileInfo> activeMissiles = new IdentityHashMap<>();
    private final Map<ShipAPI, Vector2f> lastHitPointByShip = new IdentityHashMap<>();
    private final List<WorldSnapshot.ProjSpawnEvent> pendingProjSpawns = new ArrayList<>();
    private final List<WorldSnapshot.DamageEvent> pendingDamageEvents = new ArrayList<>();
    private final List<WorldSnapshot.ExplosionEvent> pendingExplosions = new ArrayList<>();
    private final List<WorldSnapshot.NoticeEvent> pendingNotices = new ArrayList<>();
    private final Map<Integer, WorldSnapshot.ShipState> lastAnimationState = new HashMap<>();
    private final Map<Integer, TargetMotionHistory> aimHistories = new HashMap<>();
    private final Set<Integer> publishedFighters = new HashSet<>();
    private boolean missileRosterChanged;
    private int lastProjectileSampleTick;
    private int nextProjId = 1;
    private int nextMissileId = 1;
    private int nextEventId = 1;
    private long publishedCombatEvents;

    private final DamageTakenModifier hitPointTracker = new DamageTakenModifier() {
        @Override
        public String modifyDamageTaken(Object param, CombatEntityAPI target, DamageAPI damage,
                                        Vector2f point, boolean shieldHit) {
            if (target instanceof ShipAPI && point != null) {
                lastHitPointByShip.put((ShipAPI) target, new Vector2f(point.x, point.y));
            }
            return null;
        }
    };

    public AuthoritativeBattle(ServerConfig config) {
        this.config = config;
        try {
            Class<?> inputListCls = Class.forName("com.fs.starfarer.util.A.new");
            this.emptyInputList = inputListCls.getDeclaredConstructor().newInstance();
            Class<?> engineCls = Class.forName("com.fs.starfarer.combat.CombatEngine");
            this.advanceMethod = engineCls.getMethod("advance", float.class, inputListCls);
            Class<?> shipCls = Class.forName("com.fs.starfarer.combat.entities.Ship");
            this.setPlayerShipMethod = engineCls.getMethod("setPlayerShip", shipCls);
            Class<?> animMgrCls = Class.forName("com.fs.graphics.anim.AnimationManager");
            this.animGetInstanceMethod = animMgrCls.getMethod("getInstance", String.class);
            this.animAdvanceAllMethod = animMgrCls.getMethod("advanceAll", float.class);
        } catch (Exception e) {
            throw new RuntimeException("Failed to bind CombatEngine reflection hooks", e);
        }
    }

    public FleetRoster getRoster() { return roster; }

    public synchronized void resetBattle() {
        initialize(new FleetRoster());
    }

    public synchronized void deploy(FleetRoster fleet) {
        initialize(fleet);
        battleState = WorldSnapshot.STATE_FIGHTING;
        ensureDefaultSearchAndDestroy(0);
        ensureDefaultSearchAndDestroy(1);
    }

    public synchronized void deployCampaign(FleetRoster fleet) {
        initialize(fleet);
        battleState = WorldSnapshot.STATE_FIGHTING;
        ensureDefaultSearchAndDestroy(0);
        ensureDefaultSearchAndDestroy(1);
    }

    private void initialize(FleetRoster fleet) {
        if (repository != null && repository.getListener() == ordnanceListener) repository.setListener(originalListener);
        repository = null;
        ordnanceListener = originalListener = null;
        spawnedShots.clear();
        spawnedMissiles.clear();
        roster = fleet;
        battleEpoch++;
        tick = 0;
        combatTime = 0f;
        postWinTimer = 0f;
        resultSnapshotPending = false;
        battleState = WorldSnapshot.STATE_WAITING;

        deployedMembers.clear();
        retreatedShips.clear();
        fightersById.clear();
        modulesById.clear();
        nextFighterId = fleet.ships.size() + 1;
        shipsById.clear();
        idsByShip.clear();
        humanAiByShipId.clear();
        usingVanillaAiByShipId.clear();
        prevArmorByShipId.clear();
        activePilotNameByShipId.clear();
        trackedProjIds.clear();
        liveProjectiles.clear();
        endedProjectiles.clear();
        trackedMissileIds.clear();
        activeMissiles.clear();
        lastHitPointByShip.clear();
        pendingProjSpawns.clear();
        pendingDamageEvents.clear();
        pendingExplosions.clear();
        pendingNotices.clear();
        teamTactical[0] = new TacticalState();
        teamTactical[1] = new TacticalState();
        for (int team = 0; team < 2; team++) {
            java.util.Arrays.fill(tacticalHistory[team], null);
            tacticalHistory[team][0] = teamTactical[team];
        }
        teamTacticalVersion[0] = 0;
        teamTacticalVersion[1] = 0;
        lastAnimationState.clear();
        aimHistories.clear();
        publishedFighters.clear();
        missileRosterChanged = false;
        lastProjectileSampleTick = 0;
        nextProjId = 1;
        nextMissileId = 1;
        nextEventId = 1;
        publishedCombatEvents = 0;
        engine = null;
        if (roster.ships.isEmpty()) return;

        try {
            Class<?> missionCls = Class.forName("com.fs.starfarer.title.Object.L");
            MissionDefinitionAPI mission = (MissionDefinitionAPI) missionCls.getDeclaredConstructor().newInstance();
            mission.initFleet(FleetSide.PLAYER, "TeamA", FleetGoal.ATTACK, false);
            mission.initFleet(FleetSide.ENEMY, "TeamB", FleetGoal.ATTACK, false);
            mission.initMap(
                    -fleet.mapHalfWidth, fleet.mapHalfWidth,
                    -fleet.mapHalfHeight, fleet.mapHalfHeight
            );
            missionCls.getMethod("load").invoke(mission);

            Class<?> engineCls = Class.forName("com.fs.starfarer.combat.CombatEngine");
            this.engine = (CombatEngineAPI) engineCls.getMethod("getInstance").invoke(null);
            HeadlessCombatUI.attachToEngine(this.engine);
            observeOrdnance();
            advanceHeadlessAnimations(0f);
            this.engine.setDoNotEndCombat(true);
            this.engine.setRenderStarfield(false);
            this.engine.setPaused(false);
            this.engine.getListenerManager().addListener(new DamageListener() {
                @Override
                public void reportDamageApplied(Object source, CombatEntityAPI target, ApplyDamageResultAPI result) {
                    onServerDamageApplied(source, target, result);
                }
            });

            CombatFleetManagerAPI fmPlayer = engine.getFleetManager(FleetSide.PLAYER);
            CombatFleetManagerAPI fmEnemy = engine.getFleetManager(FleetSide.ENEMY);
            fmPlayer.setSuppressDeploymentMessages(true);
            fmEnemy.setSuppressDeploymentMessages(true);
            fmPlayer.setAdmiralAI(NOOP_ADMIRAL);
            fmEnemy.setAdmiralAI(NOOP_ADMIRAL);

            PersonAPI cmdA = null;
            PersonAPI cmdB = null;
            Map<Integer, CampaignBattleBundle.MemberData> campaignMembers = null;
            if (fleet.campaignMode && fleet.campaignBundle != null) {
                cmdA = MemberCodec.rebuildPerson(fleet.campaignBundle.teamACommander);
                cmdB = MemberCodec.rebuildPerson(fleet.campaignBundle.teamBCommander);
                if (cmdA != null) fmPlayer.setDefaultCommander(cmdA);
                if (cmdB != null) fmEnemy.setDefaultCommander(cmdB);
                campaignMembers = new HashMap<>();
                for (CampaignBattleBundle.MemberData md : fleet.campaignBundle.members) {
                    campaignMembers.put(md.shipId, md);
                }
            }

            for (FleetRoster.ShipSpecEntry spec : roster.ships) {
                CombatFleetManagerAPI fm = (spec.teamId == 0) ? fmPlayer : fmEnemy;
                ShipAPI ship;
                float targetCr = 0.7f;
                float targetHullFrac = 1f;
                if (campaignMembers != null) {
                    CampaignBattleBundle.MemberData md = campaignMembers.get(spec.shipId);
                    if (md == null) throw new IllegalStateException("Missing campaign member #" + spec.shipId);
                    FleetMemberAPI member = MemberCodec.rebuildMember(md, spec.teamId == 0 ? cmdA : cmdB);
                    member.setOwner(spec.teamId == 0 ? 0 : 1);
                    ship = fm.spawnFleetMember(member, new Vector2f(spec.spawnX, spec.spawnY), spec.spawnFacing, 0f);
                    targetCr = md.cr > 0.001f ? Math.min(1f, md.cr) : 0.7f;
                    targetHullFrac = md.hullFraction;
                } else {
                    ship = fm.spawnShipOrWing(
                            spec.variantId,
                            new Vector2f(spec.spawnX, spec.spawnY),
                            spec.spawnFacing,
                            0f
                    );
                }
                if (ship == null) {
                    throw new IllegalStateException("Failed to spawn variant: " + spec.variantId);
                }
                ship.setName(spec.shipName);
                ship.setCRAtDeployment(targetCr);
                ship.setCurrentCR(targetCr);
                if (campaignMembers != null && targetHullFrac < 0.999f) {
                    ship.setHitpoints(Math.max(1f, ship.getMaxHitpoints() * Math.max(0.01f, Math.min(1f, targetHullFrac))));
                }
                ship.setControlsLocked(false);
                ship.setDoNotRender(true);
                ship.addListener(hitPointTracker);

                ServerPlayerShipAI humanAI = new ServerPlayerShipAI(ship, this::livingShip);
                humanAI.setWaitingMode(true);
                ship.setShipAI(humanAI);

                shipsById.put(spec.shipId, ship);
                DeployedFleetMemberAPI deployed = fm.getDeployedFleetMember(ship);
                com.fs.starfarer.api.fleet.FleetMemberAPI member = deployed == null ? ship.getFleetMember() : deployed.getMember();
                if (member != null) deployedMembers.put(member, ship);
                idsByShip.put(ship, spec.shipId);
                humanAiByShipId.put(spec.shipId, humanAI);
                usingVanillaAiByShipId.put(spec.shipId, Boolean.FALSE);
                prevArmorByShipId.put(spec.shipId, unpublishedArmorGrid(ship));
                for (Map.Entry<Integer, ShipAPI> module : ModuleSlots.attachedTo(spec.shipId, ship).entrySet()) {
                    ShipAPI child = module.getValue();
                    modulesById.put(module.getKey(), child);
                    idsByShip.put(child, module.getKey());
                    prevArmorByShipId.put(module.getKey(), unpublishedArmorGrid(child));
                    child.addListener(hitPointTracker);
                }
            }

            setPlayerShipMethod.invoke(this.engine, new Object[] { null });

            System.out.println("[ss-server] Deployed " + roster.ships.size() + " ships for battle #" + battleEpoch);
        } catch (Exception e) {
            throw new RuntimeException("Failed to initialize authoritative Starsector battle", e);
        }
    }

    public synchronized void addNotice(String msg) {
        if (msg == null || msg.isEmpty() || pendingNotices.size() >= 64) return;
        WorldSnapshot.NoticeEvent ne = new WorldSnapshot.NoticeEvent();
        ne.eventId = nextEventId++;
        ne.text = msg;
        pendingNotices.add(ne);
    }

    public synchronized void prepareBaseline(ServerNetworkManager.ClientSession session) {
        session.initialState = true;
        for (int id : prevArmorByShipId.keySet()) {
            ShipAPI ship = shipsById.get(id);
            if (ship == null) ship = modulesById.get(id);
            if (ship == null || ship.getArmorGrid() == null) continue;
            ArmorGridAPI armor = ship.getArmorGrid();
            float[][] grid = armor.getGrid();
            for (int x = 0; x < grid.length; x++) for (int y = 0; y < grid[x].length; y++) {
                if (grid[x][y] == armor.getMaxArmorInCell()) continue;
                WorldSnapshot.ArmorDelta cell = new WorldSnapshot.ArmorDelta();
                cell.shipId = id;
                cell.cellX = (byte) x;
                cell.cellY = (byte) y;
                session.baselineArmor.addLast(cell);
            }
        }
        for (Map.Entry<DamagingProjectileAPI, Integer> entry : trackedProjIds.entrySet()) {
            DamagingProjectileAPI p = entry.getKey();
            if (entry.getValue() > 0 && !p.isExpired() && engine.isEntityInPlay(p))
                session.baselineShots.addLast(p);
        }
    }

    void fillBaseline(ServerNetworkManager.ClientSession session, WorldSnapshot part) {
        while (part.projSpawns.size() < 48 && !session.baselineShots.isEmpty()) {
            DamagingProjectileAPI shot = session.baselineShots.removeFirst();
            Integer id = trackedProjIds.get(shot);
            if (id != null && id > 0 && !shot.isExpired() && engine.isEntityInPlay(shot)) recordProjectile(shot, id, true, part.projSpawns);
        }
        while (part.armorDeltas.size() < 48 && !session.baselineArmor.isEmpty()) {
            WorldSnapshot.ArmorDelta cell = session.baselineArmor.removeFirst();
            ShipAPI ship = shipsById.get(cell.shipId);
            if (ship == null) ship = modulesById.get(cell.shipId);
            if (ship == null || ship.getArmorGrid() == null) continue;
            cell.value = ship.getArmorGrid().getArmorValue(cell.cellX & 255, cell.cellY & 255);
            part.armorDeltas.add(cell);
        }
    }

    public synchronized void onPlayerJoined(int shipId, byte teamId, String playerName) {
        String teamStr = (teamId == 0) ? "A" : "B";
        FleetRoster.ShipSpecEntry spec = roster.getByShipId(shipId);
        String shipLabel = (spec != null) ? spec.shipName : "Observer";
        addNotice("[SS-MP] " + playerName + (teamId < 0 ? " joined as spectator" : " joined Team " + teamStr + " (" + shipLabel + ")"));
    }

    public synchronized void onPlayerDisconnected(int shipId, byte teamId, String playerName, String reason, int remainingPlayers) {
        String teamStr = (teamId == 0) ? "A" : "B";
        if (shipId > 0) {
            activePilotNameByShipId.remove(shipId);
            ServerPlayerShipAI hAi = humanAiByShipId.get(shipId);
            if (hAi != null) {
                hAi.setWaitingMode(true);
                hAi.clearValidatedKinematics();
            }
            ShipAPI ship = shipsById.get(shipId);
            FleetRoster.ShipSpecEntry spec = roster.getByShipId(shipId);
            String shipLabel = (spec != null) ? spec.shipName : ("Ship #" + shipId);
            if (battleState == WorldSnapshot.STATE_FIGHTING && isShipOperationallyAlive(ship)) {
                if (config.allowAiControlUnpiloted) {
                    activateServerAiForShip(shipId, ship);
                    addNotice("[SS-MP] " + playerName + " (Team " + teamStr + ") " + reason + " -> " + shipLabel + " taken over by Server AI");
                } else {
                    if (hAi != null) {
                        ship.setShipAI(hAi);
                    }
                    usingVanillaAiByShipId.put(shipId, Boolean.FALSE);
                    addNotice("[SS-MP] " + playerName + " (Team " + teamStr + ") " + reason + " -> " + shipLabel + " standing by");
                }
            } else {
                addNotice("[SS-MP] " + playerName + " (Team " + teamStr + ") " + reason);
            }
        } else {
            addNotice("[SS-MP] " + playerName + " (Team " + teamStr + ") " + reason);
        }

    }

    private static boolean isShipOperationallyAlive(ShipAPI s) {
        return s != null && s.isAlive() && !s.isHulk() && s.getHitpoints() >= 1.0f;
    }

    private void ensureDefaultSearchAndDestroy(int teamId) {
        if (engine == null) return;
        TacticalState tac = teamTactical[teamId];
        if (tac != null && (!tac.assignments.isEmpty() || tac.fullAssault)) return;
        FleetSide side = (teamId == 0) ? FleetSide.PLAYER : FleetSide.ENEMY;
        CombatFleetManagerAPI fm = engine.getFleetManager(side);
        if (fm == null) return;
        CombatTaskManagerAPI tm = fm.getTaskManager(false);
        if (tm != null) orderIdleShipsToSearch(side, tm);
    }

    private void orderIdleShipsToSearch(FleetSide side, CombatTaskManagerAPI tm) {
        for (DeployedFleetMemberAPI member : engine.getFleetManager(side).getDeployedCopyDFM()) {
            if (member != null && isShipOperationallyAlive(member.getShip()) && tm.getAssignmentFor(member.getShip()) == null) {
                tm.orderSearchAndDestroy(member, false);
            }
        }
    }

    private ShipAPI livingShip(int id) {
        ShipAPI ship = shipsById.get(id);
        if (ship == null) ship = fightersById.get(id);
        if (ship == null) ship = modulesById.get(id);
        return isShipOperationallyAlive(ship) ? ship : null;
    }

    private void activateServerAiForShip(int shipId, ShipAPI ship) {
        ship.setShipTarget(null);
        ship.setControlsLocked(false);
        ship.resetDefaultAI();
        ShipAIPlugin ai = ship.getShipAI();
        if (ai != null) {
            ai.forceCircumstanceEvaluation();
        }
        FleetRoster.ShipSpecEntry spec = roster.getByShipId(shipId);
        if (spec != null && engine != null) {
            FleetSide side = (spec.teamId == 0) ? FleetSide.PLAYER : FleetSide.ENEMY;
            CombatFleetManagerAPI fm = engine.getFleetManager(side);
            if (fm != null) {
                CombatTaskManagerAPI tm = fm.getTaskManager(false);
                DeployedFleetMemberAPI dfm = fm.getDeployedFleetMember(ship);
                TacticalState tac = teamTactical[spec.teamId];
                if (tm != null && dfm != null) {
                    if (tac == null || (tac.assignments.isEmpty() && !tac.fullAssault)) {
                        tm.orderSearchAndDestroy(dfm, false);
                    } else {
                        tm.reassign();
                    }
                }
            }
        }
        usingVanillaAiByShipId.put(shipId, Boolean.TRUE);
    }

    public int resumeOwnedShip(int owner, int previous) {
        return resumeOwnedShip(owner, previous, Collections.emptySet());
    }

    public int resumeOwnedShip(int owner, int previous, Set<Integer> occupied) {
        FleetRoster.ShipSpecEntry ship = roster.getByShipId(previous);
        if (ship != null && (ship.ownerId == owner || (roster.campaignMode && ship.teamId == 0 && ship.ownerId == 0))
                && (occupied == null || !occupied.contains(previous))
                && isShipOperationallyAlive(shipsById.get(previous))) {
            return previous;
        }
        return availableOwnedShip(owner, occupied == null ? Collections.emptySet() : occupied);
    }

    public int availableOwnedShip(int owner) {
        return availableOwnedShip(owner, Collections.emptySet());
    }

    public int availableOwnedShip(int owner, Set<Integer> occupied) {
        for (FleetRoster.ShipSpecEntry ship : roster.ships) {
            if (ship.ownerId == owner && !occupied.contains(ship.shipId) && isShipOperationallyAlive(shipsById.get(ship.shipId))) {
                return ship.shipId;
            }
        }
        if (roster.campaignMode) {
            for (FleetRoster.ShipSpecEntry ship : roster.ships) {
                if (ship.teamId == 0 && ship.ownerId == 0 && !occupied.contains(ship.shipId)
                        && isShipOperationallyAlive(shipsById.get(ship.shipId))) {
                    return ship.shipId;
                }
            }
        }
        return -1;
    }

    public synchronized void applyTeamTacticalState(int teamId, TacticalState incoming, String issuerName) {
        if (battleState != WorldSnapshot.STATE_FIGHTING || engine == null || incoming == null || (teamId != 0 && teamId != 1)) return;
        FleetSide side = (teamId == 0) ? FleetSide.PLAYER : FleetSide.ENEMY;
        CombatFleetManagerAPI ownFm = engine.getFleetManager(side);
        CombatFleetManagerAPI enemyFm = engine.getFleetManager(teamId == 0 ? FleetSide.ENEMY : FleetSide.PLAYER);
        CombatTaskManagerAPI tm = ownFm.getTaskManager(false);
        if (tm == null) return;

        TacticalState base = tacticalHistory[teamId][Math.floorMod(incoming.version, 64)];
        if (base == null || base.version != incoming.version) {
            addNotice("战术命令版本已过期，请重新下令。");
            return;
        }
        incoming = TacticalState.merge(base, incoming, teamTactical[teamId]);
        if (incoming.wireBytes() > TacticalState.MAX_BYTES) {
            addNotice("战术指令过多，本次修改未应用。");
            return;
        }
        TacticalState canonical = new TacticalState();
        Map<CombatFleetManagerAPI.AssignmentInfo, TacticalState.AssignmentEntry> accepted = new java.util.LinkedHashMap<>();
        tm.clearTasks();
        tm.setFullAssault(incoming.fullAssault);

        CombatAssignmentType[] allTypes = CombatAssignmentType.values();
        for (int i = 0; i < incoming.assignments.size(); i++) {
            TacticalState.AssignmentEntry entry = incoming.assignments.get(i);
            int ord = entry.assignmentTypeOrdinal & 0xFF;
            if (ord < 0 || ord >= allTypes.length) continue;
            CombatAssignmentType type = allTypes[ord];

            AssignmentTargetAPI target = null;
            if (entry.targetKind == TacticalState.TARGET_SHIP) {
                ShipAPI targetShip = shipsById.get(entry.targetShipId);
                if (isShipOperationallyAlive(targetShip)) {
                    target = ownFm.getDeployedFleetMember(targetShip);
                    if (target == null) {
                        target = enemyFm.getDeployedFleetMember(targetShip);
                    }
                }
            } else {
                target = tm.createWaypoint2(new Vector2f(entry.targetX, entry.targetY), false);
            }

            if (target == null) continue;
            CombatFleetManagerAPI.AssignmentInfo created = tm.createAssignment(type, target, false);
            if (created == null) continue;

            TacticalState.AssignmentEntry applied = entry.copy(false);
            applied.assignedShipIds.clear();
            accepted.put(created, applied);
            for (int j = 0; j < entry.assignedShipIds.size(); j++) {
                int assignedShipId = entry.assignedShipIds.get(j).intValue();
                ShipAPI s = shipsById.get(assignedShipId);
                if (!isShipOperationallyAlive(s)) continue;
                FleetRoster.ShipSpecEntry spec = roster.getByShipId(assignedShipId);
                if (spec == null || spec.teamId != teamId) continue;
                DeployedFleetMemberAPI dfm = ownFm.getDeployedFleetMember(s);
                if (dfm != null) {
                    tm.giveAssignment(dfm, created, false);

                }
            }
        }

        if (incoming.assignments.isEmpty() && !incoming.fullAssault) {
            orderIdleShipsToSearch(side, tm);
        } else {
            tm.reassign();
        }

        List<CombatFleetManagerAPI.AssignmentInfo> active = tm.getAllAssignments();
        for (var command : accepted.entrySet()) {
            if (active == null || !active.contains(command.getKey())) continue;
            var members = command.getKey().getAssignedMembers();
            if (members != null) for (DeployedFleetMemberAPI member : members) {
                Integer id = member == null ? null : idsByShip.get(member.getShip());
                FleetRoster.ShipSpecEntry spec = id == null ? null : roster.getByShipId(id);
                if (spec != null && spec.teamId == teamId) command.getValue().assignedShipIds.add(id);
            }
            canonical.assignments.add(command.getValue());
        }
        teamTacticalVersion[teamId]++;
        canonical.fullAssault = tm.isFullAssault();
        canonical.version = teamTacticalVersion[teamId];
        teamTactical[teamId] = canonical;
        tacticalHistory[teamId][Math.floorMod(canonical.version, 64)] = canonical;

        System.out.println("[ss-server] Team " + (teamId == 0 ? "A" : "B")
                + " tactical orders updated by " + issuerName
                + " (v" + canonical.version + ", assignments=" + canonical.assignments.size()
                + ", fullAssault=" + canonical.fullAssault + ")");
    }

    public synchronized TacticalState getTeamTactical(int teamId) {
        if (teamId != 0 && teamId != 1) return new TacticalState();
        return teamTactical[teamId];
    }

    public synchronized void tick(float dt, List<ServerNetworkManager.ClientSession> clients) {
        tick++;
        if (engine == null) return;

        Set<Integer> occupiedShips = new HashSet<>();
        for (ServerNetworkManager.ClientSession c : clients) {
            if (c.controlledShipId > 0) {
                ShipAPI s = shipsById.get(c.controlledShipId);
                if (isShipOperationallyAlive(s)) {
                    occupiedShips.add(c.controlledShipId);
                } else {
                    c.controlledShipId = -1;
                }
            }
        }

        Map<Integer, ServerNetworkManager.ClientSession> humanOwners = new HashMap<>();
        Map<Integer, Boolean> humanNewInput = new HashMap<>();
        activePilotNameByShipId.clear();

        for (ServerNetworkManager.ClientSession c : clients) {
            if (c.teamId < 0) continue;
            PlayerInputFrame in = c.latestInput;

            boolean isNewFrame = false;
            byte reqSlot = c.pendingRequestedShipSlot;
            c.pendingRequestedShipSlot = -1;
            if (reqSlot < 0 && in != null && in.requestedShipSlot >= 0 && in.requestedShipSlot <= 2) {
                reqSlot = in.requestedShipSlot;
            }
            if (in != null) {
                in.requestedShipSlot = -1;
                if (in.seq != c.appliedInputSeq) {
                    isNewFrame = true;
                    c.appliedInputSeq = in.seq;
                }
            }

            int reqCampaignShip = c.pendingCampaignShipId;
            c.pendingCampaignShipId = -1;
            if (roster.campaignMode && reqCampaignShip > 0) {
                FleetRoster.ShipSpecEntry targetSpec = roster.getByShipId(reqCampaignShip);
                if (targetSpec != null && targetSpec.teamId == c.teamId && targetSpec.shipId != c.controlledShipId
                        && !occupiedShips.contains(targetSpec.shipId)) {
                    ShipAPI cand = shipsById.get(targetSpec.shipId);
                    if (isShipOperationallyAlive(cand)) {
                        if (c.controlledShipId > 0) occupiedShips.remove(c.controlledShipId);
                        c.controlledShipId = targetSpec.shipId;
                        occupiedShips.add(c.controlledShipId);
                    }
                }
            } else if (!roster.campaignMode && reqSlot >= 0 && reqSlot <= 2) {
                FleetRoster.ShipSpecEntry targetSpec = roster.ownedSlot(c.playerId, reqSlot);
                if (targetSpec != null && targetSpec.shipId != c.controlledShipId) {
                    if (!occupiedShips.contains(targetSpec.shipId)) {
                        ShipAPI cand = shipsById.get(targetSpec.shipId);
                        if (isShipOperationallyAlive(cand)) {
                            if (c.controlledShipId > 0) occupiedShips.remove(c.controlledShipId);
                            c.controlledShipId = targetSpec.shipId;
                            occupiedShips.add(c.controlledShipId);
                        }
                    }
                }
            }

            if (c.controlledShipId <= 0) {
                int fallback = availableOwnedShip(c.playerId, occupiedShips);
                if (fallback > 0) {
                    c.controlledShipId = fallback;
                    occupiedShips.add(fallback);
                }
            }

            if (in != null && in.clientShipId != c.controlledShipId) {
                in = null;
                c.latestInput = null;
                c.actions.clear();
                c.lastMotionTick = 0;
                c.firePresses.clear();
                c.autopilotEnabled = false;
            }
            if (battleState != WorldSnapshot.STATE_FIGHTING) c.firePresses.clear();
            ShipAPI controlled = shipsById.get(c.controlledShipId);
            if (isShipOperationallyAlive(controlled)) {
                activePilotNameByShipId.put(c.controlledShipId, c.playerName);
                if (in != null) {
                    boolean wantAuto = in.has(PlayerInputFrame.CMD_AUTOPILOT_ON);
                    if (wantAuto != c.autopilotEnabled) {
                        c.autopilotEnabled = wantAuto;
                        System.out.println("[ss-server] " + c.playerName + (wantAuto
                                ? " handed ship #" + c.controlledShipId + " to SERVER AI autopilot (U)"
                                : " resumed MANUAL control of ship #" + c.controlledShipId));
                    }
                    if (wantAuto) c.actions.clear();
                    if (!wantAuto) {
                        humanOwners.put(c.controlledShipId, c);
                        humanNewInput.put(c.controlledShipId, isNewFrame);
                    }
                } else if (!c.autopilotEnabled) {
                    humanOwners.put(c.controlledShipId, c);
                    humanNewInput.put(c.controlledShipId, Boolean.FALSE);
                }
            }
        }

        boolean fighting = (battleState == WorldSnapshot.STATE_FIGHTING);
        for (Map.Entry<Integer, ShipAPI> entry : shipsById.entrySet()) {
            int shipId = entry.getKey();
            ShipAPI ship = entry.getValue();
            if (!isShipOperationallyAlive(ship)) {
                if (ship != null && !retreatedShips.contains(ship)) {
                    if (!ship.isHulk()) ship.setHulk(true);
                    if (ship.getOwner() != 100) ship.setOwner(100);
                    if (ship.getShipAI() != null) ship.setShipAI(null);
                    ship.setDefenseDisabled(true);
                    ShieldAPI dSh = ship.getShield();
                    if (dSh != null) {
                        if (dSh.isOn()) dSh.toggleOff();
                        if (dSh.getActiveArc() > 0f) dSh.setActiveArc(0f);
                    }
                    ShipSystemAPI dSys = ship.getSystem();
                    if (dSys != null && dSys.isActive()) {
                        dSys.deactivate();
                    }
                }
                continue;
            }

            ServerNetworkManager.ClientSession owner = fighting ? humanOwners.get(shipId) : null;
            boolean wantServerAi = fighting && (owner == null) && config.allowAiControlUnpiloted;
            boolean currentlyServerAi = Boolean.TRUE.equals(usingVanillaAiByShipId.get(shipId));

            if (wantServerAi) {
                if (!currentlyServerAi || ship.getShipAI() == null) {
                    ServerPlayerShipAI hAi = humanAiByShipId.get(shipId);
                    if (hAi != null) {
                        hAi.setWaitingMode(true);
                        hAi.clearValidatedKinematics();
                    }
                    activateServerAiForShip(shipId, ship);
                }
            } else {
                ServerPlayerShipAI hAi = humanAiByShipId.get(shipId);
                if (currentlyServerAi || ship.getShipAI() != hAi) {
                    hAi.clearValidatedKinematics();
                    ship.setShipAI(hAi);
                    usingVanillaAiByShipId.put(shipId, Boolean.FALSE);
                }
                if (owner != null && owner.latestInput != null && System.nanoTime() - owner.lastControlNs <= 500_000_000L) {
                    if (owner.setbackCooldownTicks > 0) {
                        owner.setbackCooldownTicks--;
                    }
                    PlayerInputFrame in = owner.latestInput;
                    ShipAPI target = livingShip(in.targetShipId);
                    hAi.setAimHistory(tick, config.tickRate, target != null && target.getOwner() != ship.getOwner()
                            ? aimHistories.get(in.targetShipId) : null);
                    hAi.setHumanInput(in, target, owner.actions, owner.firePresses);

                    if (ServerPlayerShipAI.serverOwnsMotion(ship)) {
                        hAi.clearValidatedKinematics();
                    } else if (Boolean.TRUE.equals(humanNewInput.get(shipId))
                            && in.has(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS)
                            && in.clientShipId == shipId) {
                        float elapsed = Math.min(0.25f, Math.max(1, tick - owner.lastMotionTick) / (float) config.tickRate);
                        owner.lastMotionTick = tick;
                        if (validateClientKinematics(ship, in, elapsed)) {
                            hAi.setValidatedKinematics(
                                    in.clientX, in.clientY,
                                    in.clientVx, in.clientVy,
                                    in.clientFacing, in.clientAngVel
                            );
                        } else {
                            hAi.clearValidatedKinematics();
                            if (owner.setbackCooldownTicks <= 0) {
                                owner.positionResetPending = true;
                                owner.setbackCooldownTicks = Math.max(1, config.tickRate / 4);
                            }
                        }
                    }
                } else {
                    if (owner != null) { owner.firePresses.clear(); owner.actions.clear(); }
                    hAi.setWaitingMode(true);
                }
            }
        }

        engine.setPaused(false);
        engine.getTimeMult().unmodify();
        advanceHeadlessAnimations(dt);

        try {
            advanceMethod.invoke(engine, dt, emptyInputList);
        } catch (Exception e) {
            throw new IllegalStateException("Battle " + battleEpoch + " failed advancing tick " + tick, e);
        }

        for (FleetSide side : COMBAT_SIDES) {
            CombatFleetManagerAPI fm = engine.getFleetManager(side);
            for (com.fs.starfarer.api.fleet.FleetMemberAPI member : fm.getRetreatedCopy()) {
                ShipAPI ship = deployedMembers.get(member);
                if (ship != null) retreatedShips.add(ship);
            }
        }
        for (ShipAPI ship : shipsById.values()) {
            if (ship != null && !retreatedShips.contains(ship) && !isShipOperationallyAlive(ship)) {
                if (ship.getHitpoints() > 0f) ship.setHitpoints(0f);
                if (!ship.isHulk()) ship.setHulk(true);
                if (ship.getOwner() != 100) ship.setOwner(100);
                if (ship.getShipAI() != null) ship.setShipAI(null);
                ship.setDefenseDisabled(true);
                ShieldAPI dSh = ship.getShield();
                if (dSh != null) {
                    if (dSh.isOn()) dSh.toggleOff();
                    if (dSh.getActiveArc() > 0f) dSh.setActiveArc(0f);
                }
                ShipSystemAPI dSys = ship.getSystem();
                if (dSys != null && dSys.isActive()) {
                    dSys.deactivate();
                }
            }
        }

        if (battleState == WorldSnapshot.STATE_FIGHTING) {
            combatTime += dt;
            refreshFighterIds();
            collectNewProjectiles();
            trackMissilesAndExplosions();
            checkVictoryCondition();
        } else if (battleState == WorldSnapshot.STATE_TEAM_A_WIN
                || battleState == WorldSnapshot.STATE_TEAM_B_WIN
                || battleState == WorldSnapshot.STATE_DRAW) {
            collectNewProjectiles();
            trackMissilesAndExplosions();
            postWinTimer += dt;
            if (!resultSnapshotPending && config.autoResetSeconds > 0f && postWinTimer >= config.autoResetSeconds) {
                resetBattle();
            }
        }
    }

    private void advanceHeadlessAnimations(float dt) {
        if (animGetInstanceMethod == null || animAdvanceAllMethod == null) return;
        try {
            Object ceAnim = animGetInstanceMethod.invoke(null, "CEanim");
            if (ceAnim != null) {
                animAdvanceAllMethod.invoke(ceAnim, dt);
            }
            Object ceNonPauseAnim = animGetInstanceMethod.invoke(null, "CENonPauseanim");
            if (ceNonPauseAnim != null) {
                animAdvanceAllMethod.invoke(ceNonPauseAnim, dt);
            }
        } catch (Exception e) {
            System.err.println("[ss-server] Error advancing animations: " + e.getMessage());
            e.printStackTrace(System.err);
        }
    }

    private boolean validateClientKinematics(ShipAPI ship, PlayerInputFrame in, float elapsed) {
        if (!Float.isFinite(in.clientX) || !Float.isFinite(in.clientY)
                || !Float.isFinite(in.clientVx) || !Float.isFinite(in.clientVy)
                || !Float.isFinite(in.clientFacing) || !Float.isFinite(in.clientAngVel)) {
            return false;
        }
        float boundX = Math.max(FleetRoster.MAP_HALF_WIDTH, roster.mapHalfWidth) + 2000f;
        float boundY = Math.max(FleetRoster.MAP_HALF_HEIGHT, roster.mapHalfHeight) + 2000f;
        if (Math.abs(in.clientX) > boundX || Math.abs(in.clientY) > boundY) {
            return false;
        }
        float horizon = elapsed + 0.12f;
        float speed = Math.max(ship.getMaxSpeed(), ship.getVelocity().length());
        float maxAllowedSpeed = speed + ship.getAcceleration() * horizon + 12f;
        float turn = Math.max(ship.getMaxTurnRate(), Math.abs(ship.getAngularVelocity()));
        float angle = Math.abs((in.clientFacing - ship.getFacing()) % 360f);
        angle = Math.min(angle, 360f - angle);
        if (Math.abs(in.clientAngVel) > turn + ship.getTurnAcceleration() * horizon + 5f
                || angle > 8f + turn * horizon) return false;
        float spdSq = in.clientVx * in.clientVx + in.clientVy * in.clientVy;
        if (spdSq > maxAllowedSpeed * maxAllowedSpeed) {
            return false;
        }
        float dx = in.clientX - ship.getLocation().x;
        float dy = in.clientY - ship.getLocation().y;
        float distSq = dx * dx + dy * dy;
        float maxStepDist = 12f + speed * horizon + 0.5f * ship.getAcceleration() * horizon * horizon;
        if (distSq > maxStepDist * maxStepDist) {
            return false;
        }
        return true;
    }

    private void refreshFighterIds() {
        fightersById.entrySet().removeIf(entry -> {
            ShipAPI fighter = entry.getValue();
            if (engine.isEntityInPlay(fighter) && isShipOperationallyAlive(fighter) && fighter.getWing() != null
                    && idsByShip.containsKey(fighter.getWing().getSourceShip())) return false;
            if (fighter.isHulk() || fighter.getHitpoints() <= 0f) {
                Vector2f point = fighter.getLocation(), velocity = fighter.getVelocity();
                emitExplosion(point.x, point.y, velocity.x, velocity.y,
                        Math.max(28f, fighter.getShipExplosionRadius()), 0.45f, (byte) 255, (byte) 155, (byte) 75,
                        WorldSnapshot.EXPLOSION_FIGHTER, 0, fighter.getFacing());
            }
            fighter.removeListener(hitPointTracker);
            lastHitPointByShip.remove(fighter);
            idsByShip.remove(fighter);
            aimHistories.remove(entry.getKey());
            return true;
        });
        for (ShipAPI fighter : engine.getShips()) {
            if (!fighter.isFighter() || !isShipOperationallyAlive(fighter) || fighter.getWing() == null
                    || !idsByShip.containsKey(fighter.getWing().getSourceShip()) || idsByShip.containsKey(fighter)) continue;
            int id = nextFighterId++;
            idsByShip.put(fighter, id);
            fightersById.put(id, fighter);
            fighter.addListener(hitPointTracker);
        }
    }

    private void collectNewProjectiles() {
        liveProjectiles.clear();
        for (DamagingProjectileAPI shot : spawnedShots) {
            if (trackedProjIds.containsKey(shot)) continue;
            int id = nextProjId++;
            trackedProjIds.put(shot, recordProjectile(shot, id, false, pendingProjSpawns) ? id : 0);
        }
        spawnedShots.clear();
        for (DamagingProjectileAPI shot : engine.getProjectiles()) {
            if (shot == null || shot instanceof MissileAPI || shot.isExpired()) continue;
            liveProjectiles.add(shot);
            if (!trackedProjIds.containsKey(shot)) {
                int id = nextProjId++;
                trackedProjIds.put(shot, recordProjectile(shot, id, false, pendingProjSpawns) ? id : 0);
            }
        }
        Iterator<Map.Entry<DamagingProjectileAPI, Integer>> tracked = trackedProjIds.entrySet().iterator();
        while (tracked.hasNext()) {
            Map.Entry<DamagingProjectileAPI, Integer> entry = tracked.next();
            if (liveProjectiles.contains(entry.getKey())) continue;
            if (entry.getValue() > 0) endedProjectiles.add(entry.getValue());
            tracked.remove();
        }
    }

    private boolean recordProjectile(DamagingProjectileAPI p, int id, boolean inFlight, List<WorldSnapshot.ProjSpawnEvent> out) {
        if (p.getSpawnType() != ProjectileSpawnType.BALLISTIC
                && p.getSpawnType() != ProjectileSpawnType.BALLISTIC_AS_BEAM
                && p.getSpawnType() != ProjectileSpawnType.PLASMA) return false;
        ShipAPI src = p.getSource();
        WeaponAPI weapon = p.getWeapon();
        boolean child = p.isFromMissile() || (weapon != null && weapon.getType() == WeaponAPI.WeaponType.MISSILE);
        String spec = p.getProjectileSpecId();
        if (spec == null || spec.isEmpty()) return false;

        WorldSnapshot.ProjSpawnEvent ev = new WorldSnapshot.ProjSpawnEvent();
        ev.projId = id;
        ev.projectileSpecId = spec;
        if (child) ev.childSpecId = spec;
        Integer srcId = idsByShip.get(src);
        ev.sourceShipId = srcId == null ? 0 : srcId;
        int index = src == null || weapon == null ? -1 : src.getAllWeapons().indexOf(weapon);
        ev.weaponIndex = (byte) (index >= 0 && index < 255 ? index : -1);
        ev.weaponSpecId = weapon == null ? "" : weapon.getId();
        Vector2f position = !inFlight && p.getSpawnLocation() != null ? p.getSpawnLocation() : p.getLocation();
        ev.x = position.x;
        ev.y = position.y;
        ev.angle = p.getFacing();
        ev.shipVx = src == null ? 0f : src.getVelocity().x;
        ev.shipVy = src == null ? 0f : src.getVelocity().y;
        ev.vx = p.getVelocity().x;
        ev.vy = p.getVelocity().y;
        ev.inFlight = inFlight;
        out.add(ev);
        return true;
    }

    private void trackMissilesAndExplosions() {
        List<MissileAPI> currentList = engine.getMissiles();
        Set<MissileAPI> currentSet = Collections.newSetFromMap(new IdentityHashMap<MissileAPI, Boolean>());
        if (currentList != null) currentSet.addAll(currentList);
        Set<MissileAPI> observed = new java.util.LinkedHashSet<>(spawnedMissiles.keySet());
        observed.addAll(currentSet);
        for (MissileAPI m : observed) {
            if (m == null) continue;

            TrackedMissileInfo info = activeMissiles.get(m);
            if (info == null) {
                missileRosterChanged = true;
                info = new TrackedMissileInfo();
                info.bornTick = tick;
                info.muzzle = spawnedMissiles.getOrDefault(m, -1);
                if (info.muzzle < 0) info.muzzle = muzzleIndex(m);
                Integer existingId = trackedMissileIds.get(m);
                info.missileId = (existingId != null) ? existingId.intValue() : nextMissileId++;
                trackedMissileIds.put(m, info.missileId);
                MissileSpecAPI spec = m.getSpec();
                float rad = (spec != null && spec.getExplosionRadius() > 0f) ? spec.getExplosionRadius() : 85f;
                info.explosionRadius = Math.max(45f, Math.min(320f, rad));
                Color c = (spec != null && spec.getExplosionColor() != null)
                        ? spec.getExplosionColor()
                        : new Color(255, 145, 50);
                info.r = (byte) c.getRed();
                info.g = (byte) c.getGreen();
                info.b = (byte) c.getBlue();
                info.isMirv = m.isMirv();
                activeMissiles.put(m, info);
            }
            info.lastX = m.getLocation().x;
            info.lastY = m.getLocation().y;
            info.lastVx = m.getVelocity().x;
            info.lastVy = m.getVelocity().y;
            info.lastFacing = m.getFacing();
            info.wasFizzling |= m.isFizzling() || m.isFading();

            if (!info.exploded && m.didDamage()) {
                info.exploded = true;
                missileRosterChanged = true;
                emitExplosion(info.lastX, info.lastY, info.lastVx * 0.2f, info.lastVy * 0.2f,
                        info.explosionRadius, 0.45f, info.r, info.g, info.b,
                        WorldSnapshot.EXPLOSION_MISSILE_HIT, info.missileId, info.lastFacing);
            }
        }

        spawnedMissiles.clear();
        Iterator<Map.Entry<MissileAPI, TrackedMissileInfo>> it = activeMissiles.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<MissileAPI, TrackedMissileInfo> e = it.next();
            MissileAPI m = e.getKey();
            TrackedMissileInfo info = e.getValue();
            boolean gone = !currentSet.contains(m);
            if (gone || m.isExpired()) {
                if (!info.exploded) {
                    if (info.isMirv && !m.didDamage() && !info.wasFizzling && m.getHitpoints() > 0f) {
                        info.exploded = true;
                        emitExplosion(info.lastX, info.lastY, info.lastVx, info.lastVy,
                                info.explosionRadius, 0.35f, info.r, info.g, info.b,
                                WorldSnapshot.EXPLOSION_MIRV_SPLIT, info.missileId, info.lastFacing);
                    } else if (m.didDamage() || m.getHitpoints() <= 0f || !info.wasFizzling) {
                        info.exploded = true;
                        boolean hit = m.didDamage();
                        emitExplosion(info.lastX, info.lastY, info.lastVx * 0.2f, info.lastVy * 0.2f,
                                hit ? info.explosionRadius : Math.max(40f, info.explosionRadius * 0.65f),
                                hit ? 0.45f : 0.30f,
                                info.r, info.g, info.b,
                                hit ? WorldSnapshot.EXPLOSION_MISSILE_HIT : WorldSnapshot.EXPLOSION_MISSILE_PD,
                                info.missileId, info.lastFacing);
                    }
                }
                if (gone && info.bornTick != tick) {
                    missileRosterChanged = true;
                    trackedMissileIds.remove(m);
                    it.remove();
                }
            }
        }
    }

    private void emitExplosion(float x, float y, float vx, float vy, float radius, float duration,
                               byte r, byte g, byte b, byte kind, int missileId, float facing) {
        WorldSnapshot.ExplosionEvent ex = new WorldSnapshot.ExplosionEvent();
        ex.eventId = nextEventId++;
        ex.x = x;
        ex.y = y;
        ex.vx = vx;
        ex.vy = vy;
        ex.radius = radius;
        ex.duration = duration;
        ex.r = r;
        ex.g = g;
        ex.b = b;
        ex.kind = kind;
        ex.missileId = missileId;
        ex.facing = facing;
        pendingExplosions.add(ex);
    }

    public synchronized void surrender(int teamId, String issuerName) {
        if (battleState != WorldSnapshot.STATE_FIGHTING || (teamId != 0 && teamId != 1)) return;
        boolean teamALost = teamId == 0;
        String loser = teamALost ? "Team A" : "Team B";
        String winner = teamALost ? "Team B" : "Team A";
        addNotice(loser + " 已投降，" + winner + " 获胜。");
        finishBattle(teamALost ? WorldSnapshot.STATE_TEAM_B_WIN : WorldSnapshot.STATE_TEAM_A_WIN,
                loser + " surrendered (" + issuerName + "). WINNER: " + winner + "!");
    }

    private void finishBattle(byte result, String message) {
        battleState = result;
        resultSnapshotPending = true;
        System.out.println("[ss-server] Battle #" + battleEpoch + " " + message);
    }

    private void checkVictoryCondition() {
        int aliveA = 0;
        int aliveB = 0;
        for (FleetRoster.ShipSpecEntry e : roster.ships) {
            ShipAPI s = shipsById.get(e.shipId);
            if (isShipOperationallyAlive(s)) {
                if (e.teamId == 0) aliveA++;
                else aliveB++;
            }
        }
        if (aliveA == 0 && aliveB == 0) {
            finishBattle(WorldSnapshot.STATE_DRAW, "ended in DRAW!");
        } else if (aliveB == 0) {
            finishBattle(WorldSnapshot.STATE_TEAM_A_WIN, "WINNER: Team A!");
        } else if (aliveA == 0) {
            finishBattle(WorldSnapshot.STATE_TEAM_B_WIN, "WINNER: Team B!");
        }
    }

    public boolean needsResultSnapshot() { return resultSnapshotPending; }

    public synchronized WorldSnapshot buildCanonicalSnapshot(byte teamACount, byte teamBCount) {
        WorldSnapshot snapshot = buildSnapshot(teamACount, teamBCount, false);
        resultSnapshotPending = false;
        return snapshot;
    }

    public synchronized WorldSnapshot buildAnimationFrame(byte teamACount, byte teamBCount) {
        if (engine == null || battleState == WorldSnapshot.STATE_WAITING) return null;
        return buildSnapshot(teamACount, teamBCount, true);
    }

    private WorldSnapshot buildSnapshot(byte teamACount, byte teamBCount, boolean animationOnly) {
        WorldSnapshot snap = new WorldSnapshot();
        snap.tick = tick;
        snap.battleEpoch = battleEpoch;
        snap.combatTime = combatTime;
        snap.battleState = battleState;
        snap.animationOnly = animationOnly;
        snap.teamACount = teamACount;
        snap.teamBCount = teamBCount;
        if (engine == null) return snap;

        for (FleetRoster.ShipSpecEntry spec : roster.ships) {
            ShipAPI ship = shipsById.get(spec.shipId);
            if (ship == null) continue;

            collectShipAnimation(snap, spec.shipId, spec.teamId, ship, 0, "");
            if (!animationOnly) collectArmorDeltas(spec.shipId, ship, snap.armorDeltas);
        }

        for (Map.Entry<Integer, ShipAPI> entry : modulesById.entrySet()) {
            int id = entry.getKey();
            ShipAPI module = entry.getValue();
            FleetRoster.ShipSpecEntry parentSpec = roster.getByShipId(ModuleSlots.parentId(id));
            if (parentSpec == null) continue;
            int team = parentSpec.teamId;
            collectShipAnimation(snap, id, team, module, 0, "");
            if (!animationOnly) collectArmorDeltas(id, module, snap.armorDeltas);
        }
        if (!publishedFighters.equals(fightersById.keySet())) {
            snap.fighterRosterChanged = true;
            for (int id : publishedFighters) if (!fightersById.containsKey(id)) lastAnimationState.remove(id);
            publishedFighters.clear();
            publishedFighters.addAll(fightersById.keySet());
        }
        for (Map.Entry<Integer, ShipAPI> entry : fightersById.entrySet()) {
            ShipAPI fighter = entry.getValue();
            if (fighter.getWing() == null) continue;
            Integer carrier = idsByShip.get(fighter.getWing().getSourceShip());
            if (carrier == null) continue;
            collectShipAnimation(snap, entry.getKey(), fighter.getOwner(), fighter, carrier, fighter.getWing().getSpec().getVariantId());
        }
        if (!animationOnly) collectProjectilePoses(snap);
        snap.endedProjectiles.addAll(endedProjectiles);
        endedProjectiles.clear();
        snap.projSpawns.addAll(pendingProjSpawns);
        pendingProjSpawns.clear();
        snap.damageEvents.addAll(pendingDamageEvents);
        pendingDamageEvents.clear();
        snap.explosions.addAll(pendingExplosions);
        pendingExplosions.clear();
        List<WorldSnapshot.NoticeEvent> batch = pendingNotices.subList(0, Math.min(16, pendingNotices.size()));
        snap.notices.addAll(batch);
        batch.clear();

        snap.missilesComplete = !animationOnly || missileRosterChanged;
        collectMissileStates(snap);
        missileRosterChanged = false;
        if (animationOnly && snap.missiles.isEmpty() && !snap.missilesComplete && !snap.fighterRosterChanged && snap.ships.isEmpty()
                && snap.projSpawns.isEmpty() && snap.endedProjectiles.isEmpty() && snap.damageEvents.isEmpty()
                && snap.explosions.isEmpty() && snap.notices.isEmpty()) return null;
        publishedCombatEvents += snap.combatEventCount();
        return snap;
    }

    private void collectProjectilePoses(WorldSnapshot snap) {
        int stride = Math.max(1, config.tickRate / 5);
        for (Map.Entry<DamagingProjectileAPI, Integer> tracked : trackedProjIds.entrySet()) {
            int id = tracked.getValue();
            if (id <= 0 || (tick + (long) id) / stride == (lastProjectileSampleTick + (long) id) / stride) continue;
            DamagingProjectileAPI shot = tracked.getKey();
            if (shot.getSpawnType() == ProjectileSpawnType.BALLISTIC_AS_BEAM) continue;
            WorldSnapshot.ProjectilePose pose = new WorldSnapshot.ProjectilePose();
            pose.projId = id;
            pose.x = shot.getLocation().x;
            pose.y = shot.getLocation().y;
            pose.vx = shot.getVelocity().x;
            pose.vy = shot.getVelocity().y;
            pose.facing = shot.getFacing();
            snap.projectilePoses.add(pose);
        }
        lastProjectileSampleTick = tick;
    }

    private void collectMissileStates(WorldSnapshot snap) {
        for (MissileAPI m : activeMissiles.keySet()) {
            TrackedMissileInfo info = activeMissiles.get(m);
            if ((m.isExpired() || m.didDamage()) && info.bornTick != tick) continue;
            Integer mId = trackedMissileIds.get(m);
            if (mId == null) {
                mId = nextMissileId++;
                trackedMissileIds.put(m, mId);
            }
            int guidanceTarget = 0;
            byte mf = 0;
            if (m.isFizzling() || m.isFading()) mf |= WorldSnapshot.MISSILE_FIZZLING;
            ShipEngineControllerAPI controller = m.getEngineController();
            if (controller != null && (controller.isFlamedOut() || controller.isFlamingOut())) mf |= WorldSnapshot.MISSILE_FLAMED_OUT;
            if (controller != null) {
                if (controller.isAccelerating()) mf |= WorldSnapshot.MISSILE_THRUST;
                if (controller.isTurningLeft()) mf |= WorldSnapshot.MISSILE_TURN_LEFT;
                if (controller.isTurningRight()) mf |= WorldSnapshot.MISSILE_TURN_RIGHT;
            }
            MissileAIPlugin ai = m.getUnwrappedMissileAI();
            if (!(ai instanceof GuidedMissileAI)) ai = m.getMissileAI();
            if (m.isGuided() || ai instanceof GuidedMissileAI) mf |= WorldSnapshot.MISSILE_GUIDED;
            if (ai instanceof GuidedMissileAI) {
                CombatEntityAPI target = ((GuidedMissileAI) ai).getTarget();
                Integer id = target instanceof MissileAPI ? trackedMissileIds.get(target) : idsByShip.get(target);
                if (id != null) guidanceTarget = target instanceof MissileAPI ? -id : id;
            }
            if (m.isFromMissile()) mf |= WorldSnapshot.MISSILE_SUBMUNITION;
            if (!snap.missilesComplete && info != null && info.publishedFlags == (mf & 0xff)
                    && info.publishedTarget == guidanceTarget) continue;
            if (info != null) {
                info.publishedFlags = mf & 0xff;
                info.publishedTarget = guidanceTarget;
                if (info.bornTick == tick) mf |= WorldSnapshot.MISSILE_LAUNCHED;
            }
            ShipAPI src = m.getSource();
            Integer srcId = (src != null) ? idsByShip.get(src) : null;
            int wIdx = (src != null && m.getWeapon() != null) ? src.getAllWeapons().indexOf(m.getWeapon()) : -1;

            WorldSnapshot.MissileState ms = new WorldSnapshot.MissileState();
            ms.missileId = mId;
            ms.muzzle = (short) info.muzzle;
            ms.flightTime = m.getFlightTime();
            ms.fizzleTime = m.getTimeSinceFizzling();
            ms.alpha = m.getCurrentBaseAlpha();
            ms.sourceShipId = (srcId != null) ? srcId : 0;
            ms.weaponIndex = (byte) (wIdx >= 0 && wIdx < 255 ? wIdx : -1);
            ms.projectileSpecId = m.getProjectileSpecId();
            ms.weaponSpecId = m.getWeaponSpec() == null ? "" : m.getWeaponSpec().getWeaponId();
            ms.teamId = (byte) m.getOwner();
            Vector2f position = m.getLocation();
            if (info.bornTick == tick && (m.didDamage() || !engine.isEntityInPlay(m)) && m.getSpawnLocation() != null)
                position = m.getSpawnLocation();
            ms.x = position.x;
            ms.y = position.y;
            ms.vx = m.getVelocity().x;
            ms.vy = m.getVelocity().y;
            ms.facing = m.getFacing();
            ms.angularVelocity = m.getAngularVelocity();
            ms.guidanceTarget = guidanceTarget;
            ms.flags = mf;
            snap.missiles.add(ms);
        }

    }

    private static byte shipFlags(ShipAPI ship, boolean alive, ShieldAPI shield, FluxTrackerAPI flux,
                                  ShipSystemAPI sys, ShipEngineControllerAPI eng) {
        byte f = 0;
        if (alive) {
            f |= WorldSnapshot.SHIP_ALIVE;
            if (ship.isHulk()) f |= WorldSnapshot.SHIP_HULK;
            if (shield != null && shield.isOn()) f |= WorldSnapshot.SHIP_SHIELD_ON;
            if (flux != null && flux.isOverloaded()) f |= WorldSnapshot.SHIP_OVERLOADED;
            if (flux != null && flux.isVenting()) f |= WorldSnapshot.SHIP_VENTING;
            if (ship.isPhased()) f |= WorldSnapshot.SHIP_PHASED;
            if (sys != null && sys.isActive()) f |= WorldSnapshot.SHIP_SYSTEM_ACTIVE;
            if (eng != null && eng.isFlamedOut()) f |= WorldSnapshot.SHIP_FLAMED_OUT;
        } else {
            f |= WorldSnapshot.SHIP_HULK;
        }
        return f;
    }

    private static short engineMask(boolean alive, ShipEngineControllerAPI eng) {
        short em = 0;
        if (alive && eng != null) {
            if (eng.isAccelerating())          em |= PlayerInputFrame.CMD_ACCELERATE;
            if (eng.isAcceleratingBackwards()) em |= PlayerInputFrame.CMD_ACCELERATE_BACKWARDS;
            if (eng.isDecelerating())          em |= PlayerInputFrame.CMD_DECELERATE;
            if (eng.isTurningLeft())           em |= PlayerInputFrame.CMD_TURN_LEFT;
            if (eng.isTurningRight())          em |= PlayerInputFrame.CMD_TURN_RIGHT;
            if (eng.isStrafingLeft())          em |= PlayerInputFrame.CMD_STRAFE_LEFT;
            if (eng.isStrafingRight())         em |= PlayerInputFrame.CMD_STRAFE_RIGHT;
        }
        return em;
    }

    private static short weaponAnimationFrame(WeaponAPI weapon) {
        com.fs.starfarer.api.AnimationAPI animation = weapon.getAnimation();
        return animation != null && animation.getNumFrames() > 1
                ? (short) Math.min(Short.MAX_VALUE, animation.getFrame()) : -1;
    }

    private static byte weaponFlags(WeaponAPI w) {
        byte wf = 0;
        if (w.isFiring()) wf |= WorldSnapshot.WPN_FIRING;
        if (w.isDisabled()) wf |= WorldSnapshot.WPN_DISABLED;
        if (w.isBeam()) wf |= WorldSnapshot.WPN_IS_BEAM;
        return wf;
    }

    private boolean animationChanged(ShipAPI ship, WorldSnapshot.ShipState previous, byte[] damage, int systemTarget) {
        if (previous == null || previous.systemTargetId != systemTarget || !java.util.Arrays.equals(previous.engineDamage, damage)) return true;
        boolean alive = isShipOperationallyAlive(ship);
        ShipSystemAPI system = ship.getSystem(), cloak = ship.getPhaseCloak();
        ShipEngineControllerAPI engines = ship.getEngineController();
        if (previous.flags != shipFlags(ship, alive, ship.getShield(), ship.getFluxTracker(), system, engines)
                || previous.engineMask != engineMask(alive, engines)
                || previous.systemState != (system == null || system.getState() == null ? 0 : system.getState().ordinal())
                || previous.cloakState != (cloak == null || cloak.getState() == null ? -1 : cloak.getState().ordinal())) return true;
        List<WeaponAPI> weapons = ship.getAllWeapons();
        if (weapons.size() != previous.weapons.size()) return true;
        for (int i = 0; i < weapons.size(); i++) {
            WeaponAPI weapon = weapons.get(i);
            WorldSnapshot.WeaponState last = previous.weapons.get(i);
            if (weaponFlags(weapon) != last.flags || weaponAnimationFrame(weapon) != last.animationFrame || !last.intercepts.isEmpty()) return true;
            if (weapon.isBeam()) {
                for (BeamAPI beam : weapon.getBeams()) if (beam.getDamageTarget() instanceof MissileAPI) return true;
            }
        }
        return false;
    }

    private void collectShipAnimation(WorldSnapshot snap, int id, int team, ShipAPI ship, int carrier, String variant) {
        TargetMotionHistory history = aimHistories.get(id);
        if (history == null) {
            history = new TargetMotionHistory();
            aimHistories.put(id, history);
        }
        history.record(tick, ship, config.tickRate);
        byte[] damage = EngineDamage.capture(ship.getEngineController());
        ShipAPI target = TargetedSystems.activeTarget(engine, ship);
        int systemTarget = target == null ? 0 : idsByShip.getOrDefault(target, 0);
        WorldSnapshot.ShipState previous = lastAnimationState.get(id);
        if (systemTarget == 0 && previous != null && ship.getSystem() != null && ship.getSystem().isChargedown()) {
            systemTarget = previous.systemTargetId;
        }
        if (snap.animationOnly && (carrier == 0 || !snap.fighterRosterChanged)
                && !animationChanged(ship, previous, damage, systemTarget)) return;
        WorldSnapshot.ShipState state = shipState(id, team, ship);
        state.engineDamage = damage;
        state.systemTargetId = systemTarget;
        state.carrierId = carrier;
        state.fighterVariant = variant;
        lastAnimationState.put(id, state);
        snap.ships.add(state);
    }

    private WorldSnapshot.ShipState shipState(int shipId, int team, ShipAPI ship) {
        WorldSnapshot.ShipState st = new WorldSnapshot.ShipState();
        st.shipId = shipId;
        st.teamId = (byte) team;
        ShipSystemAPI cloak = ship.getPhaseCloak();
        if (cloak != null && cloak.getState() != null) {
            st.cloakState = (byte) cloak.getState().ordinal();
            st.cloakEffect = cloak.getEffectLevel();
            st.cloakCooldown = cloak.getCooldownRemaining();
        }

        boolean alive = isShipOperationallyAlive(ship);
        String pilot = alive ? activePilotNameByShipId.get(shipId) : null;
        if (pilot != null && !pilot.isEmpty()) {
            st.pilotType = WorldSnapshot.PILOT_SELF;
            st.pilotName = pilot;
        } else {
            st.pilotType = WorldSnapshot.PILOT_AI;
            st.pilotName = "";
        }

        ShieldAPI shield = ship.getShield();
        FluxTrackerAPI flux = ship.getFluxTracker();
        ShipSystemAPI sys = ship.getSystem();
        ShipEngineControllerAPI eng = ship.getEngineController();
        st.retreated = retreatedShips.contains(ship) || (ship.getParentStation() != null && retreatedShips.contains(ship.getParentStation()));
        st.flags = shipFlags(ship, alive, shield, flux, sys, eng);

        st.x = ship.getLocation().x;
        st.y = ship.getLocation().y;
        st.vx = ship.getVelocity().x;
        st.vy = ship.getVelocity().y;
        st.facing = ship.getFacing();
        st.angVel = ship.getAngularVelocity();

        st.hp = alive ? ship.getHitpoints() : 0f;
        st.maxHp = ship.getMaxHitpoints();
        st.currentCR = ship.getCurrentCR();
        if (flux != null) {
            st.currFlux = flux.getCurrFlux();
            st.hardFlux = flux.getHardFlux();
            st.maxFlux = flux.getMaxFlux();
        }
        if (shield != null) {
            st.shieldFacing = shield.getFacing();
            st.shieldArc = alive ? shield.getActiveArc() : 0f;
        }
        if (sys != null) {
            st.systemState = (byte) (sys.getState() != null ? sys.getState().ordinal() : 0);
            st.systemEffectLevel = alive ? sys.getEffectLevel() : 0f;
            float active = sys.getChargeActiveDur();
            if (sys.isStateActive() && active > 0f && sys instanceof com.fs.starfarer.combat.systems.F nativeSystem) {
                float up = sys.getChargeUpDur();
                st.systemActiveProgress = Math.max(0f, Math.min(1f, (nativeSystem.getDisplayedChargeLevel() * (up + active) - up) / active));
            }
            st.systemAmmo = (short) sys.getAmmo();
            st.systemCooldown = sys.getCooldownRemaining();
        }

        st.engineMask = engineMask(alive, eng);

        List<WeaponAPI> weapons = ship.getAllWeapons();
        for (WeaponAPI w : weapons) {
            WorldSnapshot.WeaponState ws = new WorldSnapshot.WeaponState();
            ws.currAngle = w.getCurrAngle();
            ws.cooldownRemaining = w.getCooldownRemaining();
            ws.flags = weaponFlags(w);
            ws.animationFrame = weaponAnimationFrame(w);
            if (w.isBeam()) {
                List<BeamAPI> rays = w.getBeams();
                for (int ray = 0; ray < Math.min(rays.size(), NetProtocol.MAX_BEAM_RAYS); ray++) {
                    BeamAPI beam = rays.get(ray);
                    if (!(beam.getDamageTarget() instanceof MissileAPI)) continue;
                    if (ws.intercepts.isEmpty()) ws.intercepts = new ArrayList<>();
                    Vector2f end = beam.getTo();
                    ws.intercepts.add(new WorldSnapshot.BeamContact(ray, end.x, end.y));
                }
            }
            ws.ammo = (short) Math.min(Short.MAX_VALUE, Math.max(0, w.getAmmo()));
            st.weapons.add(ws);
        }

        return st;
    }

    private void onServerDamageApplied(Object source, CombatEntityAPI target, ApplyDamageResultAPI result) {
        if (result == null || !(target instanceof ShipAPI)) return;
        ShipAPI targetShip = (ShipAPI) target;
        Integer targetId = idsByShip.get(targetShip);
        if (targetId == null) return;

        int sourceId = 0;
        if (source instanceof ShipAPI) {
            Integer sid = idsByShip.get((ShipAPI) source);
            if (sid != null) sourceId = sid;
        } else if (source instanceof DamagingProjectileAPI) {
            ShipAPI srcShip = ((DamagingProjectileAPI) source).getSource();
            if (srcShip != null) {
                Integer sid = idsByShip.get(srcShip);
                if (sid != null) sourceId = sid;
            }
        } else if (source instanceof BeamAPI) {
            ShipAPI srcShip = ((BeamAPI) source).getSource();
            if (srcShip != null) {
                Integer sid = idsByShip.get(srcShip);
                if (sid != null) sourceId = sid;
            }
        }

        Vector2f hitPt = lastHitPointByShip.remove(targetShip);
        if (hitPt == null && source instanceof DamagingProjectileAPI) {
            hitPt = ((DamagingProjectileAPI) source).getLocation();
        } else if (hitPt == null && source instanceof BeamAPI) {
            hitPt = ((BeamAPI) source).getRayEndPrevFrame();
        }
        float hx = (hitPt != null) ? hitPt.x : targetShip.getLocation().x;
        float hy = (hitPt != null) ? hitPt.y : targetShip.getLocation().y;

        float dmgShield = result.getDamageToShields();
        float dmgArmor = result.getTotalDamageToArmor();
        float dmgHull = result.getDamageToHull();
        float dmgEmp = result.getEmpDamage();

        double facing = Math.toRadians(targetShip.getFacing());
        float cos = (float) Math.cos(facing), sin = (float) Math.sin(facing);
        float dx = hx - targetShip.getLocation().x, dy = hy - targetShip.getLocation().y;
        float hullX = dx * cos + dy * sin, hullY = -dx * sin + dy * cos;
        if (dmgShield > 0f && Float.isFinite(dmgShield)) {
            addDamageEvent(targetId, sourceId, hx, hy, hullX, hullY, dmgShield, WorldSnapshot.DMG_SHIELD);
        }
        if (dmgArmor > 0f && Float.isFinite(dmgArmor)) {
            addDamageEvent(targetId, sourceId, hx, hy, hullX, hullY, dmgArmor, WorldSnapshot.DMG_ARMOR);
        }
        if (dmgHull > 0f && Float.isFinite(dmgHull)) {
            addDamageEvent(targetId, sourceId, hx, hy, hullX, hullY, dmgHull, WorldSnapshot.DMG_HULL);
        }
        if (dmgEmp > 0f && Float.isFinite(dmgEmp)) {
            addDamageEvent(targetId, sourceId, hx, hy, hullX, hullY, dmgEmp, WorldSnapshot.DMG_EMP);
        }
    }

    private void addDamageEvent(int targetId, int sourceId, float x, float y, float hullX, float hullY, float amount, byte hitType) {
        WorldSnapshot.DamageEvent ev = new WorldSnapshot.DamageEvent();
        ev.eventId = nextEventId++;
        ev.targetShipId = targetId;
        ev.sourceShipId = sourceId;
        ev.x = x;
        ev.y = y;
        ev.amount = amount;
        ev.hullX = hullX;
        ev.hullY = hullY;
        ev.hitType = hitType;
        pendingDamageEvents.add(ev);
    }

    private float[][] unpublishedArmorGrid(ShipAPI ship) {
        ArmorGridAPI ag = ship.getArmorGrid();
        if (ag == null || ag.getGrid() == null) return new float[0][0];
        float[][] g = ag.getGrid();
        float[][] copy = new float[g.length][];
        for (int x = 0; x < g.length; x++) {
            copy[x] = new float[g[x].length];
            java.util.Arrays.fill(copy[x], Float.NEGATIVE_INFINITY);
        }
        return copy;
    }

    private void collectArmorDeltas(int shipId, ShipAPI ship, List<WorldSnapshot.ArmorDelta> out) {
        ArmorGridAPI ag = ship.getArmorGrid();
        float[][] prev = prevArmorByShipId.get(shipId);
        if (ag == null || prev == null) return;
        float[][] curr = ag.getGrid();
        if (curr == null || curr.length != prev.length) return;
        float maximum = ag.getMaxArmorInCell();

        for (int x = 0; x < curr.length; x++) {
            for (int y = 0; y < curr[x].length; y++) {
                float c = curr[x][y];
                float last = prev[x][y];
                boolean boundary = c == 0f || c == maximum || last == 0f || last == maximum;
                if (c != last && (boundary || Math.abs(c - last) > 1.5f)) {
                    if (out.size() >= 64 && last == Float.NEGATIVE_INFINITY) continue;
                    WorldSnapshot.ArmorDelta d = new WorldSnapshot.ArmorDelta();
                    d.shipId = shipId;
                    d.cellX = (byte) x;
                    d.cellY = (byte) y;
                    d.value = c;
                    out.add(d);
                    prev[x][y] = c;
                }
            }
        }
    }

    public synchronized String getStatusSummary() {
        StringBuilder sb = new StringBuilder();
        sb.append("Epoch=#").append(battleEpoch)
          .append(" State=").append(stateName(battleState))
          .append(" Tick=").append(tick)
          .append(" Time=").append(String.format("%.1fs", combatTime))
          .append(" Events=").append(publishedCombatEvents)
          .append(" Projs=").append(engine != null ? engine.getProjectiles().size() : 0)
          .append(" Missiles=").append(engine != null ? engine.getMissiles().size() : 0)
          .append(" TacA=v").append(teamTacticalVersion[0]).append("(").append(teamTactical[0].assignments.size()).append(")")
          .append(" TacB=v").append(teamTacticalVersion[1]).append("(").append(teamTactical[1].assignments.size()).append(")")
          .append("\n");
        for (FleetRoster.ShipSpecEntry e : roster.ships) {
            ShipAPI s = shipsById.get(e.shipId);
            if (s == null) continue;
            String pilot = activePilotNameByShipId.get(e.shipId);
            boolean serverAi = Boolean.TRUE.equals(usingVanillaAiByShipId.get(e.shipId));
            sb.append(String.format("  [%d] %-16s (Team %s) pilot=%-10s ai=%-6s pos=(%6.0f,%6.0f) hp=%5.0f/%5.0f flux=%5.0f/%5.0f %s\n",
                    e.shipId, e.shipName, e.teamId == 0 ? "A" : "B",
                    pilot != null ? pilot : "AI",
                    serverAi ? "SERVER" : "HUMAN",
                    s.getLocation().x, s.getLocation().y,
                    s.getHitpoints(), s.getMaxHitpoints(),
                    s.getFluxTracker().getCurrFlux(), s.getFluxTracker().getMaxFlux(),
                    isShipOperationallyAlive(s) ? "ALIVE" : "DESTROYED"));
        }
        return sb.toString();
    }

    public int getBattleEpoch() { return battleEpoch; }
    public byte getBattleState() { return battleState; }

    public synchronized int findAvailableCampaignShip(Set<Integer> excludedShipIds) {
        return findAvailableCampaignShip(excludedShipIds, null);
    }

    public synchronized int findAvailableCampaignShip(Set<Integer> excludedShipIds, String preferredPlayerName) {
        int fallbackFlagship = -1;
        int fallbackOther = -1;
        for (FleetRoster.ShipSpecEntry spec : roster.ships) {
            if (spec.teamId != 0) continue;
            if (excludedShipIds != null && excludedShipIds.contains(spec.shipId)) continue;
            ShipAPI ship = shipsById.get(spec.shipId);
            if (!isShipOperationallyAlive(ship)) continue;
            boolean isFlag = false;
            if (roster.campaignBundle != null) {
                for (CampaignBattleBundle.MemberData md : roster.campaignBundle.members) {
                    if (md.shipId == spec.shipId) {
                        isFlag = md.flagship;
                        break;
                    }
                }
            }
            if (isFlag && fallbackFlagship < 0) {
                fallbackFlagship = spec.shipId;
            } else if (fallbackOther < 0) {
                fallbackOther = spec.shipId;
            }
        }
        return fallbackFlagship > 0 ? fallbackFlagship : fallbackOther;
    }

    public synchronized ShadowCampaignState.BattleResultData captureBattleResult(int encounterId) {
        ShadowCampaignState.BattleResultData res = new ShadowCampaignState.BattleResultData();
        res.encounterId = encounterId;
        res.combatTime = combatTime;
        if (battleState == WorldSnapshot.STATE_TEAM_A_WIN) {
            res.winnerSide = ShadowCampaignState.WINNER_TEAM_A;
        } else if (battleState == WorldSnapshot.STATE_TEAM_B_WIN) {
            res.winnerSide = ShadowCampaignState.WINNER_TEAM_B;
        } else if (battleState == WorldSnapshot.STATE_DRAW) {
            res.winnerSide = ShadowCampaignState.WINNER_DRAW;
        } else {
            res.winnerSide = ShadowCampaignState.WINNER_ABORTED;
        }
        for (FleetRoster.ShipSpecEntry spec : roster.ships) {
            ShadowCampaignState.ShipResultEntry entry = new ShadowCampaignState.ShipResultEntry();
            entry.shipId = spec.shipId;
            entry.teamId = (byte) spec.teamId;
            entry.memberId = spec.memberId != null ? spec.memberId : "";
            ShipAPI s = shipsById.get(spec.shipId);
            if (s == null) {
                entry.outcome = ShadowCampaignState.OUTCOME_DESTROYED;
                entry.hullFraction = 0f;
                entry.cr = 0f;
            } else if (retreatedShips.contains(s)) {
                entry.outcome = ShadowCampaignState.OUTCOME_RETREATED;
                float maxHp = Math.max(1f, s.getMaxHitpoints());
                entry.hullFraction = Math.max(0.01f, Math.min(1f, s.getHitpoints() / maxHp));
                entry.cr = Math.max(0f, Math.min(1f, s.getCurrentCR()));
            } else if (!isShipOperationallyAlive(s)) {
                entry.outcome = ShadowCampaignState.OUTCOME_DESTROYED;
                entry.hullFraction = 0f;
                entry.cr = 0f;
            } else {
                entry.outcome = ShadowCampaignState.OUTCOME_SURVIVED;
                float maxHp = Math.max(1f, s.getMaxHitpoints());
                entry.hullFraction = Math.max(0.01f, Math.min(1f, s.getHitpoints() / maxHp));
                entry.cr = Math.max(0f, Math.min(1f, s.getCurrentCR()));
            }
            res.ships.add(entry);
        }
        return res;
    }

    public static String stateName(byte state) {
        switch (state) {
            case WorldSnapshot.STATE_WAITING:    return "WAITING_FOR_PLAYERS";
            case WorldSnapshot.STATE_FIGHTING:   return "FIGHTING";
            case WorldSnapshot.STATE_TEAM_A_WIN: return "TEAM_A_WIN";
            case WorldSnapshot.STATE_TEAM_B_WIN: return "TEAM_B_WIN";
            case WorldSnapshot.STATE_DRAW:       return "DRAW";
            default:                             return "UNKNOWN(" + state + ")";
        }
    }
}
