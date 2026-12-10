package ssmp.protocol;

import java.util.ArrayList;
import java.util.List;

public final class WorldSnapshot {
    public static final byte STATE_WAITING    = 0;
    public static final byte STATE_FIGHTING   = 1;
    public static final byte STATE_TEAM_A_WIN = 2;
    public static final byte STATE_TEAM_B_WIN = 3;
    public static final byte STATE_DRAW       = 4;

    public static final byte SHIP_ALIVE         = (byte) (1 << 0);
    public static final byte SHIP_HULK          = (byte) (1 << 1);
    public static final byte SHIP_SHIELD_ON     = (byte) (1 << 2);
    public static final byte SHIP_OVERLOADED    = (byte) (1 << 3);
    public static final byte SHIP_VENTING       = (byte) (1 << 4);
    public static final byte SHIP_PHASED        = (byte) (1 << 5);
    public static final byte SHIP_SYSTEM_ACTIVE = (byte) (1 << 6);
    public static final byte SHIP_FLAMED_OUT    = (byte) (1 << 7);

    public static final byte WPN_FIRING   = (byte) (1 << 0);
    public static final byte WPN_DISABLED = (byte) (1 << 1);
    public static final byte WPN_IS_BEAM  = (byte) (1 << 2);

    public static final byte PILOT_AI           = 0;
    public static final byte PILOT_SELF         = 1;
    public static final byte PILOT_ALLY_PLAYER  = 2;
    public static final byte PILOT_ENEMY_PLAYER = 3;

    public static final byte DMG_SHIELD = 0;
    public static final byte DMG_ARMOR  = 1;
    public static final byte DMG_HULL   = 2;
    public static final byte DMG_EMP    = 3;

    public static final byte MISSILE_FIZZLING    = (byte) (1 << 0);
    public static final byte MISSILE_FLAMED_OUT  = (byte) (1 << 1);
    public static final byte MISSILE_SUBMUNITION = (byte) (1 << 2);

    public static final byte MISSILE_GUIDED = 1 << 3;
    public static final byte MISSILE_THRUST = 1 << 4;
    public static final byte MISSILE_TURN_LEFT = 1 << 5;
    public static final byte MISSILE_TURN_RIGHT = 1 << 6;
    public static final byte MISSILE_LAUNCHED = (byte) (1 << 7);

    public static final byte EXPLOSION_MISSILE_HIT = 0;
    public static final byte EXPLOSION_MISSILE_PD  = 1;
    public static final byte EXPLOSION_GENERIC     = 2;
    public static final byte EXPLOSION_MIRV_SPLIT  = 3;
    public static final byte EXPLOSION_FIGHTER = 4;

    public int tick;
    public int battleEpoch;
    public float combatTime;
    public byte battleState;
    public int controlledShipId;
    public int lastProcessedInputSeq;
    public int tacticalAck;
    public byte teamACount;
    public byte teamBCount;
    public boolean initialState;
    public boolean forcePositionReset;
    public boolean moreParts;
    public boolean animationOnly;
    public boolean fighterRosterChanged;
    public boolean missilesComplete = true;
    public long sampleTimeNs;
    public TacticalState teamTactical = new TacticalState();

    public final List<ShipState> ships = new ArrayList<ShipState>();
    public final List<ProjSpawnEvent> projSpawns = new ArrayList<ProjSpawnEvent>();
    public final List<ProjectilePose> projectilePoses = new ArrayList<>();
    public final List<Integer> endedProjectiles = new ArrayList<>();
    public final List<MissileState> missiles = new ArrayList<MissileState>();
    public final List<ArmorDelta> armorDeltas = new ArrayList<ArmorDelta>();
    public final List<DamageEvent> damageEvents = new ArrayList<DamageEvent>();
    public final List<ExplosionEvent> explosions = new ArrayList<ExplosionEvent>();
    public final List<NoticeEvent> notices = new ArrayList<NoticeEvent>();

    public static int combatEventCount(List<ProjSpawnEvent> launches, List<DamageEvent> hits,
                                       List<ExplosionEvent> blasts, List<Integer> ends) {
        int count = hits.size() + blasts.size() + ends.size();
        for (ProjSpawnEvent shot : launches) if (!shot.inFlight) count++;
        return count;
    }

    public int missileLaunchCount() {
        int count = 0;
        for (MissileState m : missiles) if ((m.flags & MISSILE_LAUNCHED) != 0) count++;
        return count;
    }

    public int combatEventCount() {
        return combatEventCount(projSpawns, damageEvents, explosions, endedProjectiles) + missileLaunchCount();
    }

    private static <T> void movePrefix(List<T> source, List<T> target) {
        if (source.size() <= 48) return;
        List<T> part = source.subList(0, 48);
        target.addAll(part);
        part.clear();
    }

    private static <T> void moveHalf(List<T> from, List<T> to) {
        List<T> prefix = from.subList(0, (from.size() + 1) / 2);
        to.addAll(prefix);
        prefix.clear();
    }

    private WorldSnapshot continuation() {
        WorldSnapshot part = new WorldSnapshot();
        part.battleEpoch = battleEpoch;
        part.tick = tick;
        part.animationOnly = animationOnly;
        part.fighterRosterChanged = fighterRosterChanged;
        part.moreParts = true;
        part.missilesComplete = false;
        return part;
    }

    private void appendTransportPart(List<WorldSnapshot> parts) {
        int reserved = moreParts ? 0 : TacticalState.MAX_BYTES;
        while (NetProtocol.snapshotSize(this, null) + reserved > NetProtocol.MAX_PACKET_SIZE) {
            WorldSnapshot prefix = continuation();
            if (!ships.isEmpty()) moveHalf(ships, prefix.ships);
            else if (!projSpawns.isEmpty()) moveHalf(projSpawns, prefix.projSpawns);
            else if (!missiles.isEmpty()) moveHalf(missiles, prefix.missiles);
            else throw new IllegalStateException("Snapshot exceeds the transport limit");
            prefix.appendTransportPart(parts);
        }
        parts.add(this);
    }

    public List<WorldSnapshot> splitForTransport() {
        List<WorldSnapshot> parts = new ArrayList<>();
        while (ships.size() > 48 || projSpawns.size() > 48 || endedProjectiles.size() > 48 || projectilePoses.size() > 48 || missiles.size() > 48 || armorDeltas.size() > 48 || damageEvents.size() > 48 || explosions.size() > 48) {
            WorldSnapshot part = continuation();
            movePrefix(ships, part.ships);
            movePrefix(projSpawns, part.projSpawns);
            movePrefix(projectilePoses, part.projectilePoses);
            movePrefix(endedProjectiles, part.endedProjectiles);
            movePrefix(missiles, part.missiles);
            movePrefix(armorDeltas, part.armorDeltas);
            movePrefix(damageEvents, part.damageEvents);
            movePrefix(explosions, part.explosions);
            part.appendTransportPart(parts);
        }
        appendTransportPart(parts);
        return parts;
    }

    private static final byte[] NO_ENGINE_DAMAGE = new byte[0];

    public static final class ShipState {
        public int shipId;
        public int carrierId;
        public String fighterVariant = "";
        public byte teamId;
        public byte flags;
        public boolean retreated;
        public byte pilotType;
        public String pilotName = "";

        public float x, y;
        public float vx, vy;
        public float facing;
        public float angVel;

        public float hp, maxHp, currentCR;
        public float currFlux, hardFlux, maxFlux;
        public float shieldFacing, shieldArc;
        public byte cloakState = -1;
        public float cloakEffect;
        public float cloakCooldown;

        public byte systemState;
        public float systemEffectLevel;
        public float systemActiveProgress;
        public short systemAmmo;
        public float systemCooldown;
        public int systemTargetId;
        public byte[] engineDamage = NO_ENGINE_DAMAGE;

        public short engineMask;
        public final List<WeaponState> weapons = new ArrayList<WeaponState>();
    }

    public static final class WeaponState {
        public short animationFrame = -1;
        public List<BeamContact> intercepts = java.util.Collections.emptyList();
        public float cooldownRemaining;
        public float currAngle;
        public byte flags;
        public short ammo;
    }

    public static final class BeamContact {
        public final int ray;
        public final float x, y;

        public BeamContact(int ray, float x, float y) {
            this.ray = ray;
            this.x = x;
            this.y = y;
        }
    }

    public static final class ProjSpawnEvent {
        public int projId;
        public String childSpecId = "";
        public int sourceShipId;
        public byte weaponIndex;
        public float x, y;
        public float angle;
        public String weaponSpecId = "";
        public String projectileSpecId = "";
        public float shipVx, shipVy;
        public float vx, vy;
        public boolean inFlight;
    }

    public static final class ProjectilePose {
        public int projId;
        public float x, y, vx, vy, facing;
    }

    public static final class MissileState {
        public int missileId;
        public int guidanceTarget;
        public short muzzle = -1;
        public float flightTime, fizzleTime, alpha = 1f;
        public float angularVelocity;
        public String projectileSpecId = "";
        public String weaponSpecId = "";
        public int sourceShipId;
        public byte weaponIndex;
        public byte teamId;
        public float x, y;
        public float vx, vy;
        public float facing;
        public byte flags;
    }

    public static final class ArmorDelta {
        public int shipId;
        public byte cellX;
        public byte cellY;
        public float value;
    }

    public static final class DamageEvent {
        public int eventId;
        public int targetShipId;
        public int sourceShipId;
        public float x;
        public float y;
        public float amount;
        public float hullX, hullY;
        public byte hitType;
    }

    public static final class ExplosionEvent {
        public int eventId;
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float radius;
        public float duration;
        public byte r;
        public byte g;
        public byte b;
        public byte kind;
        public int missileId;
        public float facing;
    }

    public static final class NoticeEvent {
        public int eventId;
        public String text = "";
    }
}
