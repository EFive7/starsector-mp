package ssmp.protocol;

import java.util.ArrayList;
import java.util.List;

public final class TacticalState {
    public static final byte TARGET_WAYPOINT = 0;
    public static final byte TARGET_SHIP     = 1;

    public int version;
    public boolean fullAssault;
    public final List<AssignmentEntry> assignments = new ArrayList<>();

    public static final class AssignmentEntry {
        public byte assignmentTypeOrdinal;
        public byte targetKind;
        public int targetShipId;
        public float targetX;
        public float targetY;
        public final List<Integer> assignedShipIds = new ArrayList<>();

        public AssignmentEntry copy(boolean mirror) {
            AssignmentEntry out = new AssignmentEntry();
            out.assignmentTypeOrdinal = assignmentTypeOrdinal;
            out.targetKind = targetKind;
            out.targetShipId = targetShipId;
            out.targetX = MirrorMath.mapX(targetX, mirror);
            out.targetY = MirrorMath.mapY(targetY, mirror);
            out.assignedShipIds.addAll(assignedShipIds);
            return out;
        }
    }

    public static final int MAX_BYTES = 16384;
    public static final int MAX_ORDERS = 512, MAX_MEMBERS = 381;

    public int wireBytes() {
        int size = 7;
        if (assignments.size() > MAX_ORDERS) return Integer.MAX_VALUE;
        for (AssignmentEntry a : assignments) {
            if (a.assignedShipIds.size() > MAX_MEMBERS) return Integer.MAX_VALUE;
            size += 16 + 4 * a.assignedShipIds.size();
        }
        return size;
    }

    private AssignmentEntry find(AssignmentEntry key) {
        for (AssignmentEntry a : assignments) {
            if (a.assignmentTypeOrdinal != key.assignmentTypeOrdinal || a.targetKind != key.targetKind) continue;
            if (a.targetKind == TARGET_SHIP ? a.targetShipId == key.targetShipId :
                    a.targetX == key.targetX && a.targetY == key.targetY) return a;
        }
        return null;
    }

    public static TacticalState merge(TacticalState base, TacticalState edited, TacticalState current) {
        TacticalState merged = current.copyMirrored(false);
        if (edited.fullAssault != base.fullAssault) merged.fullAssault = edited.fullAssault;
        for (AssignmentEntry old : base.assignments) {
            AssignmentEntry after = edited.find(old), dest = merged.find(old);
            if (dest == null) continue;
            for (int id : old.assignedShipIds) {
                if (after == null || !after.assignedShipIds.contains(id)) dest.assignedShipIds.remove(Integer.valueOf(id));
            }
            if (after == null && dest.assignedShipIds.isEmpty()) merged.assignments.remove(dest);
        }
        for (AssignmentEntry after : edited.assignments) {
            AssignmentEntry old = base.find(after), dest = merged.find(after);
            if (dest == null && (old == null || !old.assignedShipIds.containsAll(after.assignedShipIds))) {
                dest = after.copy(false);
                dest.assignedShipIds.clear();
                merged.assignments.add(dest);
            }
            if (dest == null) continue;
            for (int id : after.assignedShipIds) {
                if (old != null && old.assignedShipIds.contains(id)) continue;
                for (AssignmentEntry other : merged.assignments) other.assignedShipIds.remove(Integer.valueOf(id));
                dest.assignedShipIds.add(id);
            }
        }
        return merged;
    }

    public int computeContentHash() {
        int h = fullAssault ? 131 : 17;
        for (int i = 0; i < assignments.size(); i++) {
            AssignmentEntry a = assignments.get(i);
            h = 31 * h + (a.assignmentTypeOrdinal & 0xFF);
            h = 31 * h + (a.targetKind & 0xFF);
            if (a.targetKind == TARGET_SHIP) {
                h = 31 * h + a.targetShipId;
            } else {
                h = 31 * h + Float.floatToIntBits(a.targetX + 0f);
                h = 31 * h + Float.floatToIntBits(a.targetY + 0f);
            }
            for (int j = 0; j < a.assignedShipIds.size(); j++) {
                h = 31 * h + a.assignedShipIds.get(j).intValue();
            }
        }
        return h;
    }

    public TacticalState copyMirrored(boolean mirror) {
        TacticalState out = new TacticalState();
        out.version = this.version;
        out.fullAssault = this.fullAssault;
        for (AssignmentEntry entry : assignments) out.assignments.add(entry.copy(mirror));
        return out;
    }
}
