package ssmp.protocol;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

public final class FactionRelState {
    public static final int MAX_ENTRIES = 512;

    private FactionRelState() {}

    public static final class RelEntry {
        public String factionA = "";
        public String factionB = "";
        public float value;
    }

    public static final class RelDeltaPacket {
        public int targetPlayerId;
        public int seq;
        public boolean fullSync;
        public final List<RelEntry> entries = new ArrayList<>();

        public void encode(ByteBuffer buf) {
            buf.putInt(targetPlayerId);
            buf.putInt(seq);
            buf.put((byte) (fullSync ? 1 : 0));
            int count = Math.min(MAX_ENTRIES, entries.size());
            buf.putShort((short) count);
            for (int i = 0; i < count; i++) {
                RelEntry e = entries.get(i);
                NetProtocol.writeString(buf, e.factionA);
                NetProtocol.writeString(buf, e.factionB);
                float val = e.value;
                if (!Float.isFinite(val)) val = 0f;
                else if (val < -1f) val = -1f;
                else if (val > 1f) val = 1f;
                buf.putFloat(val);
            }
        }

        public static RelDeltaPacket decode(ByteBuffer buf) {
            RelDeltaPacket pkt = new RelDeltaPacket();
            pkt.targetPlayerId = buf.getInt();
            pkt.seq = buf.getInt();
            pkt.fullSync = buf.get() != 0;
            int count = buf.getShort() & 0xFFFF;
            if (count > MAX_ENTRIES) {
                throw new IllegalArgumentException("Faction rel count exceeds limit: " + count);
            }
            for (int i = 0; i < count; i++) {
                RelEntry e = new RelEntry();
                e.factionA = NetProtocol.readString(buf);
                e.factionB = NetProtocol.readString(buf);
                e.value = buf.getFloat();
                if (!Float.isFinite(e.value) || e.value < -1.001f || e.value > 1.001f) {
                    throw new IllegalArgumentException("Invalid relationship value: " + e.value);
                }
                pkt.entries.add(e);
            }
            return pkt;
        }
    }
}