package ssmp.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public final class NetProtocol {
    public static final byte PKT_C2S_JOIN_REQ      = 1;
    public static final byte PKT_S2C_JOIN_ACK      = 2;
    public static final byte PKT_C2S_INPUT         = 3;
    public static final byte PKT_S2C_SNAPSHOT      = 4;
    public static final byte PKT_C2S_PING          = 5;
    public static final byte PKT_S2C_PONG          = 6;
    public static final byte PKT_C2S_DISCONNECT    = 7;
    public static final byte PKT_C2S_RESET_REQ     = 8;
    public static final byte PKT_C2S_TACTICAL_SYNC = 9;

    public static final byte PKT_S2C_ROOM = 10;
    public static final byte PKT_C2S_ROOM = 11;
    public static final byte PKT_C2S_CAMPAIGN_CHUNK = 12;
    public static final byte PKT_S2C_CAMPAIGN_CHUNK = 13;
    public static final byte PKT_C2S_CAMPAIGN_SWITCH_SHIP = 14;
    public static final byte PKT_S2C_SHADOW_SYSTEM = 16;
    public static final byte PKT_S2C_SHADOW_TICK = 18;
    public static final byte PKT_C2S_SHADOW_CMD = 19;
    public static final byte PKT_S2C_SHADOW_CMD = 20;
    public static final byte PKT_S2C_SHADOW_BATTLE_RESULT = 21;
    public static final byte PKT_C2S_SHADOW_MARKET_TX = 24;
    public static final byte PKT_C2S_SAVE_SYNC = 26;
    public static final byte PKT_S2C_SAVE_SYNC = 27;
    public static final byte PKT_C2S_COOP_POSE = 28;
    public static final byte PKT_C2S_COOP_ROSTER = 30;
    public static final byte PKT_S2C_COOP_ROSTER = 31;
    public static final byte PKT_S2C_ECON_DELTA = 33;
    public static final byte PKT_S2C_JOIN_REJECT = 34;
    public static final byte PKT_S2C_REL_DELTA = 36;

    public static final int MAX_PACKET_SIZE = 65535;
    private static final int WIRE_ANIMATED_WEAPON = 0x80;
    private static final int WIRE_WEAPON_COOLDOWN = 0x40;
    private static final int WIRE_BEAM_CONTACTS = 0x20;
    public static final int MAX_BEAM_RAYS = 32;

    public static void writeHeader(ByteBuffer buf, byte pktType) {
        buf.putShort(FleetRoster.PACKET_MAGIC);
        buf.put((byte) FleetRoster.PROTOCOL_VERSION);
        buf.put(pktType);
    }

    public static byte readHeader(ByteBuffer buf) {
        if (buf.remaining() < 4) return -1;
        short magic = buf.getShort();
        byte ver = buf.get();
        if (magic != FleetRoster.PACKET_MAGIC || ver != (byte) FleetRoster.PROTOCOL_VERSION) {
            return -1;
        }
        return buf.get();
    }

    public static void writeString(ByteBuffer buf, String s) {
        if (s == null) s = "";
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        int len = stringBytes(bytes);
        buf.put((byte) len);
        buf.put(bytes, 0, len);
    }

    public static String readString(ByteBuffer buf) {
        int len = buf.get() & 0xFF;
        if (len > 120 || len > buf.remaining()) throw new IllegalArgumentException("Invalid string length");
        if (len == 0) return "";
        byte[] bytes = new byte[len];
        buf.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void requireEnd(ByteBuffer buf) {
        if (buf.hasRemaining()) throw new IllegalArgumentException("Unexpected trailing bytes");
    }

    public static void encodeJoinReq(ByteBuffer buf, String playerName, long resumeToken) {
        encodeJoinReq(buf, playerName, resumeToken, "");
    }

    public static void encodeJoinReq(ByteBuffer buf, String playerName, long resumeToken, String accessToken) {
        writeHeader(buf, PKT_C2S_JOIN_REQ);
        writeString(buf, playerName);
        buf.putLong(resumeToken);
        if (accessToken != null && !accessToken.isEmpty()) {
            writeString(buf, accessToken);
        }
    }

    public static final class JoinReq {
        public String playerName;
        public long resumeToken;
        public String accessToken = "";
    }

    public static JoinReq decodeJoinReq(ByteBuffer buf) {
        JoinReq r = new JoinReq();
        r.playerName = readString(buf);
        r.resumeToken = buf.getLong();
        if (buf.hasRemaining()) {
            r.accessToken = readString(buf);
        }
        requireEnd(buf);
        return r;
    }

    public static void encodeJoinReject(ByteBuffer buf, String reason) {
        writeHeader(buf, PKT_S2C_JOIN_REJECT);
        writeString(buf, reason);
    }

    public static String decodeJoinReject(ByteBuffer buf) {
        String reason = readString(buf);
        requireEnd(buf);
        return reason;
    }

    public static final class JoinAck {
        public int playerId;
        public long resumeToken;
        public FleetRoster roster = new FleetRoster();
        public byte teamId;
        public int controlledShipId;
        public int battleEpoch;
        public int tickRate = 60;
        public int snapshotRate = 30;
        public boolean campaignMode;
        public int campaignBundleId;
        public float mapHalfWidth = FleetRoster.MAP_HALF_WIDTH;
        public float mapHalfHeight = FleetRoster.MAP_HALF_HEIGHT;
    }

    public static void encodeJoinAck(ByteBuffer buf, JoinAck ack) {
        writeHeader(buf, PKT_S2C_JOIN_ACK);
        buf.putInt(ack.playerId).putLong(ack.resumeToken);
        buf.put(ack.teamId);
        buf.putInt(ack.controlledShipId);
        buf.putInt(ack.battleEpoch);
        buf.put((byte) ack.tickRate);
        buf.put((byte) Math.min(ack.tickRate, ack.snapshotRate));
        buf.put((byte) (ack.campaignMode ? 1 : 0));
        if (ack.campaignMode) {
            buf.putInt(ack.campaignBundleId);
            buf.putFloat(ack.mapHalfWidth);
            buf.putFloat(ack.mapHalfHeight);
        }
        buf.putShort((short) ack.roster.ships.size());
        for (FleetRoster.ShipSpecEntry ship : ack.roster.ships) {
            buf.putInt(ship.ownerId).put((byte) ship.teamId).put((byte) ship.slot);
            writeString(buf, ship.variantId);
            if (ack.campaignMode) {
                writeString(buf, ship.memberId);
                writeString(buf, ship.shipName);
                buf.putFloat(ship.spawnX).putFloat(ship.spawnY).putFloat(ship.spawnFacing);
            } else {
                buf.putFloat(ship.spawnX).putFloat(ship.spawnY);
            }
        }
    }

    public static JoinAck decodeJoinAck(ByteBuffer buf) {
        JoinAck a = new JoinAck();
        a.playerId = buf.getInt();
        a.resumeToken = buf.getLong();
        a.teamId = buf.get();
        a.controlledShipId = buf.getInt();
        a.battleEpoch = buf.getInt();
        a.tickRate = buf.get() & 0xff;
        a.snapshotRate = buf.get() & 0xff;
        if (a.snapshotRate < 10 || a.snapshotRate > Math.min(60, a.tickRate)) throw new IllegalArgumentException("Invalid snapshot rate");
        if (a.tickRate < 20 || a.tickRate > 120) throw new IllegalArgumentException("Invalid server tick rate");
        a.campaignMode = buf.get() != 0;
        if (a.campaignMode) {
            a.campaignBundleId = buf.getInt();
            a.mapHalfWidth = buf.getFloat();
            a.mapHalfHeight = buf.getFloat();
            requireFinite(a.mapHalfWidth, a.mapHalfHeight);
            a.roster.campaignMode = true;
            a.roster.campaignBundleId = a.campaignBundleId;
            a.roster.mapHalfWidth = a.mapHalfWidth;
            a.roster.mapHalfHeight = a.mapHalfHeight;
        }
        int count = buf.getShort() & 0xffff;
        if (count > 381) throw new IllegalArgumentException("Fleet size");
        for (int i = 1; i <= count; i++) {
            int owner = buf.getInt(), team = buf.get(), slot = buf.get();
            String variant = readString(buf);
            if (a.campaignMode) {
                String memberId = readString(buf);
                String shipName = readString(buf);
                float x = buf.getFloat(), y = buf.getFloat(), facing = buf.getFloat();
                requireFinite(x, y);
                if (owner < 0 || team < 0 || team > 1) throw new IllegalArgumentException("Campaign fleet entry");
                a.roster.ships.add(new FleetRoster.ShipSpecEntry(i, team, owner, slot, variant, memberId, shipName, x, y, facing));
            } else {
                float x = buf.getFloat(), y = buf.getFloat();
                requireFinite(x, y);
                if (owner <= 0 || team < 0 || team > 1 || slot < 0 || slot >= 3 || !VanillaShips.contains(variant)) throw new IllegalArgumentException("Fleet entry");
                a.roster.ships.add(new FleetRoster.ShipSpecEntry(i, team, owner, slot, variant, x, y));
            }
        }
        requireEnd(buf);
        return a;
    }

    public static void encodeRoom(ByteBuffer buf, RoomState room) {
        writeHeader(buf, PKT_S2C_ROOM);
        buf.putInt(room.epoch).put(room.phase).putInt(room.hostId).put((byte) room.members.size());
        for (RoomState.Member m : room.members) {
            buf.putInt(m.id).put(m.team).put((byte) (m.ready ? 1 : 0));
            writeString(buf, m.name);
        }
        writeString(buf, room.message);
        buf.putInt(room.campaignHostId).putInt(room.campaignBundleId);
        buf.putShort((short) room.claimableShips.size());
        for (RoomState.ClaimableShip cs : room.claimableShips) {
            buf.putInt(cs.shipId);
            writeString(buf, cs.shipName);
            writeString(buf, cs.hullId);
            buf.putInt(cs.claimedByPlayerId);
            buf.put((byte) (cs.flagship ? 1 : 0));
        }
    }

    public static RoomState decodeRoom(ByteBuffer buf) {
        RoomState room = new RoomState();
        room.epoch = buf.getInt();
        room.phase = buf.get();
        room.hostId = buf.getInt();
        int count = readCount(buf, 127);
        for (int i = 0; i < count; i++) {
            RoomState.Member m = new RoomState.Member();
            m.id = buf.getInt();
            m.team = buf.get();
            m.ready = buf.get() != 0;
            m.name = readString(buf);
            room.members.add(m);
        }
        room.message = readString(buf);
        room.campaignHostId = buf.getInt();
        room.campaignBundleId = buf.getInt();
        int shipCount = buf.getShort() & 0xffff;
        if (shipCount > 381) throw new IllegalArgumentException("Claimable ship limit");
        for (int i = 0; i < shipCount; i++) {
            RoomState.ClaimableShip cs = new RoomState.ClaimableShip();
            cs.shipId = buf.getInt();
            cs.shipName = readString(buf);
            cs.hullId = readString(buf);
            cs.claimedByPlayerId = buf.getInt();
            cs.flagship = buf.get() != 0;
            room.claimableShips.add(cs);
        }
        requireEnd(buf);
        return room;
    }

    public static void encodeRoomAction(ByteBuffer buf, int epoch, byte action, String[] variants) {
        writeHeader(buf, PKT_C2S_ROOM);
        buf.putInt(epoch).put(action);
        if (action == RoomState.CONFIRM) {
            if (variants == null || variants.length != FleetRoster.SHIPS_PER_PLAYER) throw new IllegalArgumentException("Choose three ships");
            for (String variant : variants) writeString(buf, variant);
        }
    }

    public static void encodeRoomAction(ByteBuffer buf, int epoch, byte action, int targetShipId) {
        writeHeader(buf, PKT_C2S_ROOM);
        buf.putInt(epoch).put(action);
        if (action == RoomState.CLAIM_SHIP) {
            buf.putInt(targetShipId);
        }
    }

    public static final class CampaignChunk {
        public int epoch;
        public int bundleId;
        public short partIndex;
        public short totalParts;
        public byte[] data;
    }

    public static void encodeCampaignChunk(ByteBuffer buf, byte pktType, int epoch, int bundleId,
                                            short partIndex, short totalParts, byte[] chunk) {
        writeHeader(buf, pktType);
        buf.putInt(epoch);
        buf.putInt(bundleId);
        buf.putShort(partIndex);
        buf.putShort(totalParts);
        buf.putInt(chunk.length);
        buf.put(chunk);
    }

    public static CampaignChunk decodeCampaignChunk(ByteBuffer buf) {
        CampaignChunk c = new CampaignChunk();
        c.epoch = buf.getInt();
        c.bundleId = buf.getInt();
        c.partIndex = buf.getShort();
        c.totalParts = buf.getShort();
        int len = buf.getInt();
        if (len < 0 || len > MAX_PACKET_SIZE - 20 || buf.remaining() != len) {
            throw new IllegalArgumentException("Invalid campaign chunk size");
        }
        c.data = new byte[len];
        buf.get(c.data);
        requireEnd(buf);
        return c;
    }

    public static final class CampaignSwitchShip {
        public int epoch;
        public int targetShipId;
    }

    public static void encodeCampaignSwitchShip(ByteBuffer buf, int epoch, int targetShipId) {
        writeHeader(buf, PKT_C2S_CAMPAIGN_SWITCH_SHIP);
        buf.putInt(epoch);
        buf.putInt(targetShipId);
    }

    public static CampaignSwitchShip decodeCampaignSwitchShip(ByteBuffer buf) {
        CampaignSwitchShip s = new CampaignSwitchShip();
        s.epoch = buf.getInt();
        s.targetShipId = buf.getInt();
        requireEnd(buf);
        return s;
    }

    public static void encodeInput(ByteBuffer buf, PlayerInputFrame f) {
        writeHeader(buf, PKT_C2S_INPUT);
        buf.putInt(f.seq);
        buf.putInt(f.battleEpoch);
        buf.put(f.requestedShipSlot);
        buf.putShort(f.cmdMask);
        buf.put(f.selectedGroup);
        buf.put(f.autofireMask);
        buf.put(f.alternatingMask);
        buf.putFloat(f.mouseX);
        buf.putFloat(f.mouseY);
        buf.putInt(f.targetShipId).putInt(f.viewTick);
        buf.putInt(f.clientShipId);
        if (f.has(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS)) {
            buf.putFloat(f.clientX);
            buf.putFloat(f.clientY);
            buf.putFloat(f.clientVx);
            buf.putFloat(f.clientVy);
            buf.putFloat(f.clientFacing);
            buf.putFloat(f.clientAngVel);
        }
        if ((f.cmdMask & PlayerInputFrame.ACTION_MASK) != 0) {
            PlayerInputFrame.ActionPress action = f.action;
            buf.putInt(action == null ? f.targetShipId : action.targetShipId);
            buf.putFloat(action == null ? f.mouseX : action.x);
            buf.putFloat(action == null ? f.mouseY : action.y);
        }
        if (f.firePresses.size() > PlayerInputFrame.MAX_FIRE_PRESSES) throw new IllegalArgumentException("Too many fire presses");
        buf.put((byte) f.firePresses.size());
        for (FirePress press : f.firePresses) {
            buf.put(press.group).putFloat(press.x).putFloat(press.y);
            buf.putInt(press.targetShipId).putInt(press.viewTick);
        }
    }

    public static PlayerInputFrame decodeInput(ByteBuffer buf) {
        PlayerInputFrame f = new PlayerInputFrame();
        f.seq = buf.getInt();
        f.battleEpoch = buf.getInt();
        f.requestedShipSlot = buf.get();
        f.cmdMask = buf.getShort();
        f.selectedGroup = buf.get();
        f.autofireMask = buf.get();
        f.alternatingMask = buf.get();
        f.mouseX = buf.getFloat();
        f.mouseY = buf.getFloat();
        requireFinite(f.mouseX, f.mouseY);
        f.targetShipId = buf.getInt();
        f.viewTick = buf.getInt();
        f.clientShipId = buf.getInt();
        if (f.has(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS)) {
            f.clientX = buf.getFloat();
            f.clientY = buf.getFloat();
            f.clientVx = buf.getFloat();
            f.clientVy = buf.getFloat();
            f.clientFacing = buf.getFloat();
            f.clientAngVel = buf.getFloat();
        }
        int actions = f.cmdMask & PlayerInputFrame.ACTION_MASK;
        if (actions != 0) {
            int target = buf.getInt();
            float x = buf.getFloat(), y = buf.getFloat();
            requireFinite(x, y);
            f.action = new PlayerInputFrame.ActionPress(actions, f.battleEpoch, f.clientShipId, target, x, y);
        }
        int presses = readCount(buf, PlayerInputFrame.MAX_FIRE_PRESSES);
        for (int i = 0; i < presses; i++) {
            FirePress press = new FirePress();
            press.battleEpoch = f.battleEpoch;
            press.shipId = f.clientShipId;
            press.group = buf.get();
            press.x = buf.getFloat();
            press.y = buf.getFloat();
            press.targetShipId = buf.getInt();
            press.viewTick = buf.getInt();
            if (press.group < 0 || press.group >= 8) throw new IllegalArgumentException("Invalid weapon group");
            requireFinite(press.x, press.y);
            f.firePresses.add(press);
        }
        requireEnd(buf);
        return f;
    }

    public static final class FirePress {
        public int targetShipId = -1;
        public int viewTick = -1;
        public int battleEpoch;
        public int shipId;
        public byte group;
        public float x;
        public float y;
    }

    public static void encodeTacticalPacket(ByteBuffer buf, int battleEpoch, TacticalState state, boolean mirror) {
        writeHeader(buf, PKT_C2S_TACTICAL_SYNC);
        buf.putInt(battleEpoch);
        writeTacticalState(buf, state, mirror);
    }

    public static final class TacticalPacket {
        public int battleEpoch;
        public TacticalState state;
    }

    public static TacticalPacket decodeTacticalPacket(ByteBuffer buf) {
        TacticalPacket p = new TacticalPacket();
        p.battleEpoch = buf.getInt();
        p.state = readTacticalState(buf);
        requireEnd(buf);
        return p;
    }

    public static void writeTacticalState(ByteBuffer buf, TacticalState state, boolean mirror) {
        if (state == null) {
            buf.putInt(0);
            buf.put((byte) 0);
            buf.putShort((short) 0);
            return;
        }
        if (state.wireBytes() > TacticalState.MAX_BYTES) throw new IllegalArgumentException("Tactical state too large");
        buf.putInt(state.version);
        buf.put((byte) (state.fullAssault ? 1 : 0));
        int count = state.assignments.size();
        buf.putShort((short) count);
        for (int i = 0; i < count; i++) {
            TacticalState.AssignmentEntry a = state.assignments.get(i);
            buf.put(a.assignmentTypeOrdinal);
            buf.put(a.targetKind);
            buf.putInt(a.targetShipId);
            buf.putFloat(MirrorMath.mapX(a.targetX, mirror));
            buf.putFloat(MirrorMath.mapY(a.targetY, mirror));
            int mCount = a.assignedShipIds.size();
            buf.putShort((short) mCount);
            for (int j = 0; j < mCount; j++) {
                buf.putInt(a.assignedShipIds.get(j).intValue());
            }
        }
    }

    public static TacticalState readTacticalState(ByteBuffer buf) {
        TacticalState state = new TacticalState();
        state.version = buf.getInt();
        byte flags = buf.get();
        state.fullAssault = (flags & 1) != 0;
        int count = buf.getShort() & 0xffff;
        if (count > TacticalState.MAX_ORDERS) throw new IllegalArgumentException("Assignment limit");
        for (int i = 0; i < count; i++) {
            TacticalState.AssignmentEntry a = new TacticalState.AssignmentEntry();
            a.assignmentTypeOrdinal = buf.get();
            a.targetKind = buf.get();
            a.targetShipId = buf.getInt();
            a.targetX = buf.getFloat();
            a.targetY = buf.getFloat();
            requireFinite(a.targetX, a.targetY);
            int mCount = buf.getShort() & 0xffff;
            if (mCount > TacticalState.MAX_MEMBERS) throw new IllegalArgumentException("Assignment member limit");
            for (int j = 0; j < mCount; j++) {
                a.assignedShipIds.add(buf.getInt());
            }
            state.assignments.add(a);
        }
        if (state.wireBytes() > TacticalState.MAX_BYTES) throw new IllegalArgumentException("Tactical state too large");
        return state;
    }

    private static void requireFinite(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("Invalid coordinates");
    }

    private static int stringSize(String value) {
        return 1 + (value == null ? 0 : stringBytes(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static int stringBytes(byte[] bytes) {
        if (bytes.length <= 120) return bytes.length;
        int end = 120;
        while ((bytes[end] & 0xc0) == 0x80) end--;
        return end;
    }

    static int snapshotSize(WorldSnapshot snap, TacticalState tactical) {
        return snapshotSize(snap, tactical, Integer.MIN_VALUE);
    }

    private static int snapshotSize(WorldSnapshot snap, TacticalState tactical, int receiverShip) {
        int size = 32 + 8 + 6 + 2 + Math.min(48, snap.endedProjectiles.size()) * 4
                + Math.min(48, snap.projectilePoses.size()) * 24;
        for (int i = 0; i < Math.min(64, snap.ships.size()); i++) {
            WorldSnapshot.ShipState ship = snap.ships.get(i);
            size += 92 + ship.engineDamage.length + (ship.cloakState >= 0 ? 8 : 0) + (ship.carrierId > 0 ? stringSize(ship.fighterVariant) : 0)
                    + stringSize(ship.pilotName) + Math.min(64, ship.weapons.size()) * 5;
            for (int w = 0; w < Math.min(64, ship.weapons.size()); w++) {
                WorldSnapshot.WeaponState weapon = ship.weapons.get(w);
                if (weapon.animationFrame >= 0) size += 2;
                if ((receiverShip == Integer.MIN_VALUE || receiverShip == ship.shipId) && weapon.cooldownRemaining > 0f) size += 4;
                if (!weapon.intercepts.isEmpty()) size += 1 + 9 * weapon.intercepts.size();
            }
        }
        for (int i = 0; i < Math.min(48, snap.projSpawns.size()); i++) {
            WorldSnapshot.ProjSpawnEvent p = snap.projSpawns.get(i);
            size += 38 + stringSize(p.weaponSpecId) + stringSize(p.childSpecId.isEmpty() ? p.projectileSpecId : p.childSpecId);
        }
        for (int i = 0; i < Math.min(48, snap.missiles.size()); i++) {
            WorldSnapshot.MissileState missile = snap.missiles.get(i);
            size += 53 + stringSize(missile.projectileSpecId) + stringSize(missile.weaponSpecId);
        }
        size += Math.min(64, snap.armorDeltas.size()) * 10 + Math.min(48, snap.damageEvents.size()) * 33
                + Math.min(48, snap.explosions.size()) * 40;
        int tacticalBytes = tactical == null ? 7 : tactical.wireBytes();
        if (tacticalBytes > TacticalState.MAX_BYTES) throw new IllegalArgumentException("Tactical state too large");
        size += tacticalBytes - 6;
        for (int i = 0; i < Math.min(16, snap.notices.size()); i++) size += 4 + stringSize(snap.notices.get(i).text);
        return size;
    }

    public static void encodeSnapshot(ByteBuffer buf, WorldSnapshot snap, int receiverTeamId, int receiverControlledShipId, TacticalState teamTactical) {
        int required = snapshotSize(snap, teamTactical, receiverControlledShipId);
        if (required > buf.remaining() || required > MAX_PACKET_SIZE) throw new IllegalArgumentException("Snapshot exceeds buffer capacity");
        boolean mirror = (receiverTeamId == 1);
        writeHeader(buf, PKT_S2C_SNAPSHOT);
        buf.putInt(snap.tick);
        buf.putInt(snap.battleEpoch);
        buf.putFloat(snap.combatTime);
        buf.putInt(snap.lastProcessedInputSeq).putInt(snap.tacticalAck);
        buf.put(snap.battleState);
        buf.put(snap.teamACount);
        buf.put(snap.teamBCount);
        buf.put((byte) ((snap.forcePositionReset ? 1 : 0) | (snap.missilesComplete && snap.missiles.size() <= 48 ? 0 : 2) | (snap.moreParts ? 4 : 0)
                | (snap.animationOnly ? 8 : 0) | (snap.fighterRosterChanged ? 16 : 0) | (snap.initialState ? 32 : 0)));
        buf.putInt(receiverControlledShipId);

        int shipCount = Math.min(snap.ships.size(), 64);
        buf.put((byte) shipCount);
        for (int i = 0; i < shipCount; i++) {
            WorldSnapshot.ShipState s = snap.ships.get(i);
            int localTeam = MirrorMath.mapOwner(s.teamId, mirror);
            byte relPilotType = WorldSnapshot.PILOT_AI;
            if (s.pilotType != WorldSnapshot.PILOT_AI) {
                if (s.shipId == receiverControlledShipId) {
                    relPilotType = WorldSnapshot.PILOT_SELF;
                } else if (localTeam == 0) {
                    relPilotType = WorldSnapshot.PILOT_ALLY_PLAYER;
                } else {
                    relPilotType = WorldSnapshot.PILOT_ENEMY_PLAYER;
                }
            }
            buf.putInt(s.shipId);
            buf.putInt(s.carrierId);
            if (s.carrierId > 0) writeString(buf, s.fighterVariant);
            buf.put((byte) localTeam);
            buf.put(s.flags);
            buf.put((byte) (s.retreated ? 1 : 0));
            buf.put(relPilotType);
            writeString(buf, s.pilotName);
            buf.putFloat(MirrorMath.mapX(s.x, mirror));
            buf.putFloat(MirrorMath.mapY(s.y, mirror));
            buf.putFloat(MirrorMath.mapX(s.vx, mirror));
            buf.putFloat(MirrorMath.mapY(s.vy, mirror));
            buf.putFloat(MirrorMath.mapAngle(s.facing, mirror));
            buf.putFloat(s.angVel);
            buf.putFloat(s.hp);
            buf.putFloat(s.maxHp);
            buf.putFloat(s.currentCR);
            buf.putFloat(s.currFlux);
            buf.putFloat(s.hardFlux);
            buf.putFloat(s.maxFlux);
            buf.putFloat(MirrorMath.mapAngle(s.shieldFacing, mirror));
            buf.putFloat(s.shieldArc);
            buf.put(s.cloakState);
            if (s.cloakState >= 0) {
                buf.putFloat(s.cloakEffect);
                buf.putFloat(s.cloakCooldown);
            }
            buf.put(s.systemState);
            buf.putFloat(s.systemEffectLevel).putFloat(s.systemActiveProgress);
            buf.putShort(s.systemAmmo);
            buf.putFloat(s.systemCooldown);
            buf.putInt(s.systemTargetId);
            if (s.engineDamage.length > 255) throw new IllegalArgumentException("Engine slot limit");
            buf.put((byte) s.engineDamage.length).put(s.engineDamage);
            buf.putShort(s.engineMask);

            int wCount = Math.min(s.weapons.size(), 64);
            buf.put((byte) wCount);
            for (int w = 0; w < wCount; w++) {
                WorldSnapshot.WeaponState ws = s.weapons.get(w);
                buf.putShort((short) MirrorMath.quantizeAngle(MirrorMath.mapAngle(ws.currAngle, mirror)));
                boolean sendCooldown = s.shipId == receiverControlledShipId && ws.cooldownRemaining > 0f;
                buf.put((byte) (ws.flags | (ws.animationFrame >= 0 ? WIRE_ANIMATED_WEAPON : 0)
                        | (sendCooldown ? WIRE_WEAPON_COOLDOWN : 0) | (ws.intercepts.isEmpty() ? 0 : WIRE_BEAM_CONTACTS)));
                buf.putShort(ws.ammo);
                if (ws.animationFrame >= 0) buf.putShort(ws.animationFrame);
                if (sendCooldown) buf.putFloat(ws.cooldownRemaining);
                if (!ws.intercepts.isEmpty()) {
                    if (ws.intercepts.size() > MAX_BEAM_RAYS) throw new IllegalArgumentException("Beam ray limit");
                    buf.put((byte) ws.intercepts.size());
                    for (WorldSnapshot.BeamContact hit : ws.intercepts) {
                        buf.put((byte) hit.ray).putFloat(MirrorMath.mapX(hit.x, mirror)).putFloat(MirrorMath.mapY(hit.y, mirror));
                    }
                }
            }
        }

        int pCount = Math.min(snap.projSpawns.size(), 48);
        buf.put((byte) pCount);
        for (int i = 0; i < pCount; i++) {
            WorldSnapshot.ProjSpawnEvent p = snap.projSpawns.get(i);
            buf.putInt(p.projId);
            writeString(buf, p.weaponSpecId);
            boolean child = !p.childSpecId.isEmpty();
            writeString(buf, child ? p.childSpecId : p.projectileSpecId);
            buf.put((byte) ((child ? 1 : 0) | (p.inFlight ? 2 : 0)));
            buf.putFloat(MirrorMath.mapX(p.vx, mirror));
            buf.putFloat(MirrorMath.mapY(p.vy, mirror));
            buf.putInt(p.sourceShipId);
            buf.put(p.weaponIndex);
            buf.putFloat(MirrorMath.mapX(p.x, mirror));
            buf.putFloat(MirrorMath.mapY(p.y, mirror));
            buf.putFloat(MirrorMath.mapAngle(p.angle, mirror));
            buf.putFloat(MirrorMath.mapX(p.shipVx, mirror));
            buf.putFloat(MirrorMath.mapY(p.shipVy, mirror));
        }

        int poses = Math.min(48, snap.projectilePoses.size());
        buf.put((byte) poses);
        for (int i = 0; i < poses; i++) {
            WorldSnapshot.ProjectilePose p = snap.projectilePoses.get(i);
            buf.putInt(p.projId);
            buf.putFloat(MirrorMath.mapX(p.x, mirror));
            buf.putFloat(MirrorMath.mapY(p.y, mirror));
            buf.putFloat(MirrorMath.mapX(p.vx, mirror));
            buf.putFloat(MirrorMath.mapY(p.vy, mirror));
            buf.putFloat(MirrorMath.mapAngle(p.facing, mirror));
        }
        int ended = Math.min(48, snap.endedProjectiles.size());
        buf.put((byte) ended);
        for (int i = 0; i < ended; i++) buf.putInt(snap.endedProjectiles.get(i));

        int mCount = Math.min(snap.missiles.size(), 48);
        buf.put((byte) mCount);
        for (int i = 0; i < mCount; i++) {
            WorldSnapshot.MissileState m = snap.missiles.get(i);
            buf.putInt(m.missileId);
            buf.putInt(m.guidanceTarget);
            buf.putShort(m.muzzle).putFloat(m.flightTime).putFloat(m.fizzleTime).putFloat(m.alpha);
            buf.putFloat(m.angularVelocity);
            writeString(buf, m.projectileSpecId);
            writeString(buf, m.weaponSpecId);
            buf.putInt(m.sourceShipId);
            buf.put(m.weaponIndex);
            buf.put((byte) MirrorMath.mapOwner(m.teamId, mirror));
            buf.putFloat(MirrorMath.mapX(m.x, mirror));
            buf.putFloat(MirrorMath.mapY(m.y, mirror));
            buf.putFloat(MirrorMath.mapX(m.vx, mirror));
            buf.putFloat(MirrorMath.mapY(m.vy, mirror));
            buf.putFloat(MirrorMath.mapAngle(m.facing, mirror));
            buf.put(m.flags);
        }

        int aCount = Math.min(snap.armorDeltas.size(), 64);
        buf.putShort((short) aCount);
        for (int i = 0; i < aCount; i++) {
            WorldSnapshot.ArmorDelta a = snap.armorDeltas.get(i);
            buf.putInt(a.shipId);
            buf.put(a.cellX);
            buf.put(a.cellY);
            buf.putFloat(a.value);
        }

        int dCount = Math.min(snap.damageEvents.size(), 48);
        buf.put((byte) dCount);
        for (int i = 0; i < dCount; i++) {
            WorldSnapshot.DamageEvent d = snap.damageEvents.get(i);
            buf.putInt(d.eventId);
            buf.putInt(d.targetShipId);
            buf.putInt(d.sourceShipId);
            buf.putFloat(MirrorMath.mapX(d.x, mirror));
            buf.putFloat(MirrorMath.mapY(d.y, mirror));
            buf.putFloat(d.amount);
            buf.putFloat(d.hullX).putFloat(d.hullY);
            buf.put(d.hitType);
        }

        int eCount = Math.min(snap.explosions.size(), 48);
        buf.put((byte) eCount);
        for (int i = 0; i < eCount; i++) {
            WorldSnapshot.ExplosionEvent e = snap.explosions.get(i);
            buf.putInt(e.eventId);
            buf.putFloat(MirrorMath.mapX(e.x, mirror));
            buf.putFloat(MirrorMath.mapY(e.y, mirror));
            buf.putFloat(MirrorMath.mapX(e.vx, mirror));
            buf.putFloat(MirrorMath.mapY(e.vy, mirror));
            buf.putFloat(e.radius);
            buf.putFloat(e.duration);
            buf.put(e.r);
            buf.put(e.g);
            buf.put(e.b);
            buf.put(e.kind);
            buf.putInt(e.missileId);
            buf.putFloat(MirrorMath.mapAngle(e.facing, mirror));
        }

        writeTacticalState(buf, teamTactical, mirror);

        int nCount = Math.min(snap.notices.size(), 16);
        buf.put((byte) nCount);
        for (int i = 0; i < nCount; i++) {
            WorldSnapshot.NoticeEvent ne = snap.notices.get(i);
            buf.putInt(ne.eventId);
            writeString(buf, ne.text);
        }
    }

    private static int readCount(ByteBuffer buf, int maximum) {
        int count = buf.get() & 0xff;
        if (count > maximum) throw new IllegalArgumentException("Snapshot count exceeds limit");
        return count;
    }

    public static WorldSnapshot decodeSnapshot(ByteBuffer buf) {
        WorldSnapshot snap = new WorldSnapshot();
        snap.tick = buf.getInt();
        snap.battleEpoch = buf.getInt();
        snap.combatTime = buf.getFloat();
        snap.lastProcessedInputSeq = buf.getInt();
        snap.tacticalAck = buf.getInt();
        snap.battleState = buf.get();
        snap.teamACount = buf.get();
        snap.teamBCount = buf.get();
        byte snapshotFlags = buf.get();
        snap.initialState = (snapshotFlags & 32) != 0;
        snap.forcePositionReset = (snapshotFlags & 1) != 0;
        snap.moreParts = (snapshotFlags & 4) != 0;
        snap.animationOnly = (snapshotFlags & 8) != 0;
        snap.fighterRosterChanged = (snapshotFlags & 16) != 0;
        snap.missilesComplete = (snapshotFlags & 2) == 0;
        snap.controlledShipId = buf.getInt();

        int shipCount = readCount(buf, 64);
        for (int i = 0; i < shipCount; i++) {
            WorldSnapshot.ShipState s = new WorldSnapshot.ShipState();
            s.shipId = buf.getInt();
            s.carrierId = buf.getInt();
            if (s.carrierId > 0) s.fighterVariant = readString(buf);
            s.teamId = buf.get();
            s.flags = buf.get();
            s.retreated = buf.get() != 0;
            s.pilotType = buf.get();
            s.pilotName = readString(buf);
            s.x = buf.getFloat();
            s.y = buf.getFloat();
            s.vx = buf.getFloat();
            s.vy = buf.getFloat();
            s.facing = buf.getFloat();
            s.angVel = buf.getFloat();
            s.hp = buf.getFloat();
            s.maxHp = buf.getFloat();
            s.currentCR = buf.getFloat();
            s.currFlux = buf.getFloat();
            s.hardFlux = buf.getFloat();
            s.maxFlux = buf.getFloat();
            s.shieldFacing = buf.getFloat();
            s.shieldArc = buf.getFloat();
            s.cloakState = buf.get();
            if (s.cloakState >= 0) {
                s.cloakEffect = buf.getFloat();
                s.cloakCooldown = buf.getFloat();
            }
            s.systemState = buf.get();
            s.systemEffectLevel = buf.getFloat();
            s.systemActiveProgress = buf.getFloat();
            s.systemAmmo = buf.getShort();
            s.systemCooldown = buf.getFloat();
            s.systemTargetId = buf.getInt();
            int engineBytes = buf.get() & 255;
            if (engineBytes > 0) {
                s.engineDamage = new byte[engineBytes];
                buf.get(s.engineDamage);
            }
            s.engineMask = buf.getShort();

            int wCount = readCount(buf, 64);
            for (int w = 0; w < wCount; w++) {
                WorldSnapshot.WeaponState ws = new WorldSnapshot.WeaponState();
                ws.currAngle = MirrorMath.dequantizeAngle(buf.getShort() & 0xFFFF);
                int flags = buf.get() & 0xff;
                ws.flags = (byte) (flags & ~(WIRE_ANIMATED_WEAPON | WIRE_WEAPON_COOLDOWN | WIRE_BEAM_CONTACTS));
                ws.ammo = buf.getShort();
                if ((flags & WIRE_ANIMATED_WEAPON) != 0) ws.animationFrame = buf.getShort();
                if ((flags & WIRE_WEAPON_COOLDOWN) != 0) {
                    ws.cooldownRemaining = buf.getFloat();
                    if (!Float.isFinite(ws.cooldownRemaining) || ws.cooldownRemaining < 0f) throw new IllegalArgumentException("Invalid weapon cooldown");
                }
                if ((flags & WIRE_BEAM_CONTACTS) != 0) {
                    int contacts = readCount(buf, MAX_BEAM_RAYS);
                    ws.intercepts = new java.util.ArrayList<>(contacts);
                    for (int b = 0; b < contacts; b++) {
                        int ray = readCount(buf, MAX_BEAM_RAYS - 1);
                        float x = buf.getFloat(), y = buf.getFloat();
                        requireFinite(x, y);
                        ws.intercepts.add(new WorldSnapshot.BeamContact(ray, x, y));
                    }
                }
                s.weapons.add(ws);
            }
            snap.ships.add(s);
        }

        int pCount = readCount(buf, 48);
        for (int i = 0; i < pCount; i++) {
            WorldSnapshot.ProjSpawnEvent p = new WorldSnapshot.ProjSpawnEvent();
            p.projId = buf.getInt();
            p.weaponSpecId = readString(buf);
            p.projectileSpecId = readString(buf);
            int flags = buf.get() & 0xff;
            p.childSpecId = (flags & 1) == 0 ? "" : p.projectileSpecId;
            p.inFlight = (flags & 2) != 0;
            p.vx = buf.getFloat();
            p.vy = buf.getFloat();
            p.sourceShipId = buf.getInt();
            p.weaponIndex = buf.get();
            p.x = buf.getFloat();
            p.y = buf.getFloat();
            p.angle = buf.getFloat();
            p.shipVx = buf.getFloat();
            p.shipVy = buf.getFloat();
            snap.projSpawns.add(p);
        }

        int poses = readCount(buf, 48);
        for (int i = 0; i < poses; i++) {
            WorldSnapshot.ProjectilePose p = new WorldSnapshot.ProjectilePose();
            p.projId = buf.getInt();
            p.x = buf.getFloat();
            p.y = buf.getFloat();
            p.vx = buf.getFloat();
            p.vy = buf.getFloat();
            p.facing = buf.getFloat();
            snap.projectilePoses.add(p);
        }
        int ended = readCount(buf, 48);
        for (int i = 0; i < ended; i++) snap.endedProjectiles.add(buf.getInt());

        int mCount = readCount(buf, 48);
        for (int i = 0; i < mCount; i++) {
            WorldSnapshot.MissileState m = new WorldSnapshot.MissileState();
            m.missileId = buf.getInt();
            m.guidanceTarget = buf.getInt();
            m.muzzle = buf.getShort();
            m.flightTime = buf.getFloat();
            m.fizzleTime = buf.getFloat();
            m.alpha = buf.getFloat();
            m.angularVelocity = buf.getFloat();
            m.projectileSpecId = readString(buf);
            m.weaponSpecId = readString(buf);
            m.sourceShipId = buf.getInt();
            m.weaponIndex = buf.get();
            m.teamId = buf.get();
            m.x = buf.getFloat();
            m.y = buf.getFloat();
            m.vx = buf.getFloat();
            m.vy = buf.getFloat();
            m.facing = buf.getFloat();
            m.flags = buf.get();
            snap.missiles.add(m);
        }

        int aCount = buf.getShort() & 0xFFFF;
        if (aCount > 64) throw new IllegalArgumentException("Armor count exceeds limit");
        for (int i = 0; i < aCount; i++) {
            WorldSnapshot.ArmorDelta a = new WorldSnapshot.ArmorDelta();
            a.shipId = buf.getInt();
            a.cellX = buf.get();
            a.cellY = buf.get();
            a.value = buf.getFloat();
            snap.armorDeltas.add(a);
        }

        int dCount = readCount(buf, 48);
        for (int i = 0; i < dCount; i++) {
            WorldSnapshot.DamageEvent d = new WorldSnapshot.DamageEvent();
            d.eventId = buf.getInt();
            d.targetShipId = buf.getInt();
            d.sourceShipId = buf.getInt();
            d.x = buf.getFloat();
            d.y = buf.getFloat();
            d.amount = buf.getFloat();
            d.hullX = buf.getFloat();
            d.hullY = buf.getFloat();
            d.hitType = buf.get();
            snap.damageEvents.add(d);
        }

        int eCount = readCount(buf, 48);
        for (int i = 0; i < eCount; i++) {
            WorldSnapshot.ExplosionEvent e = new WorldSnapshot.ExplosionEvent();
            e.eventId = buf.getInt();
            e.x = buf.getFloat();
            e.y = buf.getFloat();
            e.vx = buf.getFloat();
            e.vy = buf.getFloat();
            e.radius = buf.getFloat();
            e.duration = buf.getFloat();
            e.r = buf.get();
            e.g = buf.get();
            e.b = buf.get();
            e.kind = buf.get();
            e.missileId = buf.getInt();
            e.facing = buf.getFloat();
            snap.explosions.add(e);
        }

        snap.teamTactical = readTacticalState(buf);
        int nCount = readCount(buf, 16);
        for (int i = 0; i < nCount; i++) {
            WorldSnapshot.NoticeEvent ne = new WorldSnapshot.NoticeEvent();
            ne.eventId = buf.getInt();
            ne.text = readString(buf);
            snap.notices.add(ne);
        }
        requireEnd(buf);
        return snap;
    }

    public static void encodePingPong(ByteBuffer buf, byte pktType, long nanos) {
        writeHeader(buf, pktType);
        buf.putLong(nanos);
    }

    public static long decodePingPong(ByteBuffer buf) {
        long value = buf.getLong();
        requireEnd(buf);
        return value;
    }

    public static void encodeSimple(ByteBuffer buf, byte pktType) {
        writeHeader(buf, pktType);
    }

    public static void encodeShadowSystem(ByteBuffer buf, byte pktType, ShadowCampaignState.ShadowSystemData data) {
        writeHeader(buf, pktType);
        data.encode(buf);
    }

    public static ShadowCampaignState.ShadowSystemData decodeShadowSystem(ByteBuffer buf) {
        ShadowCampaignState.ShadowSystemData d = ShadowCampaignState.ShadowSystemData.decode(buf);
        requireEnd(buf);
        return d;
    }

    public static void encodeShadowTick(ByteBuffer buf, byte pktType, ShadowCampaignState.ShadowTickData data) {
        writeHeader(buf, pktType);
        data.encode(buf);
    }

    public static ShadowCampaignState.ShadowTickData decodeShadowTick(ByteBuffer buf) {
        ShadowCampaignState.ShadowTickData d = ShadowCampaignState.ShadowTickData.decode(buf);
        requireEnd(buf);
        return d;
    }

    public static void encodeShadowCmd(ByteBuffer buf, byte pktType, ShadowCampaignState.ShadowCmd cmd) {
        writeHeader(buf, pktType);
        cmd.encode(buf);
    }

    public static ShadowCampaignState.ShadowCmd decodeShadowCmd(ByteBuffer buf) {
        ShadowCampaignState.ShadowCmd c = ShadowCampaignState.ShadowCmd.decode(buf);
        requireEnd(buf);
        return c;
    }

    public static void encodeShadowBattleResult(ByteBuffer buf, byte pktType, ShadowCampaignState.BattleResultData data) {
        writeHeader(buf, pktType);
        data.encode(buf);
    }

    public static ShadowCampaignState.BattleResultData decodeShadowBattleResult(ByteBuffer buf) {
        ShadowCampaignState.BattleResultData d = ShadowCampaignState.BattleResultData.decode(buf);
        requireEnd(buf);
        return d;
    }

    public static void encodeShadowMarketTx(ByteBuffer buf, byte pktType, ShadowMarketState.MarketTx tx) {
        writeHeader(buf, pktType);
        tx.encode(buf);
    }

    public static ShadowMarketState.MarketTx decodeShadowMarketTx(ByteBuffer buf) {
        ShadowMarketState.MarketTx tx = ShadowMarketState.MarketTx.decode(buf);
        requireEnd(buf);
        return tx;
    }

    public static void encodeSaveSync(ByteBuffer buf, byte pktType, SaveTransferState.SaveSyncMsg msg) {
        writeHeader(buf, pktType);
        msg.encode(buf);
    }

    public static SaveTransferState.SaveSyncMsg decodeSaveSync(ByteBuffer buf) {
        SaveTransferState.SaveSyncMsg msg = SaveTransferState.SaveSyncMsg.decode(buf);
        requireEnd(buf);
        return msg;
    }

    public static void encodeCoopPose(ByteBuffer buf, byte pktType, SameSaveState.CoopPoseData pose) {
        writeHeader(buf, pktType);
        pose.encode(buf);
    }

    public static SameSaveState.CoopPoseData decodeCoopPose(ByteBuffer buf) {
        SameSaveState.CoopPoseData pose = SameSaveState.CoopPoseData.decode(buf);
        requireEnd(buf);
        return pose;
    }

    public static void encodeCoopRoster(ByteBuffer buf, byte pktType, SameSaveState.CoopRosterData data) {
        writeHeader(buf, pktType);
        data.encode(buf);
    }

    public static SameSaveState.CoopRosterData decodeCoopRoster(ByteBuffer buf) {
        SameSaveState.CoopRosterData data = SameSaveState.CoopRosterData.decode(buf);
        requireEnd(buf);
        return data;
    }

    public static void encodeEconDelta(ByteBuffer buf, byte pktType, EconSyncState.EconDeltaPacket delta) {
        writeHeader(buf, pktType);
        delta.encode(buf);
    }

    public static EconSyncState.EconDeltaPacket decodeEconDelta(ByteBuffer buf) {
        EconSyncState.EconDeltaPacket delta = EconSyncState.EconDeltaPacket.decode(buf);
        requireEnd(buf);
        return delta;
    }

    public static void encodeRelDelta(ByteBuffer buf, byte pktType, FactionRelState.RelDeltaPacket delta) {
        writeHeader(buf, pktType);
        delta.encode(buf);
    }

    public static FactionRelState.RelDeltaPacket decodeRelDelta(ByteBuffer buf) {
        FactionRelState.RelDeltaPacket delta = FactionRelState.RelDeltaPacket.decode(buf);
        requireEnd(buf);
        return delta;
    }

    private NetProtocol() {}
}
