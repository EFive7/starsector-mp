package ssmp.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipSystemAPI;
import com.fs.starfarer.api.impl.combat.AcausalDisruptorStats;
import com.fs.starfarer.api.impl.combat.EntropyAmplifierStats;
import com.fs.starfarer.api.util.Misc;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

public final class TargetedSystems {
    private static final String ENTROPY = "entropyamplifier";
    private static final String DISRUPTOR = "acausaldisruptor";

    private TargetedSystems() {}

    public static boolean supported(ShipSystemAPI system) {
        return system != null && (ENTROPY.equals(system.getId()) || DISRUPTOR.equals(system.getId()));
    }

    public static ShipAPI choose(ShipAPI ship, ShipAPI locked, Vector2f cursor) {
        float range = ENTROPY.equals(ship.getSystem().getId()) ? EntropyAmplifierStats.getMaxRange(ship)
                : AcausalDisruptorStats.getMaxRange(ship);
        if (locked != null && locked.isAlive() && !locked.isFighter() && locked.getOwner() != ship.getOwner()
                && locked.getOwner() != 100 && Misc.getDistance(ship.getLocation(), locked.getLocation())
                <= range + ship.getCollisionRadius() + locked.getCollisionRadius()) return locked;
        Vector2f origin = locked == null ? cursor : ship.getLocation();
        return Misc.findClosestShipEnemyOf(ship, origin, ShipAPI.HullSize.FRIGATE, range, true);
    }

    public static ShipAPI activeTarget(CombatEngineAPI engine, ShipAPI ship) {
        if (!supported(ship.getSystem()) || !ship.getSystem().isActive()) return null;
        if (ENTROPY.equals(ship.getSystem().getId())) {
            Object entry = engine.getCustomData().get(ship.getId() + "_entropy_target_data");
            return entry instanceof EntropyAmplifierStats.TargetData data ? data.target : null;
        }
        Object entry = engine.getCustomData().get(ship.getId() + "_acausal_target");
        return entry instanceof ShipAPI target ? target : null;
    }

    public static void clearReplica(CombatEngineAPI engine, ShipAPI ship) {
        if (ENTROPY.equals(ship.getSystem().getId())) {
            Object old = engine.getCustomData().remove(ship.getId() + "_entropy_target_data");
            if (old instanceof EntropyAmplifierStats.TargetData data) data.currDamMult = 1f;
        } else {
            engine.getCustomData().remove(ship.getId() + "_acausal_target");
        }
    }

    public static void bindReplica(CombatEngineAPI engine, ShipAPI ship, ShipAPI target, boolean ignition) {
        Map<String, Object> data = engine.getCustomData();
        if (ENTROPY.equals(ship.getSystem().getId())) {
            String key = ship.getId() + "_entropy_target_data";
            if (data.get(key) instanceof EntropyAmplifierStats.TargetData old) {
                if (old.target == target) return;
                old.currDamMult = 1f;
            }
            data.put(key, new EntropyAmplifierStats.TargetData(ship, target));
            if (ignition && (target.getFluxTracker().showFloaty() || ship == engine.getPlayerShip() || target == engine.getPlayerShip())) {
                target.getFluxTracker().showOverloadFloatyIfNeeded("Amplified Entropy!", EntropyAmplifierStats.TEXT_COLOR, 4f, true);
            }
        } else {
            String key = ship.getId() + "_acausal_target";
            data.put(key, target);
        }
    }
}
