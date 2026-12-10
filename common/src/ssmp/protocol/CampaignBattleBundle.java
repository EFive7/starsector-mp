package ssmp.protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class CampaignBattleBundle {
    private static final int MAGIC = 0x53534342;
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_STRINGS = 16384;
    private static final int MAX_MEMBERS = 381;
    public static final int DEFAULT_CHUNK_BYTES = 32768;

    public static final class PersonData {
        public String firstName = "";
        public String lastName = "";
        public byte genderOrdinal = 2;
        public String personalityId = "steady";
        public String aiCoreId = "";
        public int level = 1;
        public final Map<String, Float> skills = new LinkedHashMap<>();
    }

    public static final class WeaponGroupData {
        public byte typeOrdinal;
        public boolean autofire;
        public final List<String> slots = new ArrayList<>();
    }

    public static final class VariantData {
        public String hullId = "";
        public String variantId = "";
        public String displayName = "";
        public int fluxVents;
        public int fluxCapacitors;
        public final Map<String, String> weapons = new LinkedHashMap<>();
        public final List<WeaponGroupData> weaponGroups = new ArrayList<>();
        public final List<String> regularMods = new ArrayList<>();
        public final List<String> permaMods = new ArrayList<>();
        public final List<String> sMods = new ArrayList<>();
        public final List<String> sModdedBuiltIns = new ArrayList<>();
        public final List<String> suppressedMods = new ArrayList<>();
        public final List<String> wings = new ArrayList<>();
        public final Map<String, VariantData> modules = new LinkedHashMap<>();
    }

    public static final class MemberData {
        public int shipId;
        public byte teamId;
        public String memberId = "";
        public String shipName = "";
        public String personalityOverride = "";
        public boolean flagship;
        public boolean ally;
        public float spawnX;
        public float spawnY;
        public float spawnFacing;
        public float hullFraction = 1f;
        public float cr = 0.7f;
        public VariantData variant = new VariantData();
        public PersonData captain;
    }

    public float mapHalfWidth = FleetRoster.MAP_HALF_WIDTH;
    public float mapHalfHeight = FleetRoster.MAP_HALF_HEIGHT;
    public PersonData teamACommander;
    public PersonData teamBCommander;
    public final List<MemberData> members = new ArrayList<>();

    private static final class Writer {
        private byte[] buf = new byte[4096];
        private int pos = 0;

        private void ensure(int extra) {
            if (pos + extra <= buf.length) return;
            int next = Math.max(buf.length * 2, pos + extra);
            if (next > MAX_BYTES) throw new IllegalStateException("Bundle too large");
            buf = Arrays.copyOf(buf, next);
        }

        void putByte(int v) {
            ensure(1);
            buf[pos++] = (byte) v;
        }

        void putShort(int v) {
            ensure(2);
            buf[pos++] = (byte) (v >>> 8);
            buf[pos++] = (byte) v;
        }

        void putInt(int v) {
            ensure(4);
            buf[pos++] = (byte) (v >>> 24);
            buf[pos++] = (byte) (v >>> 16);
            buf[pos++] = (byte) (v >>> 8);
            buf[pos++] = (byte) v;
        }

        void putFloat(float v) {
            putInt(Float.floatToIntBits(v));
        }

        void putBytes(byte[] data) {
            ensure(data.length);
            System.arraycopy(data, 0, buf, pos, data.length);
            pos += data.length;
        }

        byte[] toByteArray() {
            return Arrays.copyOf(buf, pos);
        }
    }

    public byte[] toCompressedBytes() throws IOException {
        if (members.size() > MAX_MEMBERS) {
            throw new IllegalArgumentException("Too many members: " + members.size());
        }
        List<String> pool = new ArrayList<>();
        Map<String, Integer> poolIdx = new LinkedHashMap<>();
        collectStrings(pool, poolIdx);
        if (pool.size() > MAX_STRINGS) {
            throw new IllegalArgumentException("String table exceeds limit: " + pool.size());
        }

        Writer w = new Writer();
        w.putInt(MAGIC);
        w.putInt(pool.size());
        for (String s : pool) {
            byte[] utf = s.getBytes(StandardCharsets.UTF_8);
            if (utf.length > 65535) throw new IOException("String too long");
            w.putShort(utf.length);
            w.putBytes(utf);
        }

        w.putFloat(mapHalfWidth);
        w.putFloat(mapHalfHeight);
        writePerson(w, poolIdx, teamACommander);
        writePerson(w, poolIdx, teamBCommander);
        w.putShort(members.size());
        for (MemberData m : members) {
            writeMember(w, poolIdx, m);
        }
        return w.toByteArray();
    }

    public static CampaignBattleBundle fromCompressedBytes(byte[] compressed) throws IOException {
        if (compressed == null || compressed.length < 12 || compressed.length > MAX_BYTES) {
            throw new IOException("Invalid bundle payload size");
        }
        ByteBuffer buf = ByteBuffer.wrap(compressed);
        if (buf.getInt() != MAGIC) throw new IOException("Invalid bundle magic");
        int strCount = buf.getInt();
        if (strCount < 0 || strCount > MAX_STRINGS) throw new IOException("Invalid string table size");
        String[] pool = new String[strCount];
        for (int i = 0; i < strCount; i++) {
            if (buf.remaining() < 2) throw new IOException("Truncated string");
            int len = buf.getShort() & 0xFFFF;
            if (buf.remaining() < len) throw new IOException("Truncated string bytes");
            byte[] utf = new byte[len];
            buf.get(utf);
            pool[i] = new String(utf, StandardCharsets.UTF_8);
        }

        CampaignBattleBundle b = new CampaignBattleBundle();
        b.mapHalfWidth = buf.getFloat();
        b.mapHalfHeight = buf.getFloat();
        if (!Float.isFinite(b.mapHalfWidth) || !Float.isFinite(b.mapHalfHeight)
                || b.mapHalfWidth <= 0f || b.mapHalfHeight <= 0f) {
            throw new IOException("Invalid map dimensions");
        }
        b.teamACommander = readPerson(buf, pool);
        b.teamBCommander = readPerson(buf, pool);
        int mCount = buf.getShort() & 0xFFFF;
        if (mCount > MAX_MEMBERS) throw new IOException("Too many members");
        for (int i = 0; i < mCount; i++) {
            b.members.add(readMember(buf, pool));
        }
        if (buf.hasRemaining()) throw new IOException("Trailing bundle bytes");
        return b;
    }

    public static List<byte[]> splitChunks(byte[] data, int maxChunkBytes) {
        int size = Math.max(1024, maxChunkBytes);
        List<byte[]> chunks = new ArrayList<>();
        if (data == null || data.length == 0) return chunks;
        for (int offset = 0; offset < data.length; offset += size) {
            int len = Math.min(size, data.length - offset);
            chunks.add(Arrays.copyOfRange(data, offset, offset + len));
        }
        return chunks;
    }

    public static byte[] joinChunks(byte[][] parts) throws IOException {
        if (parts == null || parts.length == 0) throw new IOException("Empty chunks");
        int total = 0;
        for (byte[] p : parts) {
            if (p == null) throw new IOException("Missing chunk");
            total += p.length;
            if (total > MAX_BYTES) throw new IOException("Reassembled bundle too large");
        }
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, pos, p.length);
            pos += p.length;
        }
        return out;
    }

    public static final class ChunkAssembler {
        private int epoch = -1;
        private int bundleId = -1;
        private int totalParts = 0;
        private int received = 0;
        private int assembledBytes = 0;
        private byte[][] parts;

        public void reset() {
            epoch = -1;
            bundleId = -1;
            totalParts = 0;
            received = 0;
            assembledBytes = 0;
            parts = null;
        }

        public byte[] offer(int epoch, int bundleId, short partIndex, short totalParts, byte[] chunk) throws IOException {
            int count = totalParts & 0xFFFF;
            int idx = partIndex & 0xFFFF;
            if (count <= 0 || count > 256 || idx >= count || chunk == null) {
                throw new IOException("Invalid campaign chunk header");
            }
            if (this.epoch != epoch || this.bundleId != bundleId || this.totalParts != count || parts == null) {
                this.epoch = epoch;
                this.bundleId = bundleId;
                this.totalParts = count;
                this.received = 0;
                this.assembledBytes = 0;
                this.parts = new byte[count][];
            }
            if (parts[idx] == null) {
                if (assembledBytes + chunk.length > MAX_BYTES) {
                    reset();
                    throw new IOException("Campaign bundle exceeds limit");
                }
                parts[idx] = chunk;
                assembledBytes += chunk.length;
                received++;
            }
            if (received < this.totalParts) return null;
            byte[] joined = joinChunks(parts);
            reset();
            return joined;
        }
    }

    private void collectStrings(List<String> pool, Map<String, Integer> idx) {
        internPerson(pool, idx, teamACommander);
        internPerson(pool, idx, teamBCommander);
        for (MemberData m : members) {
            intern(pool, idx, m.memberId);
            intern(pool, idx, m.shipName);
            intern(pool, idx, m.personalityOverride);
            internVariant(pool, idx, m.variant);
            internPerson(pool, idx, m.captain);
        }
    }

    private static void intern(List<String> pool, Map<String, Integer> idx, String s) {
        String safe = s == null ? "" : s;
        if (!idx.containsKey(safe)) {
            idx.put(safe, pool.size());
            pool.add(safe);
        }
    }

    private static void internPerson(List<String> pool, Map<String, Integer> idx, PersonData p) {
        if (p == null) return;
        intern(pool, idx, p.firstName);
        intern(pool, idx, p.lastName);
        intern(pool, idx, p.personalityId);
        intern(pool, idx, p.aiCoreId);
        for (String skill : p.skills.keySet()) intern(pool, idx, skill);
    }

    private static void internVariant(List<String> pool, Map<String, Integer> idx, VariantData v) {
        if (v == null) return;
        intern(pool, idx, v.hullId);
        intern(pool, idx, v.variantId);
        intern(pool, idx, v.displayName);
        for (Map.Entry<String, String> e : v.weapons.entrySet()) {
            intern(pool, idx, e.getKey());
            intern(pool, idx, e.getValue());
        }
        for (WeaponGroupData g : v.weaponGroups) {
            for (String slot : g.slots) intern(pool, idx, slot);
        }
        for (String s : v.regularMods) intern(pool, idx, s);
        for (String s : v.permaMods) intern(pool, idx, s);
        for (String s : v.sMods) intern(pool, idx, s);
        for (String s : v.sModdedBuiltIns) intern(pool, idx, s);
        for (String s : v.suppressedMods) intern(pool, idx, s);
        for (String s : v.wings) intern(pool, idx, s);
        for (Map.Entry<String, VariantData> e : v.modules.entrySet()) {
            intern(pool, idx, e.getKey());
            internVariant(pool, idx, e.getValue());
        }
    }

    private static void writeStrRef(Writer w, Map<String, Integer> idx, String s) {
        Integer i = idx.get(s == null ? "" : s);
        w.putShort(i == null ? 0 : i.intValue());
    }

    private static String readStrRef(ByteBuffer buf, String[] pool) throws IOException {
        int i = buf.getShort() & 0xFFFF;
        if (i >= pool.length) throw new IOException("Invalid string ref");
        return pool[i];
    }

    private static void writePerson(Writer w, Map<String, Integer> idx, PersonData p) {
        if (p == null) {
            w.putByte(0);
            return;
        }
        w.putByte(1);
        writeStrRef(w, idx, p.firstName);
        writeStrRef(w, idx, p.lastName);
        w.putByte(p.genderOrdinal);
        writeStrRef(w, idx, p.personalityId);
        writeStrRef(w, idx, p.aiCoreId);
        w.putShort(p.level);
        w.putShort(p.skills.size());
        for (Map.Entry<String, Float> e : p.skills.entrySet()) {
            writeStrRef(w, idx, e.getKey());
            w.putFloat(e.getValue() == null ? 0f : e.getValue());
        }
    }

    private static PersonData readPerson(ByteBuffer buf, String[] pool) throws IOException {
        if (buf.get() == 0) return null;
        PersonData p = new PersonData();
        p.firstName = readStrRef(buf, pool);
        p.lastName = readStrRef(buf, pool);
        p.genderOrdinal = buf.get();
        p.personalityId = readStrRef(buf, pool);
        p.aiCoreId = readStrRef(buf, pool);
        p.level = buf.getShort() & 0xFFFF;
        int skillCount = buf.getShort() & 0xFFFF;
        if (skillCount > 256) throw new IOException("Too many skills");
        for (int i = 0; i < skillCount; i++) {
            p.skills.put(readStrRef(buf, pool), buf.getFloat());
        }
        return p;
    }

    private static void writeStringList(Writer w, Map<String, Integer> idx, List<String> list) {
        w.putShort(list.size());
        for (String s : list) writeStrRef(w, idx, s);
    }

    private static void readStringList(ByteBuffer buf, String[] pool, List<String> out, int limit) throws IOException {
        int n = buf.getShort() & 0xFFFF;
        if (n > limit) throw new IOException("List too large");
        for (int i = 0; i < n; i++) out.add(readStrRef(buf, pool));
    }

    private static void writeVariant(Writer w, Map<String, Integer> idx, VariantData v, int depth) {
        if (v == null || depth > 4) {
            w.putByte(0);
            return;
        }
        w.putByte(1);
        writeStrRef(w, idx, v.hullId);
        writeStrRef(w, idx, v.variantId);
        writeStrRef(w, idx, v.displayName);
        w.putShort(v.fluxVents);
        w.putShort(v.fluxCapacitors);
        w.putShort(v.weapons.size());
        for (Map.Entry<String, String> e : v.weapons.entrySet()) {
            writeStrRef(w, idx, e.getKey());
            writeStrRef(w, idx, e.getValue());
        }
        w.putShort(v.weaponGroups.size());
        for (WeaponGroupData g : v.weaponGroups) {
            w.putByte(g.typeOrdinal);
            w.putByte(g.autofire ? 1 : 0);
            writeStringList(w, idx, g.slots);
        }
        writeStringList(w, idx, v.regularMods);
        writeStringList(w, idx, v.permaMods);
        writeStringList(w, idx, v.sMods);
        writeStringList(w, idx, v.sModdedBuiltIns);
        writeStringList(w, idx, v.suppressedMods);
        writeStringList(w, idx, v.wings);
        w.putShort(v.modules.size());
        for (Map.Entry<String, VariantData> e : v.modules.entrySet()) {
            writeStrRef(w, idx, e.getKey());
            writeVariant(w, idx, e.getValue(), depth + 1);
        }
    }

    private static VariantData readVariant(ByteBuffer buf, String[] pool, int depth) throws IOException {
        if (buf.get() == 0) return null;
        if (depth > 4) throw new IOException("Module nesting too deep");
        VariantData v = new VariantData();
        v.hullId = readStrRef(buf, pool);
        v.variantId = readStrRef(buf, pool);
        v.displayName = readStrRef(buf, pool);
        v.fluxVents = buf.getShort() & 0xFFFF;
        v.fluxCapacitors = buf.getShort() & 0xFFFF;
        int wCount = buf.getShort() & 0xFFFF;
        if (wCount > 256) throw new IOException("Too many weapons");
        for (int i = 0; i < wCount; i++) {
            v.weapons.put(readStrRef(buf, pool), readStrRef(buf, pool));
        }
        int gCount = buf.getShort() & 0xFFFF;
        if (gCount > 64) throw new IOException("Too many weapon groups");
        for (int i = 0; i < gCount; i++) {
            WeaponGroupData g = new WeaponGroupData();
            g.typeOrdinal = buf.get();
            g.autofire = buf.get() != 0;
            readStringList(buf, pool, g.slots, 256);
            v.weaponGroups.add(g);
        }
        readStringList(buf, pool, v.regularMods, 256);
        readStringList(buf, pool, v.permaMods, 256);
        readStringList(buf, pool, v.sMods, 256);
        readStringList(buf, pool, v.sModdedBuiltIns, 256);
        readStringList(buf, pool, v.suppressedMods, 256);
        readStringList(buf, pool, v.wings, 64);
        int modCount = buf.getShort() & 0xFFFF;
        if (modCount > 64) throw new IOException("Too many modules");
        for (int i = 0; i < modCount; i++) {
            String slot = readStrRef(buf, pool);
            VariantData sub = readVariant(buf, pool, depth + 1);
            if (sub != null) v.modules.put(slot, sub);
        }
        return v;
    }

    private static void writeMember(Writer w, Map<String, Integer> idx, MemberData m) {
        w.putInt(m.shipId);
        w.putByte(m.teamId);
        writeStrRef(w, idx, m.memberId);
        writeStrRef(w, idx, m.shipName);
        writeStrRef(w, idx, m.personalityOverride);
        w.putByte((m.flagship ? 1 : 0) | (m.ally ? 2 : 0));
        w.putFloat(m.spawnX);
        w.putFloat(m.spawnY);
        w.putFloat(m.spawnFacing);
        w.putFloat(m.hullFraction);
        w.putFloat(m.cr);
        writeVariant(w, idx, m.variant, 0);
        writePerson(w, idx, m.captain);
    }

    private static MemberData readMember(ByteBuffer buf, String[] pool) throws IOException {
        MemberData m = new MemberData();
        m.shipId = buf.getInt();
        m.teamId = buf.get();
        m.memberId = readStrRef(buf, pool);
        m.shipName = readStrRef(buf, pool);
        m.personalityOverride = readStrRef(buf, pool);
        int flags = buf.get() & 0xFF;
        m.flagship = (flags & 1) != 0;
        m.ally = (flags & 2) != 0;
        m.spawnX = buf.getFloat();
        m.spawnY = buf.getFloat();
        m.spawnFacing = buf.getFloat();
        m.hullFraction = buf.getFloat();
        m.cr = buf.getFloat();
        if (!Float.isFinite(m.spawnX) || !Float.isFinite(m.spawnY) || !Float.isFinite(m.spawnFacing)
                || !Float.isFinite(m.hullFraction) || !Float.isFinite(m.cr)) {
            throw new IOException("Invalid member numbers");
        }
        m.variant = readVariant(buf, pool, 0);
        if (m.variant == null) throw new IOException("Missing variant");
        m.captain = readPerson(buf, pool);
        return m;
    }
}
