package ssmp.server;

import java.io.File;
import java.lang.reflect.Method;

public final class SsServerMain {
    private static ServerConfig config;

    public static ServerConfig getConfig() {
        return config;
    }

    public static void main(String[] args) throws Throwable {
        System.out.println("============================================================");
        System.out.println("  Starting Starsector Authoritative Server (ss-server, protocol " + ssmp.protocol.FleetRoster.PROTOCOL_VERSION + ")");
        System.out.println("  Headless Real-Engine Combat Server");
        System.out.println("============================================================");

        String configPath = System.getProperty("ss.server.config", "server.properties");
        File cfgFile = new File(configPath);
        config = ServerConfig.loadOrCreate(cfgFile);
        System.out.println("[ss-server] Config loaded from: " + cfgFile.getAbsolutePath());

        System.setProperty("java.util.Arrays.useLegacyMergeSort", "true");
        if (System.getProperty("com.fs.starfarer.settings.paths.logs") == null) {
            System.setProperty("com.fs.starfarer.settings.paths.logs", ".");
        }
        if (System.getProperty("com.fs.starfarer.settings.paths.saves") == null) {
            System.setProperty("com.fs.starfarer.settings.paths.saves", "..\\saves");
        }
        if (System.getProperty("com.fs.starfarer.settings.paths.screenshots") == null) {
            System.setProperty("com.fs.starfarer.settings.paths.screenshots", "..\\screenshots");
        }
        if (System.getProperty("com.fs.starfarer.settings.paths.mods") == null) {
            System.setProperty("com.fs.starfarer.settings.paths.mods", "..\\mods");
        }

        javax.imageio.ImageIO.setUseCache(false);

        Class<?> vfsCls = Class.forName("com.fs.util.C");
        Object vfs = null;
        for (Method m : vfsCls.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                    && m.getParameterCount() == 0
                    && m.getReturnType() == vfsCls) {
                vfs = m.invoke(null);
                break;
            }
        }
        if (vfs == null) {
            throw new IllegalStateException("Could not obtain com.fs.util.C singleton");
        }
        vfsCls.getMethod("class").invoke(vfs);
        vfsCls.getMethod("class", String.class).invoke(vfs, "../starfarer.res/res");
        vfsCls.getMethod("new").invoke(vfs);

        Class.forName("com.fs.starfarer.launcher.ModManager").getMethod("getInstance").invoke(null);

        Class<?> launcherCls = Class.forName("com.fs.starfarer.StarfarerLauncher");
        Method launchMethod = launcherCls.getMethod("o00000", boolean.class, boolean.class, String.class, String.class);
        launchMethod.invoke(null, Boolean.FALSE, Boolean.FALSE, "1024", "768");
    }
}
