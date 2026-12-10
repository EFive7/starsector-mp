package ssmp.server;

import com.fs.starfarer.api.combat.ShieldAPI;
import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import java.util.List;
import java.util.ArrayDeque;
import org.lwjgl.util.vector.Vector2f;
import ssmp.protocol.NetProtocol;
import ssmp.combat.TargetedSystems;
import java.util.function.IntFunction;
import com.fs.starfarer.api.loading.WeaponGroupType;
import ssmp.protocol.PlayerInputFrame;

public final class ServerPlayerShipAI implements ShipAIPlugin {
    private final ShipAPI ship;
    private final ShipwideAIFlags flags = new ShipwideAIFlags();
    private final ShipAIConfig config = new ShipAIConfig();

    private volatile boolean waitingMode = true;
    private volatile PlayerInputFrame latestInput = null;
    private volatile ShipAPI resolvedTarget = null;
    private final IntFunction<ShipAPI> livingShip;
    private ArrayDeque<PlayerInputFrame.ActionPress> actions;
    private ArrayDeque<NetProtocol.FirePress> firePresses;
    private int acceptedAimTick;
    private float frontShieldToggleCooldown = 0f;
    private TargetMotionHistory aimHistory;
    private int simulationTick;
    private int simulationRate;

    void setAimHistory(int tick, int rate, TargetMotionHistory history) {
        simulationTick = tick;
        simulationRate = rate;
        aimHistory = history;
    }

    private boolean hasValidatedKinematics = false;
    private float targetX;
    private float targetY;
    private float targetVx;
    private float targetVy;
    private float targetFacing;
    private float targetAngVel;
    private float elapsedSinceKinematicsSec = 0f;

    public ServerPlayerShipAI(ShipAPI ship, IntFunction<ShipAPI> livingShip) {
        this.ship = ship;
        this.livingShip = livingShip;
    }

    public void setWaitingMode(boolean waiting) {
        this.waitingMode = waiting;
        this.actions = null;
        flags.unsetFlag(ShipwideAIFlags.AIFlags.TARGET_FOR_SHIP_SYSTEM);
        this.frontShieldToggleCooldown = 0f;
        if (waiting) {
            this.hasValidatedKinematics = false;
            this.firePresses = null;
            this.latestInput = null;
        }
    }

    static boolean serverOwnsMotion(ShipAPI ship) {
        return (ship.getFluxTracker() != null && ship.getFluxTracker().isOverloadedOrVenting())
                || (ship.getEngineController() != null && ship.getEngineController().isFlamedOut());
    }

    public void clearValidatedKinematics() {
        this.hasValidatedKinematics = false;
        this.elapsedSinceKinematicsSec = 0f;
    }

    public void setValidatedKinematics(float x, float y, float vx, float vy, float facing, float angVel) {
        this.hasValidatedKinematics = true;
        this.targetX = x;
        this.targetY = y;
        this.targetVx = vx;
        this.targetVy = vy;
        this.targetFacing = facing;
        this.targetAngVel = angVel;
        this.elapsedSinceKinematicsSec = 0f;
    }

    public void setHumanInput(PlayerInputFrame input, ShipAPI target, ArrayDeque<PlayerInputFrame.ActionPress> actionQueue, ArrayDeque<NetProtocol.FirePress> presses) {
        this.firePresses = presses;
        this.waitingMode = false;
        if (latestInput != input) acceptedAimTick = simulationTick;
        this.latestInput = input;
        this.resolvedTarget = target;
        this.actions = actionQueue;
    }

    @Override
    public void advance(float amount) {
        if (ship == null || !ship.isAlive() || ship.isHulk() || ship.getHitpoints() < 1.0f) return;

        if (waitingMode || latestInput == null) {
            ship.giveCommand(ShipCommand.DECELERATE, null, 0);
            ship.setHoldFireOneFrame(true);
            return;
        }

        if (serverOwnsMotion(ship)) clearValidatedKinematics();
        if (ship.getFluxTracker() != null && ship.getFluxTracker().isOverloaded()) {
            hasValidatedKinematics = false;
            if (actions != null) actions.clear();
            if (firePresses != null) firePresses.clear();
            ship.setHoldFireOneFrame(true);
            return;
        }

        PlayerInputFrame in = this.latestInput;

        ShieldAPI shield = ship.getShield();
        if (in.has(PlayerInputFrame.CMD_HAS_AIM)) {
            ship.getMouseTarget().set(in.mouseX, in.mouseY);
            if (shield != null && shield.getType() == ShieldAPI.ShieldType.OMNI) {
                ship.setShieldTargetOverride(in.mouseX, in.mouseY);
            }
        }
        if (resolvedTarget != null && resolvedTarget.isAlive()) {
            ship.setShipTarget(resolvedTarget);
        } else {
            ship.setShipTarget(null);
        }

        if (in.has(PlayerInputFrame.CMD_ACCELERATE))           ship.giveCommand(ShipCommand.ACCELERATE, null, 0);
        if (in.has(PlayerInputFrame.CMD_ACCELERATE_BACKWARDS)) ship.giveCommand(ShipCommand.ACCELERATE_BACKWARDS, null, 0);
        if (in.has(PlayerInputFrame.CMD_DECELERATE))           ship.giveCommand(ShipCommand.DECELERATE, null, 0);
        if (in.has(PlayerInputFrame.CMD_TURN_LEFT))            ship.giveCommand(ShipCommand.TURN_LEFT, null, 0);
        if (in.has(PlayerInputFrame.CMD_TURN_RIGHT))           ship.giveCommand(ShipCommand.TURN_RIGHT, null, 0);
        if (in.has(PlayerInputFrame.CMD_STRAFE_LEFT))          ship.giveCommand(ShipCommand.STRAFE_LEFT, null, 0);
        if (in.has(PlayerInputFrame.CMD_STRAFE_RIGHT))         ship.giveCommand(ShipCommand.STRAFE_RIGHT, null, 0);

        ShipSystemAPI sys = ship.getSystem();
        boolean systemPhased = ship.isPhased() || (sys != null && sys.isActive() && "displacer".equals(sys.getId()));

        if (hasValidatedKinematics && elapsedSinceKinematicsSec <= 0.28f && !systemPhased) {
            float extrapSec = Math.min(0.14f, elapsedSinceKinematicsSec);
            float predX = targetX + targetVx * extrapSec;
            float predY = targetY + targetVy * extrapSec;
            float predFacing = (targetFacing + targetAngVel * extrapSec + 360f) % 360f;
            elapsedSinceKinematicsSec += amount;

            float dx = predX - ship.getLocation().x;
            float dy = predY - ship.getLocation().y;
            Vector2f velocity = ship.getVelocity();
            float dvx = targetVx + dx * 4f - velocity.x;
            float dvy = targetVy + dy * 4f - velocity.y;
            float len = (float) Math.hypot(dvx, dvy);
            float maxDelta = Math.max(ship.getAcceleration(), ship.getDeceleration()) * amount;
            float scale = len > maxDelta && len > 0 ? maxDelta / len : 1f;
            velocity.translate(dvx * scale, dvy * scale);
            float turn = ship.getMaxTurnRate();
            float desired = Math.max(-turn, Math.min(turn, targetAngVel + shortestAngleDiff(ship.getFacing(), predFacing) * 4f));
            float step = ship.getTurnAcceleration() * amount;
            ship.setAngularVelocity(ship.getAngularVelocity() + Math.max(-step, Math.min(step, desired - ship.getAngularVelocity())));
        }

        if (frontShieldToggleCooldown > 0f) {
            frontShieldToggleCooldown -= amount;
        }
        boolean shieldAllowedBySys = (sys == null || !sys.isActive() || sys.getSpecAPI() == null || sys.getSpecAPI().isShieldAllowed());
        if (shield != null && shield.getType() != ShieldAPI.ShieldType.NONE && shield.getType() != ShieldAPI.ShieldType.PHASE) {
            boolean wantShield = in.has(PlayerInputFrame.CMD_SHIELD_DESIRED_ON);
            if (shield.isOn()) {
                frontShieldToggleCooldown = 0f;
            }
            if (!wantShield) {
                if (shield.isOn()) {
                    shield.toggleOff();
                }
            } else if (!ship.getFluxTracker().isOverloadedOrVenting() && !ship.isPhased() && shieldAllowedBySys) {
                if (shield.isOff() && shield.getActiveArc() <= 1f && frontShieldToggleCooldown <= 0f) {
                    ship.giveCommand(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK, null, 0);
                    frontShieldToggleCooldown = 0.08f;
                }
            }
        } else if (ship.getPhaseCloak() != null) {
            boolean wantPhase = in.has(PlayerInputFrame.CMD_SHIELD_DESIRED_ON);
            if (wantPhase != ship.isPhased() && !ship.getFluxTracker().isOverloadedOrVenting()) {
                ship.giveCommand(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK, null, 0);
            }
        }

        List<WeaponGroupAPI> groups = ship.getWeaponGroupsCopy();
        NetProtocol.FirePress press = firePresses == null ? null : firePresses.pollFirst();
        if (press != null && (press.shipId != in.clientShipId || press.battleEpoch != in.battleEpoch)) press = null;
        int selGroup = press == null ? in.selectedGroup & 0xff : press.group;
        if (selGroup >= 0 && selGroup < groups.size()) {
            ship.giveCommand(ShipCommand.SELECT_GROUP, null, selGroup);
        }
        boolean manualFiring = !in.has(PlayerInputFrame.CMD_HOLD_FIRE) && (in.has(PlayerInputFrame.CMD_FIRE) || press != null);
        for (int i = 0; i < groups.size() && i < 8; i++) {
            boolean wantAuto = ((in.autofireMask & (1 << i)) != 0);
            if (i == selGroup && manualFiring) {
                wantAuto = false;
            }
            WeaponGroupAPI g = groups.get(i);
            WeaponGroupType type = (in.alternatingMask & (1 << i)) == 0 ? WeaponGroupType.LINKED : WeaponGroupType.ALTERNATING;
            if (g.getType() != type) g.setType(type);
            if (wantAuto && !g.isAutofiring()) {
                g.toggleOn();
            } else if (!wantAuto && g.isAutofiring()) {
                g.toggleOff();
            }
        }

        if (in.has(PlayerInputFrame.CMD_HOLD_FIRE)) {
            ship.setHoldFireOneFrame(true);
        } else if (manualFiring && selGroup >= 0 && selGroup < groups.size()) {
            Vector2f aim = press == null ? ship.getMouseTarget() : new Vector2f(press.x, press.y);
            if (aim != null && aimHistory != null && resolvedTarget != null && (press == null || press.targetShipId == in.targetShipId)) {
                if (press == null) aim = new Vector2f(aim);
                aimHistory.translate(aim, press == null ? in.viewTick : press.viewTick, simulationTick, simulationRate, resolvedTarget,
                        press == null ? acceptedAimTick : simulationTick);
            }
            ship.giveCommand(ShipCommand.FIRE, aim, selGroup);
        }

        PlayerInputFrame.ActionPress action = actions == null ? null : actions.pollFirst();
        if (action == null || action.battleEpoch != in.battleEpoch || action.shipId != in.clientShipId) return;
        int oneShot = action.commands;
        if ((oneShot & PlayerInputFrame.CMD_USE_SYSTEM) != 0) {
            ShipAPI locked = livingShip.apply(action.targetShipId);
            Vector2f cursor = new Vector2f(action.x, action.y);
            ship.getMouseTarget().set(cursor);
            ship.setShipTarget(locked);
            boolean targeted = TargetedSystems.supported(sys);
            ShipAPI target = targeted ? TargetedSystems.choose(ship, locked, cursor) : locked;
            if (!targeted || target != null) {
                if (targeted) flags.setFlag(ShipwideAIFlags.AIFlags.TARGET_FOR_SHIP_SYSTEM, 0.5f, target);
                ship.giveCommand(ShipCommand.USE_SYSTEM, null, 0);
            }
        }

        if ((oneShot & PlayerInputFrame.CMD_VENT_FLUX) != 0) ship.giveCommand(ShipCommand.VENT_FLUX, null, 0);

        if ((oneShot & PlayerInputFrame.CMD_PULL_BACK_FIGHTERS) != 0) ship.giveCommand(ShipCommand.PULL_BACK_FIGHTERS, null, 0);
    }

    private static float shortestAngleDiff(float fromDeg, float toDeg) {
        float diff = (toDeg - fromDeg) % 360f;
        if (diff > 180f) diff -= 360f;
        if (diff < -180f) diff += 360f;
        return diff;
    }

    @Override public void setDoNotFireDelay(float amount) {}
    @Override public void forceCircumstanceEvaluation() {}
    @Override public boolean needsRefit() { return false; }
    @Override public ShipwideAIFlags getAIFlags() { return flags; }
    @Override public void cancelCurrentManeuver() {}
    @Override public ShipAIConfig getConfig() { return config; }
}
