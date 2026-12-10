package ssmp.combat;

import com.fs.starfarer.api.combat.ShipEngineControllerAPI;
import com.fs.starfarer.api.combat.ShipEngineControllerAPI.ShipEngineAPI;
import java.util.Arrays;
import java.util.List;

public final class EngineDamage {
    public static final byte[] UNDAMAGED = new byte[0];

    private EngineDamage() {}

    public static byte[] capture(ShipEngineControllerAPI controller) {
        if (controller == null) return UNDAMAGED;
        List<ShipEngineAPI> engines = controller.getShipEngines();
        if (engines == null) return UNDAMAGED;
        byte[] result = UNDAMAGED;
        int used = 0;
        for (int i = 0; i < engines.size(); i++) {
            ShipEngineAPI engine = engines.get(i);
            int damage = engine.isPermanentlyDisabled() ? 2 : engine.isDisabled() ? 1 : 0;
            if (damage == 0) continue;
            if (result == UNDAMAGED) result = new byte[(engines.size() + 3) / 4];
            used = i / 4 + 1;
            result[i / 4] |= (byte) (damage << (2 * (i % 4)));
        }
        return used == result.length ? result : Arrays.copyOf(result, used);
    }

    public static void apply(ShipEngineControllerAPI controller, byte[] snapshot) {
        if (controller == null) return;
        List<ShipEngineAPI> engines = controller.getShipEngines();
        if (engines == null) return;
        if (snapshot == null) snapshot = UNDAMAGED;
        for (int i = 0; i < engines.size(); i++) {
            int damage = i / 4 < snapshot.length ? (snapshot[i / 4] >>> (2 * (i % 4))) & 3 : 0;
            ShipEngineAPI engine = engines.get(i);
            if (damage != 2 && engine.isPermanentlyDisabled()) engine.repair();
            if (damage == 2 && !engine.isPermanentlyDisabled()) engine.disable(true);
            if (damage == 1 && !engine.isDisabled()) engine.disable(false);
            if (damage == 0 && engine.isDisabled()) engine.repair();
        }
    }
}
