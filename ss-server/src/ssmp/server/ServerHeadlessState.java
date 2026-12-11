package ssmp.server;

import com.fs.state.AppDriver;
import com.fs.state.AppState;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import ssmp.protocol.WorldSnapshot;
import ssmp.server.campaign.HeadlessCampaignHost;

public final class ServerHeadlessState implements AppState {
    private volatile boolean running = true;
    private volatile boolean shuttingDownFromHook = false;
    private final CountDownLatch shutdownDone = new CountDownLatch(1);
    private final ConcurrentLinkedQueue<String> consoleCommands = new ConcurrentLinkedQueue<>();

    @Override
    public String getID() {
        return "Title Screen State";
    }

    @Override
    public void init(Map session) throws Exception {}

    @Override
    public String traverse() throws Exception {
        ServerConfig config = SsServerMain.getConfig();
        AuthoritativeBattle battle = new AuthoritativeBattle(config);
        battle.resetBattle();

        ServerNetworkManager net = new ServerNetworkManager(config, battle);
        HeadlessCampaignHost campaignHost = new HeadlessCampaignHost(config, net);
        net.setLocalCampaignHost(campaignHost);
        net.start();

        if (config.campaignSave != null && !config.campaignSave.isEmpty()) {
            try {
                campaignHost.loadAndPublish(config.campaignSave);
            } catch (Exception ex) {
                System.err.println("[ss-server] Warning: failed to auto-load campaign-save '"
                        + config.campaignSave + "': " + ex.getMessage());
            }
        }

        startConsoleThread();

        System.out.println("============================================================");
        System.out.println("  Starsector Authoritative Server (ss-server) READY!");
        System.out.println("  Listening TCP: " + config.bindHost + ":" + config.port);
        String tlsSha256 = ServerIdentity.getCachedSha256();
        if (tlsSha256 != null && !tlsSha256.isEmpty()) {
            System.out.println("  TLS SHA-256:   " + tlsSha256);
        }
        System.out.println("  Sim Tick Rate: " + config.tickRate + " Hz | Snapshot Rate: " + config.snapshotRate + " Hz");
        if (campaignHost.isActive()) {
            System.out.println("  Headless Campaign: " + campaignHost.getStatusSummary());
        } else {
            System.out.println("  Test Battle:   Player lobby | Team A vs Team B | three ships per pilot");
        }
        System.out.println("  Type 'help' for server console commands.");
        System.out.println("============================================================");

        final float fixedDt = 1.0f / config.tickRate;
        final long tickIntervalNs = 1_000_000_000L / config.tickRate;
        final int snapshotRate = Math.min(config.tickRate, config.snapshotRate);

        long nextTickNs = System.nanoTime();
        int snapshotPhase = 0;

        Thread shutdownHook = new Thread(() -> {
            shuttingDownFromHook = true;
            running = false;
            try {
                shutdownDone.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "ss-server-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);

        try {
            while (running) {
                processConsoleCommands(battle, net, campaignHost);
                net.pollIncoming();

                long nowNs = System.nanoTime();
                if (nowNs >= nextTickNs) {
                    List<ServerNetworkManager.ClientSession> clients = net.getClientsSnapshot();
                    int previousEpoch = battle.getBattleEpoch();
                    try {
                        battle.tick(fixedDt, clients);
                    } catch (RuntimeException failure) {
                        failure.printStackTrace(System.err);
                        net.abortBattle();
                        nextTickNs = System.nanoTime() + tickIntervalNs;
                        snapshotPhase = 0;
                        continue;
                    }
                    net.onBattleStateTick();
                    if (previousEpoch != battle.getBattleEpoch()) net.reassignPlayers();
                    try {
                        campaignHost.tick(fixedDt);
                    } catch (RuntimeException campFailure) {
                        System.err.println("[ss-server] Campaign tick error: " + campFailure.getMessage());
                        campFailure.printStackTrace(System.err);
                    }
                    snapshotPhase += snapshotRate;

                    boolean periodic = snapshotPhase >= config.tickRate;
                    if (periodic) snapshotPhase -= config.tickRate;
                    if (periodic || !clients.isEmpty()) {
                        byte teamA = net.getTeamCount(0);
                        byte teamB = net.getTeamCount(1);
                        WorldSnapshot snap = periodic || battle.needsResultSnapshot() || net.needsControlSnapshot()
                                ? battle.buildCanonicalSnapshot(teamA, teamB)
                                : battle.buildAnimationFrame(teamA, teamB);
                        if (snap != null) net.broadcastSnapshot(snap);
                    }

                    nextTickNs += tickIntervalNs;
                    if (nowNs - nextTickNs > 250_000_000L) {
                        nextTickNs = nowNs;
                    }
                } else {
                    long remainNs = nextTickNs - nowNs;
                    LockSupport.parkNanos(Math.min(remainNs, 1_000_000L));
                }
            }
            } finally {
            if (campaignHost.isActive()) {
                try {
                    campaignHost.saveAndPublish(null);
                } catch (Exception ex) {
                    System.err.println("[ss-server] Warning: final campaign save failed: " + ex.getMessage());
                }
            }
            campaignHost.shutdown();
            net.stop();
            System.out.println("[ss-server] Server stopped.");
        }

        shutdownDone.countDown();
        if (!shuttingDownFromHook) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {}
            System.out.flush();
            System.err.flush();
            System.exit(0);
        } else {
            System.out.flush();
            System.err.flush();
        }
        return AppDriver.EXIT_STATE;
    }

    private void startConsoleThread() {
        Thread t = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while (running && (line = br.readLine()) != null) {
                    if (line.startsWith("\uFEFF")) {
                        line = line.substring(1);
                    }
                    String cmd = line.trim();
                    if (!cmd.isEmpty()) {
                        consoleCommands.add(cmd);
                    }
                }
            } catch (Exception ignored) {}
        }, "ss-server-console");
        t.setDaemon(true);
        t.start();
    }

    private void processConsoleCommands(AuthoritativeBattle battle, ServerNetworkManager net, HeadlessCampaignHost campaignHost) {
        String cmd;
        while ((cmd = consoleCommands.poll()) != null) {
            String low = cmd.toLowerCase();
            if ("help".equals(low)) {
                System.out.println("Commands: help | status | players | reset | say <msg> | stop");
                System.out.println("  campaign status | campaign players | campaign battles | campaign bounties [refresh] | campaign credits <name> <amt>");
                System.out.println("  campaign respawn <name> | campaign gates | campaign unlock-gates | campaign attack-neutral [on|off] | campaign find-hostile [n]");
                System.out.println("  campaign load <dir> | campaign save [dir] | campaign pause | campaign resume | campaign unload");
            } else if ("status".equals(low)) {
                System.out.print(battle.getStatusSummary());
                System.out.println(campaignHost.getStatusSummary());
                String tlsSha256 = ServerIdentity.getCachedSha256();
                if (tlsSha256 != null && !tlsSha256.isEmpty()) {
                    System.out.println("[ss-server] serverCertificateSha256=" + tlsSha256);
                }
            } else if ("players".equals(low) || "list".equals(low)) {
                System.out.println(net.getPlayersSummary());
            } else if ("reset".equals(low)) {
                net.resetBattle();
            } else if ("campaign status".equals(low)) {
                System.out.println(campaignHost.getStatusSummary());
            } else if ("campaign players".equals(low)) {
                System.out.println(campaignHost.getPlayersSummary());
            } else if ("campaign battles".equals(low)) {
                System.out.println(campaignHost.getBattlesSummary());
            } else if ("campaign bounties".equals(low)) {
                System.out.println(campaignHost.getBountiesSummary(false));
            } else if ("campaign bounties refresh".equals(low)) {
                System.out.println(campaignHost.getBountiesSummary(true));
            } else if ("campaign unlock-gates".equals(low)) {
                int count = campaignHost.unlockAllGates();
                System.out.println("[ss-server] GATES_UNLOCKED=" + count);
            } else if ("campaign gates".equals(low)) {
                System.out.println(campaignHost.findGateSummary());
            } else if ("campaign attack-neutral".equals(low)) {
                System.out.println("[ss-server] Allow attack neutral/friendly fleets: "
                        + (campaignHost.isAllowAttackNeutral() ? "ON" : "OFF"));
            } else if ("campaign attack-neutral on".equals(low) || "campaign attack-neutral true".equals(low)) {
                System.out.println(campaignHost.setAllowAttackNeutral(true));
            } else if ("campaign attack-neutral off".equals(low) || "campaign attack-neutral false".equals(low)) {
                System.out.println(campaignHost.setAllowAttackNeutral(false));
            } else if (low.startsWith("campaign respawn ")) {
                String target = cmd.substring("campaign respawn ".length()).trim();
                System.out.println(campaignHost.respawnPlayerFleet(target));
            } else if (low.startsWith("say ")) {
                String msg = cmd.substring("say ".length()).trim();
                if (!campaignHost.isActive()) {
                    System.out.println("[ss-server] Campaign is not active.");
                } else if (!msg.isEmpty()) {
                    campaignHost.broadcastAnnouncement(msg);
                    System.out.println("[ss-server] Broadcast sent.");
                }
            } else if ("campaign find-hostile".equals(low)) {
                System.out.println(campaignHost.findHostileFleetSummary(1));
            } else if (low.startsWith("campaign find-hostile ")) {
                int limit = 2;
                try {
                    limit = Integer.parseInt(cmd.substring("campaign find-hostile ".length()).trim());
                } catch (NumberFormatException ignored) {}
                limit = Math.max(1, Math.min(50, limit));
                System.out.println(campaignHost.findHostileFleetSummary(limit));
            } else if (low.startsWith("campaign credits ")) {
                String rest = cmd.substring("campaign credits ".length()).trim();
                int sp = rest.lastIndexOf(' ');
                if (sp <= 0 || sp >= rest.length() - 1) {
                    System.out.println("[ss-server] Usage: campaign credits <playerName> <amount|+delta|-delta>");
                } else {
                    String pName = rest.substring(0, sp).trim();
                    String amtStr = rest.substring(sp + 1).trim();
                    try {
                        boolean rel = amtStr.startsWith("+") || amtStr.startsWith("-");
                        float val = Float.parseFloat(amtStr);
                        System.out.println(campaignHost.adjustPlayerCredits(pName, val, rel));
                    } catch (NumberFormatException nfe) {
                        System.out.println("[ss-server] Invalid credit amount: " + amtStr);
                    }
                }
            } else if ("campaign pause".equals(low)) {
                campaignHost.setPaused(true);
                System.out.println("[ss-server] Campaign paused.");
            } else if ("campaign resume".equals(low)) {
                campaignHost.setPaused(false);
                System.out.println("[ss-server] Campaign resumed.");
            } else if ("campaign unload".equals(low)) {
                campaignHost.unload();
            } else if ("campaign save".equals(low) || low.startsWith("campaign save ")) {
                String target = cmd.length() > "campaign save".length()
                        ? cmd.substring("campaign save".length()).trim() : null;
                try {
                    campaignHost.saveAndPublish(target);
                } catch (Exception ex) {
                    System.err.println("[ss-server] campaign save failed: " + ex.getMessage());
                }
            } else if (low.startsWith("campaign load ")) {
                String target = cmd.substring("campaign load ".length()).trim();
                try {
                    campaignHost.loadAndPublish(target);
                } catch (Exception ex) {
                    System.err.println("[ss-server] campaign load failed: " + ex.getMessage());
                }
            } else if ("stop".equals(low) || "quit".equals(low) || "exit".equals(low)) {
                System.out.println("[ss-server] Stopping server...");
                running = false;
            } else {
                System.out.println("[ss-server] Unknown command: " + cmd + " (type 'help')");
            }
        }
    }

    @Override
    public void goToState(String stateId) {}
}
