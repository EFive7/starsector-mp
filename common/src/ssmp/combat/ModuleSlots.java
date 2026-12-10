package ssmp.combat;

import com.fs.starfarer.api.combat.ShipAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ModuleSlots {
    private static final int MODULE_BASE = 1 << 30;
    private static final int SLOTS_PER_SHIP = 1024;

    private ModuleSlots() {}

    public static int parentId(int moduleId) {
        return (moduleId - MODULE_BASE) / SLOTS_PER_SHIP;
    }

    public static Map<Integer, ShipAPI> attachedTo(int parentId, ShipAPI parent) {
        List<ShipAPI> children = parent.getChildModulesCopy();
        if (children == null || children.isEmpty()) return Collections.emptyMap();
        List<String> slots = new ArrayList<>(parent.getVariant().getModuleSlots());
        Collections.sort(slots);
        Map<Integer, ShipAPI> modules = new LinkedHashMap<>();
        for (ShipAPI child : children) {
            if (child.getStationSlot() == null) continue;
            int slot = Collections.binarySearch(slots, child.getStationSlot().getId());
            if (slot >= 0 && slot < SLOTS_PER_SHIP) modules.put(MODULE_BASE + parentId * SLOTS_PER_SHIP + slot, child);
        }
        return modules;
    }
}
