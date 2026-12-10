package ssmp.server;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.Set;

public final class HeadlessCombatUI {
    private HeadlessCombatUI() {}

    public static void attachToEngine(Object combatEngine) {
        if (combatEngine == null) return;
        try {
            Class<?> uiInterface = Class.forName("com.fs.starfarer.combat.K");

            Object messageWidget = null;
            try {
                messageWidget = Class.forName("com.fs.starfarer.class.C").getDeclaredConstructor().newInstance();
            } catch (Throwable t) {
                System.err.println("[ss-server] Warning: failed to create MessageWidget: " + t.getMessage());
            }

            Object whiteout = null;
            try {
                whiteout = combatEngine.getClass().getMethod("getWhiteout").invoke(combatEngine);
            } catch (Throwable ignored) {}

            final Object msgWidgetRef = messageWidget;
            final Object whiteoutRef = whiteout;

            InvocationHandler handler = new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if ("getMessageWidget".equals(name)) {
                        return msgWidgetRef;
                    }
                    if ("getWhiteout".equals(name)) {
                        return whiteoutRef;
                    }
                    if ("equals".equals(name)) {
                        return Boolean.valueOf(args != null && args.length == 1 && proxy == args[0]);
                    }
                    if ("hashCode".equals(name)) {
                        return Integer.valueOf(System.identityHashCode(proxy));
                    }
                    if ("toString".equals(name)) {
                        return "HeadlessCombatUI";
                    }

                    Class<?> ret = method.getReturnType();
                    if (ret == void.class) return null;
                    if (ret == boolean.class) return Boolean.FALSE;
                    if (ret == int.class) return Integer.valueOf(0);
                    if (ret == long.class) return Long.valueOf(0L);
                    if (ret == float.class) return Float.valueOf(0f);
                    if (ret == double.class) return Double.valueOf(0d);
                    if (ret == short.class) return Short.valueOf((short) 0);
                    if (ret == byte.class) return Byte.valueOf((byte) 0);
                    if (ret == char.class) return Character.valueOf((char) 0);
                    if (ret == List.class) return Collections.emptyList();
                    if (ret == Set.class) return Collections.emptySet();
                    if (ret == String.class) return "";
                    return null;
                }
            };

            Object proxy = Proxy.newProxyInstance(
                    uiInterface.getClassLoader(),
                    new Class<?>[] { uiInterface },
                    handler
            );
            combatEngine.getClass().getMethod("setCombatUI", uiInterface).invoke(combatEngine, proxy);
            try {
                combatEngine.getClass().getMethod("setViewport", float.class, float.class, float.class, float.class)
                        .invoke(combatEngine, -1000000f, -1000000f, 100f, 100f);
                Object debris = combatEngine.getClass().getMethod("getDebrisSystem").invoke(combatEngine);
                if (debris != null) {
                    debris.getClass().getMethod("advance", float.class).invoke(debris, 0f);
                }
                Object explosions = combatEngine.getClass().getMethod("getExplosionSystem").invoke(combatEngine);
                if (explosions != null) {
                    explosions.getClass().getMethod("advance", float.class).invoke(explosions, 0f);
                }
            } catch (Throwable t) {
                System.err.println("[ss-server] Warning: failed to prime headless viewport/particle systems: " + t.getMessage());
            }
        } catch (Exception e) {
            throw new RuntimeException("Failed to attach HeadlessCombatUI", e);
        }
    }
}
