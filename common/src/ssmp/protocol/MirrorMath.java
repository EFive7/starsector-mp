package ssmp.protocol;

public final class MirrorMath {
    public static float mapX(float x, boolean mirror) {
        return mirror ? -x : x;
    }

    public static float mapY(float y, boolean mirror) {
        return mirror ? -y : y;
    }

    public static float mapAngle(float deg, boolean mirror) {
        float a = mirror ? (deg + 180f) : deg;
        a = a % 360f;
        if (a < 0f) a += 360f;
        return a;
    }

    public static int mapOwner(int owner, boolean mirror) {
        if (!mirror) return owner;
        if (owner == 0) return 1;
        if (owner == 1) return 0;
        return owner;
    }

    public static int quantizeAngle(float deg) {
        float a = deg % 360f;
        if (a < 0f) a += 360f;
        int q = (int) ((a / 360f) * 65535f + 0.5f);
        if (q < 0) q = 0;
        if (q > 65535) q = 65535;
        return q;
    }

    public static float dequantizeAngle(int q) {
        return ((q & 0xFFFF) / 65535f) * 360f;
    }

    private MirrorMath() {}
}
