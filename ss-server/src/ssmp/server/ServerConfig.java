package ssmp.server;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import ssmp.protocol.FleetRoster;

public final class ServerConfig {
    public String bindHost = "0.0.0.0";
    public int port = FleetRoster.DEFAULT_PORT;
    public int maxPlayers = 8;
    public int tickRate = 60;
    public int snapshotRate = 30;
    public float autoResetSeconds = 8.0f;
    public boolean allowAiControlUnpiloted = true;
    public String accessToken = "";
    public String campaignSave = "";
    public int campaignTickRate = 20;
    public int campaignAutosaveMinutes = 10;
    public String campaignHostName = "SS-Server";
    public boolean campaignSharedWallet = false;
    public float campaignStartingCredits = 50000f;
    public int campaignMaxBattleWorkers = 2;
    public int campaignWorkerMemoryMb = 768;
    public boolean campaignUnlockAllGates = false;
    public boolean campaignAllowAttackNeutral = true;

    public static ServerConfig loadOrCreate(File file) {
        ServerConfig cfg = new ServerConfig();
        Properties p = new Properties();
        if (file.exists()) {
            try (InputStreamReader isr = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                p.load(isr);
                String bh = p.getProperty("server-ip", cfg.bindHost).trim();
                cfg.bindHost = bh.isEmpty() ? "0.0.0.0" : bh;
                int port = integer(p, "server-port", cfg.port);
                if (port >= 1 && port <= 65535) cfg.port = port;
                else invalid("server-port", cfg.port);
                cfg.maxPlayers = Math.max(1, Math.min(127, integer(p, "max-players", cfg.maxPlayers)));
                cfg.tickRate = Math.max(20, Math.min(120, integer(p, "tick-rate", cfg.tickRate)));
                cfg.snapshotRate = Math.min(cfg.tickRate, Math.max(10, Math.min(60, integer(p, "snapshot-rate", cfg.snapshotRate))));
                cfg.autoResetSeconds = resetSeconds(p, cfg.autoResetSeconds);
                String ai = p.getProperty("allow-ai-control-unpiloted", String.valueOf(cfg.allowAiControlUnpiloted)).trim();
                if ("true".equalsIgnoreCase(ai) || "false".equalsIgnoreCase(ai)) cfg.allowAiControlUnpiloted = Boolean.parseBoolean(ai);
                else invalid("allow-ai-control-unpiloted", cfg.allowAiControlUnpiloted);
                cfg.accessToken = p.getProperty("access-token", cfg.accessToken).trim();
                cfg.campaignSave = p.getProperty("campaign-save", cfg.campaignSave).trim();
                cfg.campaignTickRate = Math.max(5, Math.min(30, integer(p, "campaign-tick-rate", cfg.campaignTickRate)));
                cfg.campaignAutosaveMinutes = Math.max(0, Math.min(1440, integer(p, "campaign-autosave-minutes", cfg.campaignAutosaveMinutes)));
                String hostName = p.getProperty("campaign-host-name", cfg.campaignHostName).trim();
                if (!hostName.isEmpty()) cfg.campaignHostName = hostName;
                String sw = p.getProperty("campaign-shared-wallet", String.valueOf(cfg.campaignSharedWallet)).trim();
                if ("true".equalsIgnoreCase(sw) || "false".equalsIgnoreCase(sw)) cfg.campaignSharedWallet = Boolean.parseBoolean(sw);
                else invalid("campaign-shared-wallet", cfg.campaignSharedWallet);
                cfg.campaignStartingCredits = startingCredits(p, cfg.campaignStartingCredits);
                cfg.campaignMaxBattleWorkers = Math.max(0, Math.min(8, integer(p, "campaign-max-battle-workers", cfg.campaignMaxBattleWorkers)));
                cfg.campaignWorkerMemoryMb = Math.max(384, Math.min(2048, integer(p, "campaign-worker-memory-mb", cfg.campaignWorkerMemoryMb)));
                String ug = p.getProperty("campaign-unlock-all-gates", String.valueOf(cfg.campaignUnlockAllGates)).trim();
                if ("true".equalsIgnoreCase(ug) || "false".equalsIgnoreCase(ug)) cfg.campaignUnlockAllGates = Boolean.parseBoolean(ug);
                else invalid("campaign-unlock-all-gates", cfg.campaignUnlockAllGates);
                String aan = p.getProperty("campaign-allow-attack-neutral", String.valueOf(cfg.campaignAllowAttackNeutral)).trim();
                if ("true".equalsIgnoreCase(aan) || "false".equalsIgnoreCase(aan)) cfg.campaignAllowAttackNeutral = Boolean.parseBoolean(aan);
                else invalid("campaign-allow-attack-neutral", cfg.campaignAllowAttackNeutral);
            } catch (Exception e) {
                System.err.println("[ss-server] Warning: failed to parse server.properties, using defaults: " + e.getMessage());
            }
        } else {
            p.setProperty("server-ip", cfg.bindHost);
            p.setProperty("server-port", String.valueOf(cfg.port));
            p.setProperty("max-players", String.valueOf(cfg.maxPlayers));
            p.setProperty("tick-rate", String.valueOf(cfg.tickRate));
            p.setProperty("snapshot-rate", String.valueOf(cfg.snapshotRate));
            p.setProperty("auto-reset-seconds", String.valueOf(cfg.autoResetSeconds));
            p.setProperty("allow-ai-control-unpiloted", String.valueOf(cfg.allowAiControlUnpiloted));
            p.setProperty("access-token", cfg.accessToken);
            p.setProperty("campaign-save", cfg.campaignSave);
            p.setProperty("campaign-tick-rate", String.valueOf(cfg.campaignTickRate));
            p.setProperty("campaign-autosave-minutes", String.valueOf(cfg.campaignAutosaveMinutes));
            p.setProperty("campaign-host-name", cfg.campaignHostName);
            p.setProperty("campaign-shared-wallet", String.valueOf(cfg.campaignSharedWallet));
            p.setProperty("campaign-starting-credits", String.valueOf(cfg.campaignStartingCredits));
            p.setProperty("campaign-max-battle-workers", String.valueOf(cfg.campaignMaxBattleWorkers));
            p.setProperty("campaign-worker-memory-mb", String.valueOf(cfg.campaignWorkerMemoryMb));
            p.setProperty("campaign-unlock-all-gates", String.valueOf(cfg.campaignUnlockAllGates));
            p.setProperty("campaign-allow-attack-neutral", String.valueOf(cfg.campaignAllowAttackNeutral));
            try (OutputStreamWriter osw = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                p.store(osw, "ss-server");
            } catch (IOException ignored) {}
        }
        return cfg;
    }

    private static int integer(Properties p, String key, int fallback) {
        try {
            return Integer.parseInt(p.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            invalid(key, fallback);
            return fallback;
        }
    }

    private static float resetSeconds(Properties p, float fallback) {
        try {
            float value = Float.parseFloat(p.getProperty("auto-reset-seconds", String.valueOf(fallback)).trim());
            if (Float.isFinite(value)) return Math.max(1.0f, Math.min(300.0f, value));
        } catch (NumberFormatException ignored) {}
        invalid("auto-reset-seconds", fallback);
        return fallback;
    }

    private static float startingCredits(Properties p, float fallback) {
        try {
            float value = Float.parseFloat(p.getProperty("campaign-starting-credits", String.valueOf(fallback)).trim());
            if (Float.isFinite(value) && value >= 0f && value <= 100_000_000f) return value;
        } catch (NumberFormatException ignored) {}
        invalid("campaign-starting-credits", fallback);
        return fallback;
    }

    private static void invalid(String key, Object fallback) {
        System.err.println("[ss-server] Invalid " + key + " in server.properties, using " + fallback);
    }
}
