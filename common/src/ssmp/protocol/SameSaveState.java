package ssmp.protocol;

import java.nio.ByteBuffer;

public final class SameSaveState {
    public static final int MAX_BUNDLE_BYTES = 48000;

    private SameSaveState() {}

    private static void requireFinite(float v) {
        if (!Float.isFinite(v)) {
            throw new IllegalArgumentException("Non-finite float in SameSaveState");
        }
    }

    public static final class CoopPoseData {
        public int fromPlayerId;
        public String fromPlayerName = "";
        public String locationId = "";
        public boolean hyperspace;
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float facing;
        public byte abilityFlags;
        public boolean moving;

        public void encode(ByteBuffer buf) {
            requireFinite(x);
            requireFinite(y);
            requireFinite(vx);
            requireFinite(vy);
            requireFinite(facing);
            buf.putInt(fromPlayerId);
            NetProtocol.writeString(buf, fromPlayerName);
            NetProtocol.writeString(buf, locationId);
            buf.put((byte) (hyperspace ? 1 : 0));
            buf.putFloat(x);
            buf.putFloat(y);
            buf.putFloat(vx);
            buf.putFloat(vy);
            buf.putFloat(facing);
            buf.put(abilityFlags);
            buf.put((byte) (moving ? 1 : 0));
        }

        public static CoopPoseData decode(ByteBuffer buf) {
            CoopPoseData d = new CoopPoseData();
            d.fromPlayerId = buf.getInt();
            d.fromPlayerName = NetProtocol.readString(buf);
            d.locationId = NetProtocol.readString(buf);
            d.hyperspace = buf.get() != 0;
            d.x = buf.getFloat();
            d.y = buf.getFloat();
            d.vx = buf.getFloat();
            d.vy = buf.getFloat();
            d.facing = buf.getFloat();
            requireFinite(d.x);
            requireFinite(d.y);
            requireFinite(d.vx);
            requireFinite(d.vy);
            requireFinite(d.facing);
            d.abilityFlags = buf.get();
            d.moving = buf.get() != 0;
            return d;
        }
    }

    public static final class CoopRosterData {
        public int targetPlayerId;
        public int rosterVersion;
        public boolean hasTaskForce;
        public boolean forceTeleport;
        public String locationId = "";
        public boolean hyperspace;
        public float x;
        public float y;
        public float credits;
        public float supplies;
        public float fuel;
        public int crew;
        public byte[] bundleBytes = new byte[0];

        public void encode(ByteBuffer buf) {
            requireFinite(x);
            requireFinite(y);
            requireFinite(credits);
            requireFinite(supplies);
            requireFinite(fuel);
            buf.putInt(targetPlayerId);
            buf.putInt(rosterVersion);
            buf.put((byte) (hasTaskForce ? 1 : 0));
            buf.put((byte) (forceTeleport ? 1 : 0));
            NetProtocol.writeString(buf, locationId);
            buf.put((byte) (hyperspace ? 1 : 0));
            buf.putFloat(x);
            buf.putFloat(y);
            buf.putFloat(credits);
            buf.putFloat(supplies);
            buf.putFloat(fuel);
            buf.putInt(crew);
            int len = bundleBytes != null ? bundleBytes.length : 0;
            if (len < 0 || len > MAX_BUNDLE_BYTES) {
                throw new IllegalArgumentException("CoopRoster bundleBytes exceeds limit: " + len);
            }
            buf.putInt(len);
            if (len > 0) {
                buf.put(bundleBytes, 0, len);
            }
        }

        public static CoopRosterData decode(ByteBuffer buf) {
            CoopRosterData d = new CoopRosterData();
            d.targetPlayerId = buf.getInt();
            d.rosterVersion = buf.getInt();
            d.hasTaskForce = buf.get() != 0;
            d.forceTeleport = buf.get() != 0;
            d.locationId = NetProtocol.readString(buf);
            d.hyperspace = buf.get() != 0;
            d.x = buf.getFloat();
            d.y = buf.getFloat();
            d.credits = buf.getFloat();
            d.supplies = buf.getFloat();
            d.fuel = buf.getFloat();
            requireFinite(d.x);
            requireFinite(d.y);
            requireFinite(d.credits);
            requireFinite(d.supplies);
            requireFinite(d.fuel);
            d.crew = buf.getInt();
            int len = buf.getInt();
            if (len < 0 || len > MAX_BUNDLE_BYTES || len > buf.remaining()) {
                throw new IllegalArgumentException("Invalid CoopRoster bundle length: " + len);
            }
            d.bundleBytes = new byte[len];
            if (len > 0) {
                buf.get(d.bundleBytes);
            }
            return d;
        }
    }
}
