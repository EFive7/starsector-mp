package ssmp.protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class ShadowCampaignState {
    public static final byte ROLE_SELF = 0;
    public static final byte ROLE_ALLY_TF = 2;
    public static final byte ROLE_NPC = 3;

    public static final byte ABILITY_SUSTAINED_BURN = 1 << 0;
    public static final byte ABILITY_EMERGENCY_BURN = 1 << 1;
    public static final byte ABILITY_GO_DARK = 1 << 2;
    public static final byte ABILITY_SENSOR_BURST = 1 << 3;
    public static final byte ABILITY_TRANSPONDER = 1 << 4;

    public static final byte CMD_REGISTER_HOST = 1;
    public static final byte CMD_SUBSCRIBE_FRIEND = 3;
    public static final byte CMD_UNSUBSCRIBE_FRIEND = 4;
    public static final byte CMD_HOST_OFFLINE = 5;
    public static final byte CMD_ENGAGE_FLEET = 16;
    public static final byte CMD_PREPARE_DETACHED_BATTLE = 17;
    public static final byte CMD_BATTLE_INVITE = 18;
    public static final byte CMD_BATTLE_NOTICE = 19;
    public static final byte CMD_ABORT_DETACHED_BATTLE = 20;
    public static final byte CMD_HOST_META = 25;
    public static final byte CMD_ENABLE_SAME_SAVE = 26;
    public static final byte CMD_WORLD_FINGERPRINT = 27;
    public static final byte CMD_SAVE_READY = 28;
    public static final byte CMD_CHAT_MESSAGE = 29;
    public static final byte CMD_BOUNTY_SYNC = 30;
    public static final byte CMD_BOUNTY_ACTION = 31;
    public static final byte CMD_MISSION_REWARD = 32;
    public static final byte CMD_GATE_SYNC = 33;

    public static final byte OUTCOME_SURVIVED = 0;
    public static final byte OUTCOME_DESTROYED = 1;
    public static final byte OUTCOME_RETREATED = 2;

    public static final byte WINNER_ABORTED = -1;
    public static final byte WINNER_TEAM_A = 0;
    public static final byte WINNER_TEAM_B = 1;
    public static final byte WINNER_DRAW = 2;

    public static final int MAX_BODIES = 120;
    public static final int MAX_FLEETS = 40;
    public static final int MAX_HULL_PREVIEW = 10;
    public static final int MAX_RESULT_SHIPS = 381;

    private ShadowCampaignState() {}

    public static final class BodyEntry {
        public String id = "";
        public float x;
        public float y;
        public float radius;
        public float angle;
    }

    public static final class ShadowSystemData {
        public int targetPlayerId;
        public int locationSeq;
        public boolean hyperspace;
        public String locationId = "";
        public String locationName = "";
        public final List<BodyEntry> bodies = new ArrayList<>();

        public void encode(ByteBuffer buf) {
            buf.putInt(targetPlayerId);
            buf.putInt(locationSeq);
            buf.put((byte) (hyperspace ? 1 : 0));
            NetProtocol.writeString(buf, locationId);
            NetProtocol.writeString(buf, locationName);
            int bodyCount = Math.min(MAX_BODIES, bodies.size());
            buf.putShort((short) bodyCount);
            for (int i = 0; i < bodyCount; i++) {
                BodyEntry b = bodies.get(i);
                NetProtocol.writeString(buf, b.id);
                buf.putFloat(b.x);
                buf.putFloat(b.y);
                buf.putFloat(b.radius);
                buf.putFloat(b.angle);
            }
        }

        public static ShadowSystemData decode(ByteBuffer buf) {
            ShadowSystemData d = new ShadowSystemData();
            d.targetPlayerId = buf.getInt();
            d.locationSeq = buf.getInt();
            d.hyperspace = buf.get() != 0;
            d.locationId = NetProtocol.readString(buf);
            d.locationName = NetProtocol.readString(buf);
            int bodyCount = buf.getShort() & 0xFFFF;
            if (bodyCount > MAX_BODIES) throw new IllegalArgumentException("Shadow body count exceeds limit");
            for (int i = 0; i < bodyCount; i++) {
                BodyEntry b = new BodyEntry();
                b.id = NetProtocol.readString(buf);
                b.x = buf.getFloat();
                b.y = buf.getFloat();
                b.radius = buf.getFloat();
                b.angle = buf.getFloat();
                d.bodies.add(b);
            }
            return d;
        }
    }

    public static final class FleetEntry {
        public String id = "";
        public String name = "";
        public String factionId = "";
        public byte role;
        public byte hostile;
        public byte abilityFlags;
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float facing;
        public final List<String> hullIds = new ArrayList<>();
    }

    public static final class ShadowTickData {
        public int targetPlayerId;
        public int locationSeq;
        public boolean clockPaused;
        public boolean hasTaskForce;
        public String dateText = "";
        public float credits;
        public float tfSupplies;
        public float tfMaxSupplies;
        public float tfFuel;
        public float tfMaxFuel;
        public float tfBurnLevel;
        public int tfShipCount;
        public String tfStatusText = "";
        public byte tfAbilityFlags;
        public final List<FleetEntry> fleets = new ArrayList<>();
        public long clockTimestamp;
        public boolean clockFastForward;

        public void encode(ByteBuffer buf) {
            buf.putInt(targetPlayerId);
            buf.putInt(locationSeq);
            buf.put((byte) (clockPaused ? 1 : 0));
            buf.put((byte) (hasTaskForce ? 1 : 0));
            NetProtocol.writeString(buf, dateText);
            buf.putFloat(credits);
            buf.putFloat(tfSupplies);
            buf.putFloat(tfMaxSupplies);
            buf.putFloat(tfFuel);
            buf.putFloat(tfMaxFuel);
            buf.putFloat(tfBurnLevel);
            buf.putInt(tfShipCount);
            NetProtocol.writeString(buf, tfStatusText);
            buf.put(tfAbilityFlags);
            int fleetCount = Math.min(MAX_FLEETS, fleets.size());
            buf.putShort((short) fleetCount);
            for (int i = 0; i < fleetCount; i++) {
                FleetEntry f = fleets.get(i);
                NetProtocol.writeString(buf, f.id);
                NetProtocol.writeString(buf, f.name);
                NetProtocol.writeString(buf, f.factionId);
                buf.put(f.role);
                buf.put(f.hostile);
                buf.put(f.abilityFlags);
                buf.putFloat(f.x);
                buf.putFloat(f.y);
                buf.putFloat(f.vx);
                buf.putFloat(f.vy);
                buf.putFloat(f.facing);
                int hullCount = Math.min(MAX_HULL_PREVIEW, f.hullIds.size());
                buf.put((byte) hullCount);
                for (int j = 0; j < hullCount; j++) {
                    NetProtocol.writeString(buf, f.hullIds.get(j));
                }
            }
            if (clockTimestamp != 0L || clockFastForward) {
                buf.putLong(clockTimestamp);
                buf.put((byte) (clockFastForward ? 1 : 0));
            }
        }

        public static ShadowTickData decode(ByteBuffer buf) {
            ShadowTickData d = new ShadowTickData();
            d.targetPlayerId = buf.getInt();
            d.locationSeq = buf.getInt();
            d.clockPaused = buf.get() != 0;
            d.hasTaskForce = buf.get() != 0;
            d.dateText = NetProtocol.readString(buf);
            d.credits = buf.getFloat();
            d.tfSupplies = buf.getFloat();
            d.tfMaxSupplies = buf.getFloat();
            d.tfFuel = buf.getFloat();
            d.tfMaxFuel = buf.getFloat();
            d.tfBurnLevel = buf.getFloat();
            d.tfShipCount = buf.getInt();
            d.tfStatusText = NetProtocol.readString(buf);
            d.tfAbilityFlags = buf.get();
            int fleetCount = buf.getShort() & 0xFFFF;
            if (fleetCount > MAX_FLEETS) throw new IllegalArgumentException("Shadow fleet count exceeds limit");
            for (int i = 0; i < fleetCount; i++) {
                FleetEntry f = new FleetEntry();
                f.id = NetProtocol.readString(buf);
                f.name = NetProtocol.readString(buf);
                f.factionId = NetProtocol.readString(buf);
                f.role = buf.get();
                f.hostile = buf.get();
                f.abilityFlags = buf.get();
                f.x = buf.getFloat();
                f.y = buf.getFloat();
                f.vx = buf.getFloat();
                f.vy = buf.getFloat();
                f.facing = buf.getFloat();
                int hullCount = buf.get() & 0xFF;
                if (hullCount > MAX_HULL_PREVIEW) throw new IllegalArgumentException("Shadow hull count exceeds limit");
                for (int j = 0; j < hullCount; j++) {
                    f.hullIds.add(NetProtocol.readString(buf));
                }
                d.fleets.add(f);
            }
            if (buf.remaining() >= 8) {
                d.clockTimestamp = buf.getLong();
                if (buf.remaining() >= 1) {
                    d.clockFastForward = buf.get() != 0;
                }
            }
            return d;
        }
    }

    public static final class ShadowCmd {
        public byte cmdType;
        public int fromPlayerId;
        public String fromPlayerName = "";
        public int locationSeq;
        public float x;
        public float y;
        public byte paramByte;
        public String targetEntityId = "";

        public void encode(ByteBuffer buf) {
            buf.put(cmdType);
            buf.putInt(fromPlayerId);
            NetProtocol.writeString(buf, fromPlayerName);
            buf.putInt(locationSeq);
            buf.putFloat(x);
            buf.putFloat(y);
            buf.put(paramByte);
            NetProtocol.writeString(buf, targetEntityId);
        }

        public static ShadowCmd decode(ByteBuffer buf) {
            ShadowCmd c = new ShadowCmd();
            c.cmdType = buf.get();
            c.fromPlayerId = buf.getInt();
            c.fromPlayerName = NetProtocol.readString(buf);
            c.locationSeq = buf.getInt();
            c.x = buf.getFloat();
            c.y = buf.getFloat();
            if (!Float.isFinite(c.x) || !Float.isFinite(c.y)) {
                throw new IllegalArgumentException("Non-finite float in ShadowCmd");
            }
            c.paramByte = buf.get();
            c.targetEntityId = NetProtocol.readString(buf);
            return c;
        }
    }

    public static final class ShipResultEntry {
        public int shipId;
        public byte teamId;
        public String memberId = "";
        public byte outcome;
        public float hullFraction;
        public float cr;
    }

    public static final class BattleResultData {
        public int encounterId;
        public byte winnerSide;
        public float combatTime;
        public final List<ShipResultEntry> ships = new ArrayList<>();

        public void encode(ByteBuffer buf) {
            buf.putInt(encounterId);
            buf.put(winnerSide);
            buf.putFloat(combatTime);
            if (ships.size() > MAX_RESULT_SHIPS) {
                throw new IllegalArgumentException("Result ship count exceeds limit: " + ships.size());
            }
            int count = ships.size();
            buf.putShort((short) count);
            for (int i = 0; i < count; i++) {
                ShipResultEntry e = ships.get(i);
                buf.putInt(e.shipId);
                buf.put(e.teamId);
                NetProtocol.writeString(buf, e.memberId);
                buf.put(e.outcome);
                buf.putFloat(e.hullFraction);
                buf.putFloat(e.cr);
            }
        }

        public static BattleResultData decode(ByteBuffer buf) {
            BattleResultData d = new BattleResultData();
            d.encounterId = buf.getInt();
            d.winnerSide = buf.get();
            d.combatTime = buf.getFloat();
            int count = buf.getShort() & 0xFFFF;
            if (count > MAX_RESULT_SHIPS) throw new IllegalArgumentException("Result ship count exceeds limit");
            for (int i = 0; i < count; i++) {
                ShipResultEntry e = new ShipResultEntry();
                e.shipId = buf.getInt();
                e.teamId = buf.get();
                e.memberId = NetProtocol.readString(buf);
                e.outcome = buf.get();
                e.hullFraction = buf.getFloat();
                e.cr = buf.getFloat();
                d.ships.add(e);
            }
            return d;
        }
    }
}
