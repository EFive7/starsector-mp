package ssmp.client;

import com.fs.starfarer.api.combat.BaseCombatLayeredRenderingPlugin;
import com.fs.starfarer.api.combat.BeamAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;
import ssmp.protocol.WorldSnapshot;

final class BeamInterceptRenderer extends BaseCombatLayeredRenderingPlugin {
    private final Map<WeaponAPI, List<WorldSnapshot.BeamContact>> active = new IdentityHashMap<>();
    private final Map<WeaponAPI, List<WorldSnapshot.BeamContact>> thisFrame = new IdentityHashMap<>();
    private final Map<BeamAPI, Vector2f> originalEnds = new IdentityHashMap<>();
    private final EnumSet<CombatEngineLayers> layers = EnumSet.of(CombatEngineLayers.BELOW_PLANETS, CombatEngineLayers.JUST_BELOW_WIDGETS);

    void beginFrame() { thisFrame.clear(); }

    void accept(ShipAPI ship, WorldSnapshot.ShipState state) {
        List<WeaponAPI> weapons = ship.getAllWeapons();
        for (int i = 0; i < Math.min(weapons.size(), state.weapons.size()); i++) {
            WeaponAPI weapon = weapons.get(i);
            if (!weapon.isBeam()) continue;
            List<WorldSnapshot.BeamContact> hits = state.weapons.get(i).intercepts;
            if (hits.isEmpty()) {
                active.remove(weapon);
            } else {
                active.put(weapon, hits);
                thisFrame.put(weapon, hits);
            }
        }
    }

    void forget(ShipAPI ship) {
        for (WeaponAPI weapon : ship.getAllWeapons()) {
            active.remove(weapon);
            thisFrame.remove(weapon);
        }
    }

    void clear() {
        restoreEnds();
        active.clear();
        thisFrame.clear();
    }

    private void restoreEnds() {
        for (Map.Entry<BeamAPI, Vector2f> saved : originalEnds.entrySet()) saved.getKey().getTo().set(saved.getValue());
        originalEnds.clear();
    }

    private void clip(WeaponAPI weapon, List<WorldSnapshot.BeamContact> hits) {
        List<BeamAPI> rays = weapon.getBeams();
        if (rays == null) return;
        for (WorldSnapshot.BeamContact hit : hits) {
            if (hit.ray >= rays.size()) continue;
            BeamAPI ray = rays.get(hit.ray);
            Vector2f end = ray.getTo();
            originalEnds.put(ray, new Vector2f(end));
            end.set(hit.x, hit.y);
        }
    }

    @Override public EnumSet<CombatEngineLayers> getActiveLayers() { return layers; }
    @Override public float getRenderRadius() { return Float.MAX_VALUE; }
    @Override public void render(CombatEngineLayers layer, ViewportAPI viewport) {
        restoreEnds();
        if (layer != CombatEngineLayers.BELOW_PLANETS) return;
        for (var entry : active.entrySet()) clip(entry.getKey(), entry.getValue());
        for (var entry : thisFrame.entrySet()) {
            if (!active.containsKey(entry.getKey())) clip(entry.getKey(), entry.getValue());
        }
    }
}
