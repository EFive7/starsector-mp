package ssmp.client;

import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipwideAIFlags;
import ssmp.protocol.PlayerInputFrame;

public final class RemoteShipReplicaAI implements ShipAIPlugin {
    private final ShipAPI ship;
    private final ShipwideAIFlags flags = new ShipwideAIFlags();
    private final ShipAIConfig config = new ShipAIConfig();
    private volatile short engineMask = 0;

    public RemoteShipReplicaAI(ShipAPI ship) {
        this.ship = ship;
    }

    public void setEngineMask(short mask) {
        this.engineMask = mask;
    }

    @Override
    public void advance(float amount) {
        if (ship == null || !ship.isAlive() || ship.isHulk() || ship.getHitpoints() <= 0f) return;
        short em = this.engineMask;
        if ((em & PlayerInputFrame.CMD_ACCELERATE) != 0)           ship.giveCommand(ShipCommand.ACCELERATE, null, 0);
        if ((em & PlayerInputFrame.CMD_ACCELERATE_BACKWARDS) != 0) ship.giveCommand(ShipCommand.ACCELERATE_BACKWARDS, null, 0);
        if ((em & PlayerInputFrame.CMD_DECELERATE) != 0)           ship.giveCommand(ShipCommand.DECELERATE, null, 0);
        if ((em & PlayerInputFrame.CMD_TURN_LEFT) != 0)            ship.giveCommand(ShipCommand.TURN_LEFT, null, 0);
        if ((em & PlayerInputFrame.CMD_TURN_RIGHT) != 0)           ship.giveCommand(ShipCommand.TURN_RIGHT, null, 0);
        if ((em & PlayerInputFrame.CMD_STRAFE_LEFT) != 0)          ship.giveCommand(ShipCommand.STRAFE_LEFT, null, 0);
        if ((em & PlayerInputFrame.CMD_STRAFE_RIGHT) != 0)         ship.giveCommand(ShipCommand.STRAFE_RIGHT, null, 0);
    }

    @Override public void setDoNotFireDelay(float amount) {}
    @Override public void forceCircumstanceEvaluation() {}
    @Override public boolean needsRefit() { return false; }
    @Override public ShipwideAIFlags getAIFlags() { return flags; }
    @Override public void cancelCurrentManeuver() {}
    @Override public ShipAIConfig getConfig() { return config; }
}
