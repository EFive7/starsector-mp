package ssmp.client;

import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.DamageAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.listeners.DamageTakenModifier;
import com.fs.starfarer.api.combat.listeners.HullDamageAboutToBeTakenListener;
import org.lwjgl.util.vector.Vector2f;

public final class ClientDamageBlocker implements DamageTakenModifier, HullDamageAboutToBeTakenListener {
    private volatile boolean allowDamage = false;

    public void setAllowDamage(boolean allow) {
        this.allowDamage = allow;
    }

    @Override
    public String modifyDamageTaken(Object param, CombatEntityAPI target, DamageAPI damage,
                                    Vector2f point, boolean shieldHit) {
        if (allowDamage) return null;
        damage.getModifier().modifyMult("ssmp_client_block", 0f);
        damage.setFluxComponent(0f);
        return "ssmp_client_block";
    }

    @Override
    public boolean notifyAboutToTakeHullDamage(Object param, ShipAPI ship, Vector2f point, float damageAmount) {
        return !allowDamage;
    }
}
