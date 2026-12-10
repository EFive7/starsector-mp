package ssmp.protocol;

public final class PlayerInputFrame {
    public static final int CMD_ACCELERATE            = 1 << 0;
    public static final int CMD_ACCELERATE_BACKWARDS  = 1 << 1;
    public static final int CMD_DECELERATE            = 1 << 2;
    public static final int CMD_TURN_LEFT             = 1 << 3;
    public static final int CMD_TURN_RIGHT            = 1 << 4;
    public static final int CMD_STRAFE_LEFT           = 1 << 5;
    public static final int CMD_STRAFE_RIGHT          = 1 << 6;
    public static final int CMD_FIRE                  = 1 << 7;
    public static final int CMD_SHIELD_DESIRED_ON     = 1 << 8;
    public static final int CMD_USE_SYSTEM            = 1 << 9;
    public static final int CMD_VENT_FLUX             = 1 << 10;
    public static final int CMD_HOLD_FIRE             = 1 << 11;
    public static final int CMD_AUTOPILOT_ON          = 1 << 12;
    public static final int CMD_PULL_BACK_FIGHTERS    = 1 << 13;
    public static final int CMD_HAS_CLIENT_KINEMATICS = 1 << 14;

    public static final int CMD_HAS_AIM = 1 << 15;

    public static final int MAX_FIRE_PRESSES = 16;
    public final java.util.List<NetProtocol.FirePress> firePresses = new java.util.ArrayList<>();

    public static final int ACTION_MASK = CMD_USE_SYSTEM | CMD_VENT_FLUX | CMD_PULL_BACK_FIGHTERS;

    public static final class ActionPress {
        public final int commands, battleEpoch, shipId, targetShipId;
        public final float x, y;

        public ActionPress(int commands, int battleEpoch, int shipId, int targetShipId, float x, float y) {
            this.commands = commands;
            this.battleEpoch = battleEpoch;
            this.shipId = shipId;
            this.targetShipId = targetShipId;
            this.x = x;
            this.y = y;
        }

        public ActionPress mirrored(boolean mirror) {
            return new ActionPress(commands, battleEpoch, shipId, targetShipId, MirrorMath.mapX(x, mirror), MirrorMath.mapY(y, mirror));
        }
    }

    public ActionPress action;
    public int seq;
    public int battleEpoch;
    public byte requestedShipSlot = -1;
    public short cmdMask;
    public byte selectedGroup;
    public byte autofireMask;
    public byte alternatingMask;
    public float mouseX;
    public float mouseY;
    public int targetShipId = -1;
    public int viewTick = -1;

    public int clientShipId = -1;
    public float clientX;
    public float clientY;
    public float clientVx;
    public float clientVy;
    public float clientFacing;
    public float clientAngVel;

    public boolean has(int flag) {
        return (cmdMask & flag) != 0;
    }

    public void set(int flag, boolean enabled) {
        if (enabled) cmdMask |= (short) flag;
        else cmdMask &= (short) ~flag;
    }
}
