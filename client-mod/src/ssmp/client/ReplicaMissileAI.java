package ssmp.client;

import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.GuidedMissileAI;
import com.fs.starfarer.api.combat.MissileAPI;
import ssmp.protocol.WorldSnapshot;
import com.fs.starfarer.api.combat.MissileAIPlugin;
import com.fs.starfarer.api.combat.ShipCommand;

public class ReplicaMissileAI implements MissileAIPlugin {
    private final MissileAPI missile;
    private byte flightFlags;

    public static final class Guided extends ReplicaMissileAI implements GuidedMissileAI {
        private CombatEntityAPI target;

        public Guided(MissileAPI missile) {
            super(missile);
        }

        @Override public CombatEntityAPI getTarget() { return target; }
        @Override public void setTarget(CombatEntityAPI target) { this.target = target; }
    }

    public ReplicaMissileAI(MissileAPI missile) {
        this.missile = missile;
    }

    public void setFlightFlags(byte flags) {
        flightFlags = flags;
    }

    @Override
    public void advance(float amount) {
        if (missile == null || missile.isExpired() || missile.isFading() || missile.isFizzling()) return;
        if ((flightFlags & (WorldSnapshot.MISSILE_FLAMED_OUT | WorldSnapshot.MISSILE_FIZZLING)) != 0) return;
        if ((flightFlags & WorldSnapshot.MISSILE_THRUST) != 0) missile.giveCommand(ShipCommand.ACCELERATE);
        if ((flightFlags & WorldSnapshot.MISSILE_TURN_LEFT) != 0) missile.giveCommand(ShipCommand.TURN_LEFT);
        if ((flightFlags & WorldSnapshot.MISSILE_TURN_RIGHT) != 0) missile.giveCommand(ShipCommand.TURN_RIGHT);
    }
}
