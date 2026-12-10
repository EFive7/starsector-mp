package ssmp.server;

import com.fs.starfarer.api.combat.ShipAPI;
import org.lwjgl.util.vector.Vector2f;

final class TargetMotionHistory {
    private static final int SLOTS = 64;
    private final int[] ticks = new int[SLOTS];
    private final float[] x = new float[SLOTS];
    private final float[] y = new float[SLOTS];
    private int lastTick = -1;
    private int continuousSince;

    void record(int tick, ShipAPI target, int rate) {
        Vector2f location = target.getLocation();
        int i = tick % SLOTS;
        if (tick <= 0 || target.isPhased() || !target.isAlive() || target.isHulk()) {
            lastTick = -1;
            return;
        }
        int prev = (tick - 1) % SLOTS;
        float dx = location.x - x[prev], dy = location.y - y[prev];
        float maxStep = Math.max(40f, 12f + target.getVelocity().length() * 2f / rate);
        if (lastTick != tick - 1 || dx * dx + dy * dy > maxStep * maxStep) continuousSince = tick;
        ticks[i] = lastTick = tick;
        x[i] = location.x;
        y[i] = location.y;
    }

    void translate(Vector2f aim, int viewTick, int simTick, int rate, ShipAPI target) {
        translate(aim, viewTick, simTick, rate, target, simTick);
    }

    void translate(Vector2f aim, int viewTick, int simTick, int rate, ShipAPI target, int acceptedTick) {
        if (simTick - acceptedTick > Math.max(1, rate * 75 / 1000) || viewTick < 1 || viewTick < continuousSince || viewTick >= acceptedTick || viewTick > lastTick || lastTick != simTick - 1
                || acceptedTick - viewTick > rate / 4 || target.isPhased() || target.isHulk()) return;
        int i = viewTick % SLOTS;
        if (ticks[i] != viewTick) return;
        float ax = aim.x - x[i], ay = aim.y - y[i];
        float radius = target.getCollisionRadius();
        if (ax * ax + ay * ay > radius * radius) return;
        int at = (acceptedTick - 1) % SLOTS;
        if (ticks[at] != acceptedTick - 1) return;
        float initialX = x[at] - x[i], initialY = y[at] - y[i];
        if (initialX * initialX + initialY * initialY > 100f * 100f) return;
        float dx = target.getLocation().x - x[i], dy = target.getLocation().y - y[i];
        float distance = (float) Math.hypot(dx, dy);
        float scale = distance > 100f ? 100f / distance : 1f;
        aim.translate(dx * scale, dy * scale);
    }
}
