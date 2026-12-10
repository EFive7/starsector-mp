import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.protocol.RoomState;
import ssmp.protocol.SameSaveState;
import ssmp.protocol.SaveTransferState;
import ssmp.protocol.ShadowCampaignState;
import ssmp.protocol.ShadowMarketState;
import ssmp.protocol.WorldSnapshot;
import ssmp.sync.SaveSyncCli;

public final class HeadlessCampaignServerTest {
    private static void await(String stage, BooleanSupplier cond) throws InterruptedException {
        await(stage, 30_000L, cond);
    }

    private static void await(String stage, long timeoutMs, BooleanSupplier cond) throws InterruptedException {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (!cond.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out at: " + stage);
            Thread.sleep(25L);
        }
    }

    private static MpClientNetwork connectCfg(String playerName, int port) {
        MpClientConfig cfg = new MpClientConfig();
        cfg.serverHost = "127.0.0.1";
        cfg.serverPort = port;
        cfg.playerName = playerName;
        cfg.serverCertificateSha256 = "";
        MpClientNetwork net = new MpClientNetwork(cfg);
        net.start();
        return net;
    }

    private static ShadowCampaignState.ShadowTickData waitNextTick(MpClientNetwork net, String stage) throws InterruptedException {
        final ShadowCampaignState.ShadowTickData[] ref = new ShadowCampaignState.ShadowTickData[1];
        await(stage, () -> {
            ShadowCampaignState.ShadowTickData t = net.pollLatestShadowTick();
            if (t != null) {
                ref[0] = t;
                return true;
            }
            return false;
        });
        return ref[0];
    }

    private static ProcessBuilder buildServerProcess(
            String javaExe, String workCore, Path cfgFile,
            Path logsDir, Path savesDir, Path screenshotsDir, Path modsDir, String serverCp) {
        ProcessBuilder pb = new ProcessBuilder(
                javaExe,
                "-noverify",
                "-XX:+UnlockDiagnosticVMOptions",
                "-XX:-BytecodeVerificationLocal",
                "-XX:-BytecodeVerificationRemote",
                "-Xmx2048m",
                "-Xms512m",
                "-Djava.library.path=native\\windows",
                "-Djava.util.Arrays.useLegacyMergeSort=true",
                "--enable-preview",
                "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
                "--add-opens=java.base/java.nio=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
                "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
                "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
                "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED",
                "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
                "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
                "--add-opens=java.base/java.text=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
                "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
                "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
                "-Dss.server.config=" + cfgFile.toString(),
                "-Dcom.fs.starfarer.settings.paths.logs=" + logsDir.toString(),
                "-Dcom.fs.starfarer.settings.paths.saves=" + savesDir.toString(),
                "-Dcom.fs.starfarer.settings.paths.screenshots=" + screenshotsDir.toString(),
                "-Dcom.fs.starfarer.settings.paths.mods=" + modsDir.toString(),
                "-cp", serverCp,
                "ssmp.server.SsServerMain"
        );
        pb.directory(Paths.get(workCore).toFile());
        pb.redirectErrorStream(true);
        return pb;
    }

    private static Thread startLogPump(Process proc, List<String> linesOut, AtomicBoolean readyFlag) {
        Thread t = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    synchronized (linesOut) {
                        linesOut.add(line);
                    }
                    if (line.contains("Starsector Authoritative Server (ss-server) READY!")) {
                        readyFlag.set(true);
                    }
                }
            } catch (Exception ignored) {
            }
        }, "headless-test-log-pump");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String joinLogs(List<String> lines) {
        synchronized (lines) {
            return String.join("\n", lines);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            throw new IllegalArgumentException("Usage: HeadlessCampaignServerTest <port> <javaExe> <workCore> <sandboxDir> <serverCp>");
        }
        int port = Integer.parseInt(args[0]);
        int port2 = port + 1;
        String javaExe = args[1];
        String workCore = args[2];
        Path sandboxDir = Paths.get(args[3]).toAbsolutePath();
        String serverCp = args[4];

        Path cfgFile = sandboxDir.resolve("server.properties");
        Path logsDir = sandboxDir.resolve("logs");
        Path savesDir = sandboxDir.resolve("saves");
        Path screenshotsDir = sandboxDir.resolve("screenshots");
        Path modsDir = sandboxDir.resolve("mods");
        Files.createDirectories(logsDir);
        Files.createDirectories(savesDir);
        Files.createDirectories(screenshotsDir);
        Files.createDirectories(modsDir);

        Process serverProc = buildServerProcess(
                javaExe, workCore, cfgFile, logsDir, savesDir, screenshotsDir, modsDir, serverCp).start();
        AtomicBoolean serverReady = new AtomicBoolean(false);
        List<String> serverLines = new ArrayList<>();
        startLogPump(serverProc, serverLines, serverReady);

        Process serverProc2 = null;
        MpClientNetwork alice = null;
        MpClientNetwork bob = null;
        MpClientNetwork battleAlice = null;
        MpClientNetwork charlie = null;
        MpClientNetwork battleAlice2 = null;
        MpClientNetwork battleBob2 = null;
        MpClientNetwork battleCharlie = null;
        MpClientNetwork alice2 = null;
        MpClientNetwork bob2 = null;
        MpClientNetwork dupAlice = null;
        MpClientNetwork badEnc = null;
        MpClientNetwork battleAlice3 = null;
        MpClientNetwork aliceReconn = null;
        try {
            await("server startup & campaign autoload", 45_000L, () -> {
                if (!serverProc.isAlive()) {
                    throw new AssertionError("Server exited early! Logs:\n" + joinLogs(serverLines));
                }
                return serverReady.get();
            });

            Path clientSavesDir = sandboxDir.resolve("client-saves");
            Files.createDirectories(clientSavesDir);
            SaveSyncCli.Options infoOpts = new SaveSyncCli.Options();
            infoOpts.host = "127.0.0.1";
            infoOpts.port = port;
            SaveSyncCli.SyncResult infoRes = SaveSyncCli.executeInfo(infoOpts);
            if (infoRes.status != SaveTransferState.STATUS_OK || infoRes.totalBytes <= 0
                    || infoRes.seedString == null || infoRes.seedString.isEmpty()) {
                throw new AssertionError("Test 1 info failed: status=" + infoRes.status + " bytes=" + infoRes.totalBytes);
            }

            SaveSyncCli.Options dlOpts = new SaveSyncCli.Options();
            dlOpts.host = "127.0.0.1";
            dlOpts.port = port;
            dlOpts.savesDir = clientSavesDir;
            SaveSyncCli.SyncResult dlRes = SaveSyncCli.executeDownload(dlOpts);
            Path pulledSlot = clientSavesDir.resolve("save_ssmp_coop");
            if (dlRes.status != SaveTransferState.STATUS_OK
                    || !Files.isRegularFile(pulledSlot.resolve("descriptor.xml"))
                    || !Files.isRegularFile(pulledSlot.resolve("campaign.xml"))) {
                throw new AssertionError("Test 1 download failed: status=" + dlRes.status);
            }
            System.out.println("[PASS] Test 1: Shared save auto-published & pulled (" + infoRes.totalBytes + " bytes, seed=" + infoRes.seedString + ")");

            alice = connectCfg("__ssmp_camp__:Alice", port);
            bob = connectCfg("__ssmp_camp__:Bob", port);
            final MpClientNetwork fAlice = alice;
            final MpClientNetwork fBob = bob;
            await("Alice & Bob connected", () -> fAlice.getJoinAck() != null && fBob.getJoinAck() != null);

            ShadowCampaignState.ShadowCmd sub = new ShadowCampaignState.ShadowCmd();
            sub.cmdType = ShadowCampaignState.CMD_SUBSCRIBE_FRIEND;
            alice.sendShadowCmd(sub);
            bob.sendShadowCmd(sub);

            final String[] seedHolder = new String[2];
            final byte[] metaParamHolder = new byte[2];
            await("Alice receives CMD_HOST_META (paramByte=3)", () -> {
                ShadowCampaignState.ShadowCmd c = fAlice.pollShadowCmd();
                if (c != null && c.cmdType == ShadowCampaignState.CMD_HOST_META) {
                    seedHolder[0] = c.targetEntityId;
                    metaParamHolder[0] = c.paramByte;
                    return true;
                }
                return false;
            });
            await("Bob receives CMD_HOST_META (paramByte=3)", () -> {
                ShadowCampaignState.ShadowCmd c = fBob.pollShadowCmd();
                if (c != null && c.cmdType == ShadowCampaignState.CMD_HOST_META) {
                    seedHolder[1] = c.targetEntityId;
                    metaParamHolder[1] = c.paramByte;
                    return true;
                }
                return false;
            });
            if (!infoRes.seedString.equals(seedHolder[0]) || !infoRes.seedString.equals(seedHolder[1])
                    || metaParamHolder[0] != 3 || metaParamHolder[1] != 3) {
                throw new AssertionError("Host meta mismatch: seeds=" + seedHolder[0] + "/" + seedHolder[1]
                        + " params=" + metaParamHolder[0] + "/" + metaParamHolder[1]);
            }

            ShadowCampaignState.ShadowCmd enable = new ShadowCampaignState.ShadowCmd();
            enable.cmdType = ShadowCampaignState.CMD_ENABLE_SAME_SAVE;
            enable.paramByte = 1;
            enable.targetEntityId = infoRes.seedString;
            alice.sendShadowCmd(enable);
            bob.sendShadowCmd(enable);

            final SameSaveState.CoopRosterData[] aliceRoster = new SameSaveState.CoopRosterData[1];
            final SameSaveState.CoopRosterData[] bobRoster = new SameSaveState.CoopRosterData[1];
            final String[] aliceFp = new String[1];
            final String[] bobFp = new String[1];

            await("Alice & Bob receive fingerprint + starter CoopRoster", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_WORLD_FINGERPRINT) {
                    aliceFp[0] = ac.targetEntityId;
                }
                ShadowCampaignState.ShadowCmd bc = fBob.pollShadowCmd();
                if (bc != null && bc.cmdType == ShadowCampaignState.CMD_WORLD_FINGERPRINT) {
                    bobFp[0] = bc.targetEntityId;
                }
                SameSaveState.CoopRosterData ar = fAlice.pollCoopRoster();
                if (ar != null) aliceRoster[0] = ar;
                SameSaveState.CoopRosterData br = fBob.pollCoopRoster();
                if (br != null) bobRoster[0] = br;
                return aliceFp[0] != null && aliceFp[0].contains("S:")
                        && bobFp[0] != null && bobFp[0].contains("S:")
                        && aliceRoster[0] != null && aliceRoster[0].hasTaskForce && aliceRoster[0].bundleBytes.length > 0
                        && bobRoster[0] != null && bobRoster[0].hasTaskForce && bobRoster[0].bundleBytes.length > 0;
            });

            ShadowCampaignState.ShadowTickData t0 = waitNextTick(bob, "Bob receives initial ShadowTick");
            final long ts0 = t0.clockTimestamp;
            await("Campaign clock advances unpaused", () -> {
                ShadowCampaignState.ShadowTickData t = fBob.pollLatestShadowTick();
                return t != null && !t.clockPaused && t.clockTimestamp > ts0;
            });
            System.out.println("[PASS] Test 2: Dual peers joined & synced (paramByte=3, fp=" + aliceFp[0]
                    + ", credits=" + Math.round(aliceRoster[0].credits) + ")");

            float targetX = aliceRoster[0].x + 480f;
            float targetY = aliceRoster[0].y - 320f;
            SameSaveState.CoopPoseData pose = new SameSaveState.CoopPoseData();
            pose.locationId = aliceRoster[0].locationId;
            pose.hyperspace = aliceRoster[0].hyperspace;
            pose.x = targetX;
            pose.y = targetY;
            pose.vx = 120f;
            pose.vy = -80f;
            pose.facing = 330f;
            pose.moving = true;
            for (int i = 0; i < 6; i++) {
                alice.sendCoopPose(pose);
                Thread.sleep(60L);
            }

            await("Bob observes Alice as ROLE_ALLY_TF at updated position", () -> {
                ShadowCampaignState.ShadowTickData bt = fBob.pollLatestShadowTick();
                if (bt == null) return false;
                for (ShadowCampaignState.FleetEntry fe : bt.fleets) {
                    if (fe.role == ShadowCampaignState.ROLE_ALLY_TF
                            && Math.hypot(fe.x - targetX, fe.y - targetY) < 80.0) {
                        return true;
                    }
                }
                return false;
            });
            System.out.println("[PASS] Test 3: Peer pose replication verified across Bob's ShadowTick");

            ShadowMarketState.MarketTx tx = new ShadowMarketState.MarketTx();
            tx.txType = ShadowMarketState.TX_NATIVE_SYNC;
            tx.entityId = "";
            tx.submarketId = "";
            ShadowMarketState.ItemEntry metaIt = new ShadowMarketState.ItemEntry();
            metaIt.kind = ShadowMarketState.ITEM_COMMODITY;
            metaIt.itemId = "__meta__";
            metaIt.quantity = -3500f;
            metaIt.buyPrice = 100f;
            metaIt.sellPrice = 100f;
            metaIt.specialParam = "50";
            tx.items.add(metaIt);
            alice.sendShadowMarketTx(tx);

            await("Alice observes isolated wallet 46500 C", () -> {
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                return at != null && Math.abs(at.credits - 46500f) < 2f;
            });
            Thread.sleep(250L);
            ShadowCampaignState.ShadowTickData bobIsolated = waitNextTick(bob, "Bob retains 50000 C untouched");
            if (Math.abs(bobIsolated.credits - 50000f) >= 2f) {
                throw new AssertionError("Wallet leaked across players! Bob credits=" + bobIsolated.credits);
            }

            PrintWriter stdin = new PrintWriter(new OutputStreamWriter(serverProc.getOutputStream(), StandardCharsets.UTF_8), true);
            stdin.println("campaign credits Bob +2000");
            stdin.flush();

            await("Bob observes admin credit delta -> 52000 C while Alice stays 46500 C", () -> {
                ShadowCampaignState.ShadowTickData bt = fBob.pollLatestShadowTick();
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                return bt != null && at != null
                        && Math.abs(bt.credits - 52000f) < 2f
                        && Math.abs(at.credits - 46500f) < 2f;
            });
            System.out.println("[PASS] Test 4: Independent per-player wallets verified (Alice=46500, Bob=52000)");

            stdin.println("campaign find-hostile");
            stdin.flush();
            final String[] hostileLine = new String[1];
            await("Server reports hostile fleet via find-hostile", () -> {
                synchronized (serverLines) {
                    for (String line : serverLines) {
                        if (line.startsWith("HOSTILE|")) {
                            hostileLine[0] = line;
                            return true;
                        }
                    }
                }
                return false;
            });
            String[] hParts = hostileLine[0].split("\\|", 7);
            if (hParts.length < 7) {
                throw new AssertionError("Malformed HOSTILE line: " + hostileLine[0]);
            }
            String hLocId = hParts[1];
            boolean hHyper = "1".equals(hParts[2]);
            String hFleetId = hParts[3];
            float hX = Float.parseFloat(hParts[4]);
            float hY = Float.parseFloat(hParts[5]);
            System.out.println("[INFO] Test 5 target: " + hostileLine[0]);

            SameSaveState.CoopPoseData interceptPose = new SameSaveState.CoopPoseData();
            interceptPose.locationId = hLocId;
            interceptPose.hyperspace = hHyper;
            interceptPose.x = hX + 100f;
            interceptPose.y = hY;
            interceptPose.facing = 180f;
            interceptPose.moving = false;
            alice.sendCoopPose(interceptPose);

            final int[] aliceLocSeq = new int[] { -1 };
            await("Alice enters hostile system & receives matching ShadowTick", () -> {
                ShadowCampaignState.ShadowSystemData sys;
                while ((sys = fAlice.pollShadowSystem()) != null) {
                    if ((hHyper && sys.hyperspace) || (!hHyper && !sys.hyperspace && hLocId.equals(sys.locationId))) {
                        aliceLocSeq[0] = sys.locationSeq;
                    }
                }
                if (aliceLocSeq[0] < 0) return false;
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                if (at == null || at.locationSeq != aliceLocSeq[0]) return false;
                for (ShadowCampaignState.FleetEntry fe : at.fleets) {
                    if (hFleetId.equals(fe.id)) return true;
                }
                return false;
            });

            ShadowCampaignState.ShadowCmd engage = new ShadowCampaignState.ShadowCmd();
            engage.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
            engage.locationSeq = aliceLocSeq[0];
            engage.targetEntityId = hFleetId;
            alice.sendShadowCmd(engage);

            final boolean[] invitesOk = new boolean[2];
            await("Alice gets initiator invite (mode 1) & Bob gets observer invite (mode 2)", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && ac.paramByte == 1) {
                    invitesOk[0] = true;
                }
                ShadowCampaignState.ShadowCmd bc = fBob.pollShadowCmd();
                if (bc != null && bc.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && bc.paramByte == 2) {
                    invitesOk[1] = true;
                }
                return invitesOk[0] && invitesOk[1];
            });

            battleAlice = connectCfg("Alice", port);
            final MpClientNetwork fBattleAlice = battleAlice;
            await("Battle client Alice receives CAMPAIGN_CLAIM room", () -> {
                RoomState r = fBattleAlice.getRoom();
                return r != null && r.phase == RoomState.CAMPAIGN_CLAIM && r.campaignBundleId > 0;
            });
            int battleEpoch = battleAlice.getRoom().epoch;
            battleAlice.sendRoomAction(battleEpoch, RoomState.CAMPAIGN_LAUNCH, null);

            await("Real campaign detached battle enters STATE_FIGHTING", () -> {
                WorldSnapshot snap = fBattleAlice.getLatestSnapshot();
                return snap != null && snap.battleState == WorldSnapshot.STATE_FIGHTING && snap.tick >= 5;
            });

            ShadowCampaignState.ShadowTickData bobDuring0 = waitNextTick(bob, "Bob gets tick during real campaign battle");
            long bobTsStart = bobDuring0.clockTimestamp;
            await("Campaign clock advances unpaused while Alice's real detached battle runs", () -> {
                ShadowCampaignState.ShadowTickData bt = fBob.pollLatestShadowTick();
                return bt != null && !bt.clockPaused && bt.clockTimestamp > bobTsStart;
            });

            int activeBattleEpoch = fBattleAlice.getJoinAck().battleEpoch;
            battleAlice.sendRoomAction(activeBattleEpoch, RoomState.SURRENDER, null);

            await("Detached battle settles cleanly to WAITING", () -> {
                RoomState r = fBattleAlice.getRoom();
                return r != null && r.phase == RoomState.WAITING;
            });

            final boolean[] postBattleChecks = new boolean[2];
            await("Alice receives battle report & refreshed CoopRoster", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && ac.paramByte == 1) {
                    postBattleChecks[0] = true;
                }
                SameSaveState.CoopRosterData cr = fAlice.pollCoopRoster();
                if (cr != null && cr.rosterVersion > aliceRoster[0].rosterVersion) {
                    postBattleChecks[1] = true;
                }
                return postBattleChecks[0] && postBattleChecks[1];
            });
            System.out.println("[PASS] Test 5: Real campaign detached encounter -> launch -> unpaused campaign -> surrender settlement E2E OK");

            battleAlice.stop();
            battleAlice = null;
            while (fAlice.pollShadowCmd() != null) {}
            while (fBob.pollShadowCmd() != null) {}

            charlie = connectCfg("__ssmp_camp__:Charlie", port);
            final MpClientNetwork fCharlie = charlie;
            await("Charlie connects to Server #1", () -> fCharlie.getJoinAck() != null);
            charlie.sendShadowCmd(sub);
            final String[] charlieSeed = new String[1];
            await("Charlie receives CMD_HOST_META", () -> {
                ShadowCampaignState.ShadowCmd cc = fCharlie.pollShadowCmd();
                if (cc != null && cc.cmdType == ShadowCampaignState.CMD_HOST_META) {
                    charlieSeed[0] = cc.targetEntityId;
                    return true;
                }
                return false;
            });
            charlie.sendShadowCmd(enable);
            waitNextTick(charlie, "Charlie receives initial ShadowTick");

            final int logStart;
            synchronized (serverLines) {
                logStart = serverLines.size();
            }
            stdin.println("campaign find-hostile 2");
            stdin.flush();

            final String[] dualHostiles = new String[2];
            await("Find two distinct hostile fleets in campaign", () -> {
                synchronized (serverLines) {
                    int found = 0;
                    for (int i = logStart; i < serverLines.size(); i++) {
                        String line = serverLines.get(i);
                        if (line.startsWith("HOSTILE|")) {
                            dualHostiles[found++] = line;
                            if (found >= 2) return true;
                        }
                    }
                }
                return false;
            });

            String[] h1Parts = dualHostiles[0].split("\\|", 7);
            String[] h2Parts = dualHostiles[1].split("\\|", 7);
            if (h1Parts.length < 7 || h2Parts.length < 7) {
                throw new AssertionError("Malformed HOSTILE lines: " + dualHostiles[0] + " / " + dualHostiles[1]);
            }
            String h1LocId = h1Parts[1];
            boolean h1Hyper = "1".equals(h1Parts[2]);
            String h1FleetId = h1Parts[3];
            float h1X = Float.parseFloat(h1Parts[4]);
            float h1Y = Float.parseFloat(h1Parts[5]);

            String h2LocId = h2Parts[1];
            boolean h2Hyper = "1".equals(h2Parts[2]);
            String h2FleetId = h2Parts[3];
            float h2X = Float.parseFloat(h2Parts[4]);
            float h2Y = Float.parseFloat(h2Parts[5]);
            if (h1FleetId.equals(h2FleetId)) {
                throw new AssertionError("Expected two distinct hostile fleet IDs, got " + h1FleetId);
            }
            System.out.println("[INFO] Test 7 targets: #1=" + dualHostiles[0] + " | #2=" + dualHostiles[1]);

            SameSaveState.CoopPoseData pose1 = new SameSaveState.CoopPoseData();
            pose1.locationId = h1LocId;
            pose1.hyperspace = h1Hyper;
            pose1.x = h1X + 100f;
            pose1.y = h1Y;
            pose1.facing = 180f;
            alice.sendCoopPose(pose1);

            SameSaveState.CoopPoseData pose2 = new SameSaveState.CoopPoseData();
            pose2.locationId = h2LocId;
            pose2.hyperspace = h2Hyper;
            pose2.x = h2X + 100f;
            pose2.y = h2Y;
            pose2.facing = 180f;
            bob.sendCoopPose(pose2);

            final int[] dualLocSeq = new int[] { -1, -1 };
            final boolean[] targetsVisible = new boolean[2];
            final float[] livePos = new float[4];
            await("Alice & Bob enter respective hostile systems and observe target fleets", () -> {
                ShadowCampaignState.ShadowSystemData sA;
                while ((sA = fAlice.pollShadowSystem()) != null) {
                    if ((h1Hyper && sA.hyperspace) || (!h1Hyper && !sA.hyperspace && h1LocId.equals(sA.locationId))) {
                        dualLocSeq[0] = sA.locationSeq;
                    }
                }
                ShadowCampaignState.ShadowSystemData sB;
                while ((sB = fBob.pollShadowSystem()) != null) {
                    if ((h2Hyper && sB.hyperspace) || (!h2Hyper && !sB.hyperspace && h2LocId.equals(sB.locationId))) {
                        dualLocSeq[1] = sB.locationSeq;
                    }
                }
                if (!targetsVisible[0] && dualLocSeq[0] >= 0) {
                    ShadowCampaignState.ShadowTickData tA = fAlice.pollLatestShadowTick();
                    if (tA != null && tA.locationSeq == dualLocSeq[0]) {
                        for (ShadowCampaignState.FleetEntry fe : tA.fleets) {
                            if (h1FleetId.equals(fe.id)) {
                                livePos[0] = fe.x;
                                livePos[1] = fe.y;
                                targetsVisible[0] = true;
                                break;
                            }
                        }
                    }
                }
                if (!targetsVisible[1] && dualLocSeq[1] >= 0) {
                    ShadowCampaignState.ShadowTickData tB = fBob.pollLatestShadowTick();
                    if (tB != null && tB.locationSeq == dualLocSeq[1]) {
                        for (ShadowCampaignState.FleetEntry fe : tB.fleets) {
                            if (h2FleetId.equals(fe.id)) {
                                livePos[2] = fe.x;
                                livePos[3] = fe.y;
                                targetsVisible[1] = true;
                                break;
                            }
                        }
                    }
                }
                return targetsVisible[0] && targetsVisible[1];
            });

            pose1.x = livePos[0] + 60f;
            pose1.y = livePos[1];
            alice.sendCoopPose(pose1);
            pose2.x = livePos[2] + 60f;
            pose2.y = livePos[3];
            bob.sendCoopPose(pose2);
            Thread.sleep(150L);

            ShadowCampaignState.ShadowCmd engage1 = new ShadowCampaignState.ShadowCmd();
            engage1.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
            engage1.locationSeq = dualLocSeq[0];
            engage1.targetEntityId = h1FleetId;
            alice.sendShadowCmd(engage1);

            final int[] encIds = new int[] { 0, 0 };
            final List<String> aliceNotices = new ArrayList<>();
            try {
                await("Alice receives main-process encounter #1 initiator invite", () -> {
                    ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                    if (ac != null) {
                        if (ac.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && ac.paramByte == 1) {
                            encIds[0] = ac.locationSeq;
                            return true;
                        }
                        if (ac.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE && ac.targetEntityId != null) {
                            aliceNotices.add(ac.targetEntityId);
                        }
                    }
                    return false;
                });
            } catch (AssertionError ae) {
                throw new AssertionError(ae.getMessage() + " | notices=" + aliceNotices + " | serverLogsTail=\n" + joinLogs(serverLines), ae);
            }

            while (fBob.pollShadowCmd() != null) {}
            ShadowCampaignState.ShadowCmd engage2 = new ShadowCampaignState.ShadowCmd();
            engage2.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
            engage2.locationSeq = dualLocSeq[1];
            engage2.targetEntityId = h2FleetId;
            bob.sendShadowCmd(engage2);

            final List<String> bobNotices = new ArrayList<>();
            try {
                await("Bob receives worker encounter #2 initiator invite", 45_000L, () -> {
                    ShadowCampaignState.ShadowCmd bc = fBob.pollShadowCmd();
                    if (bc != null) {
                        if (bc.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && bc.paramByte == 1) {
                            encIds[1] = bc.locationSeq;
                            return true;
                        }
                        if (bc.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE && bc.targetEntityId != null) {
                            bobNotices.add(bc.targetEntityId);
                        }
                    }
                    return false;
                });
            } catch (AssertionError ae) {
                throw new AssertionError(ae.getMessage() + " | notices=" + bobNotices + " | serverLogsTail=\n" + joinLogs(serverLines), ae);
            }
            if (encIds[0] <= 0 || encIds[1] <= 0 || encIds[0] == encIds[1]) {
                throw new AssertionError("Invalid concurrent encounter IDs: enc1=" + encIds[0] + " enc2=" + encIds[1]);
            }

            battleAlice2 = connectCfg("__ssmp_enc__:" + encIds[0] + ":Alice", port);
            battleBob2 = connectCfg("__ssmp_enc__:" + encIds[1] + ":Bob", port);
            battleCharlie = connectCfg("__ssmp_enc__:" + encIds[1] + ":Charlie", port);
            final MpClientNetwork fBA2 = battleAlice2;
            final MpClientNetwork fBB2 = battleBob2;
            final MpClientNetwork fBC2 = battleCharlie;

            await("Both concurrent battle rooms (including Worker co-op Charlie) reach CAMPAIGN_CLAIM on same single main port", () -> {
                RoomState r1 = fBA2.getRoom();
                RoomState r2 = fBB2.getRoom();
                RoomState r3 = fBC2.getRoom();
                return r1 != null && r1.phase == RoomState.CAMPAIGN_CLAIM && r1.campaignBundleId == encIds[0] * 100
                        && r2 != null && r2.phase == RoomState.CAMPAIGN_CLAIM && r2.campaignBundleId == encIds[1] * 100
                        && r3 != null && r3.phase == RoomState.CAMPAIGN_CLAIM && r3.campaignBundleId == encIds[1] * 100
                        && r2.members.size() >= 2;
            });

            battleAlice2.sendRoomAction(battleAlice2.getRoom().epoch, RoomState.CAMPAIGN_LAUNCH, null);
            battleBob2.sendRoomAction(battleBob2.getRoom().epoch, RoomState.CAMPAIGN_LAUNCH, null);

            await("Both independent battles (and Worker co-op joiner Charlie) enter STATE_FIGHTING simultaneously", () -> {
                WorldSnapshot s1 = fBA2.getLatestSnapshot();
                WorldSnapshot s2 = fBB2.getLatestSnapshot();
                WorldSnapshot s3 = fBC2.getLatestSnapshot();
                return s1 != null && s1.battleState == WorldSnapshot.STATE_FIGHTING && s1.tick >= 5
                        && s2 != null && s2.battleState == WorldSnapshot.STATE_FIGHTING && s2.tick >= 5
                        && s3 != null && s3.battleState == WorldSnapshot.STATE_FIGHTING && s3.tick >= 5;
            });

            ShadowCampaignState.ShadowTickData charlieTick0 = waitNextTick(charlie, "Charlie receives tick during dual battles");
            long charlieTs0 = charlieTick0.clockTimestamp;
            await("Charlie campaign clock continues unpaused during dual concurrent battles", () -> {
                ShadowCampaignState.ShadowTickData ct = fCharlie.pollLatestShadowTick();
                return ct != null && !ct.clockPaused && ct.clockTimestamp > charlieTs0;
            });

            while (fAlice.pollShadowCmd() != null) {}
            while (fBob.pollShadowCmd() != null) {}
            battleAlice2.sendRoomAction(battleAlice2.getJoinAck().battleEpoch, RoomState.SURRENDER, null);
            battleBob2.sendRoomAction(battleBob2.getJoinAck().battleEpoch, RoomState.SURRENDER, null);

            await("Both concurrent battles settle cleanly to WAITING", () -> {
                RoomState r1 = fBA2.getRoom();
                RoomState r2 = fBB2.getRoom();
                return r1 != null && r1.phase == RoomState.WAITING
                        && r2 != null && r2.phase == RoomState.WAITING;
            });

            final boolean[] closeAndReportOk = new boolean[4];
            await("Both encounters emit invite-close (paramByte=3) and battle reports", () -> {
                ShadowCampaignState.ShadowCmd ac;
                while ((ac = fAlice.pollShadowCmd()) != null) {
                    if (ac.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && ac.paramByte == 3 && ac.locationSeq == encIds[0]) {
                        closeAndReportOk[0] = true;
                    }
                    if (ac.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && ac.paramByte == 1) {
                        closeAndReportOk[2] = true;
                    }
                }
                ShadowCampaignState.ShadowCmd bc;
                while ((bc = fBob.pollShadowCmd()) != null) {
                    if (bc.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && bc.paramByte == 3 && bc.locationSeq == encIds[1]) {
                        closeAndReportOk[1] = true;
                    }
                    if (bc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && bc.paramByte == 1) {
                        closeAndReportOk[3] = true;
                    }
                }
                return closeAndReportOk[0] && closeAndReportOk[1] && closeAndReportOk[2] && closeAndReportOk[3];
            });
            System.out.println("[PASS] Test 7: Concurrent dual independent battles + Worker co-op joiner via single-port proxy & unpaused 3rd-player campaign OK");

            battleAlice2.stop();
            battleAlice2 = null;
            battleBob2.stop();
            battleBob2 = null;
            battleCharlie.stop();
            battleCharlie = null;

            while (fAlice.pollShadowCmd() != null) {}
            while (fBob.pollShadowCmd() != null) {}
            while (fCharlie.pollShadowCmd() != null) {}
            int charlieRosterVer = 0;
            SameSaveState.CoopRosterData prevCharlieRoster;
            while ((prevCharlieRoster = fCharlie.pollCoopRoster()) != null) {
                charlieRosterVer = Math.max(charlieRosterVer, prevCharlieRoster.rosterVersion);
            }

            ShadowCampaignState.ShadowCmd payCmd = new ShadowCampaignState.ShadowCmd();
            payCmd.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
            payCmd.targetEntityId = "/pay Bob 1500";
            alice.sendShadowCmd(payCmd);

            final boolean[] payOk = new boolean[4];
            await("/pay Bob 1500 updates wallets privately and persists", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && ac.paramByte == 2
                        && ac.targetEntityId != null && ac.targetEntityId.contains("1500")) {
                    payOk[0] = true;
                }
                ShadowCampaignState.ShadowCmd bc = fBob.pollShadowCmd();
                if (bc != null && bc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && bc.paramByte == 2
                        && bc.targetEntityId != null && bc.targetEntityId.contains("1500")) {
                    payOk[1] = true;
                }
                ShadowCampaignState.ShadowCmd cc = fCharlie.pollShadowCmd();
                if (cc != null && cc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE
                        && cc.targetEntityId != null && (cc.targetEntityId.contains("/pay") || cc.targetEntityId.contains("1500"))) {
                    throw new AssertionError("Private /pay command leaked to Charlie: " + cc.targetEntityId);
                }
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                if (at != null && Math.abs(at.credits - 45000f) < 2f) {
                    payOk[2] = true;
                }
                ShadowCampaignState.ShadowTickData bt = fBob.pollLatestShadowTick();
                if (bt != null && Math.abs(bt.credits - 53500f) < 2f) {
                    payOk[3] = true;
                }
                return payOk[0] && payOk[1] && payOk[2] && payOk[3];
            });

            ShadowCampaignState.ShadowCmd whoCmd = new ShadowCampaignState.ShadowCmd();
            whoCmd.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
            whoCmd.targetEntityId = "/who";
            alice.sendShadowCmd(whoCmd);

            ShadowCampaignState.ShadowCmd battlesCmd = new ShadowCampaignState.ShadowCmd();
            battlesCmd.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
            battlesCmd.targetEntityId = "/battles";
            alice.sendShadowCmd(battlesCmd);

            final boolean[] queryOk = new boolean[2];
            await("Alice receives private /who & /battles replies", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && ac.paramByte == 2 && ac.targetEntityId != null) {
                    if (ac.targetEntityId.contains("Alice")) queryOk[0] = true;
                    if (ac.targetEntityId.toLowerCase().contains("worker")) queryOk[1] = true;
                }
                return queryOk[0] && queryOk[1];
            });

            stdin.println("say V03 Ready");
            stdin.println("campaign respawn Charlie");
            stdin.flush();

            final boolean[] adminOk = new boolean[3];
            final int minCharlieVer = charlieRosterVer;
            await("Charlie receives server announcement and respawn emergency fleet", () -> {
                ShadowCampaignState.ShadowCmd cc = fCharlie.pollShadowCmd();
                if (cc != null) {
                    if (cc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && cc.paramByte == 2
                            && cc.targetEntityId != null && cc.targetEntityId.contains("V03 Ready")) {
                        adminOk[0] = true;
                    }
                    if (cc.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE && cc.targetEntityId != null) {
                        adminOk[1] = true;
                    }
                }
                SameSaveState.CoopRosterData cr = fCharlie.pollCoopRoster();
                if (cr != null && cr.rosterVersion > minCharlieVer && cr.hasTaskForce) {
                    adminOk[2] = true;
                }
                return adminOk[0] && adminOk[1] && adminOk[2];
            });
            System.out.println("[PASS] Test 8: Slash commands (/pay, /who, /battles), server broadcast & emergency respawn verified (Alice=45000, Bob=53500)");

            while (fAlice.pollShadowCmd() != null) {}
            while (fBob.pollShadowCmd() != null) {}

            ShadowCampaignState.ShadowCmd bountyRefresh = new ShadowCampaignState.ShadowCmd();
            bountyRefresh.cmdType = ShadowCampaignState.CMD_BOUNTY_ACTION;
            bountyRefresh.paramByte = 0;
            alice.sendShadowCmd(bountyRefresh);

            final int[] bountyIdRef = new int[1];
            final int[] bountyRewardRef = new int[1];
            await("Alice receives server bounty list (CMD_BOUNTY_SYNC)", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC
                        && ac.paramByte == 1 && ac.locationSeq > 0 && ac.fromPlayerId >= 15000) {
                    bountyIdRef[0] = ac.locationSeq;
                    bountyRewardRef[0] = ac.fromPlayerId;
                    return true;
                }
                return false;
            });

            ShadowCampaignState.ShadowCmd bountyAccept = new ShadowCampaignState.ShadowCmd();
            bountyAccept.cmdType = ShadowCampaignState.CMD_BOUNTY_ACTION;
            bountyAccept.paramByte = 1;
            bountyAccept.locationSeq = bountyIdRef[0];
            alice.sendShadowCmd(bountyAccept);

            final boolean[] bountyAcceptedOk = new boolean[2];
            await("Alice receives bounty acceptance sync & battle notice", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null) {
                    if (ac.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC
                            && ac.paramByte == 2 && ac.locationSeq == bountyIdRef[0]) {
                        bountyAcceptedOk[0] = true;
                    }
                    if (ac.cmdType == ShadowCampaignState.CMD_BATTLE_NOTICE
                            && ac.targetEntityId != null && ac.targetEntityId.contains("#" + bountyIdRef[0])) {
                        bountyAcceptedOk[1] = true;
                    }
                }
                return bountyAcceptedOk[0] && bountyAcceptedOk[1];
            });

            ShadowCampaignState.ShadowCmd missionReward = new ShadowCampaignState.ShadowCmd();
            missionReward.cmdType = ShadowCampaignState.CMD_MISSION_REWARD;
            missionReward.paramByte = 1;
            missionReward.x = 3500f;
            missionReward.y = -1f;
            missionReward.targetEntityId = "勘探委托奖励";
            alice.sendShadowCmd(missionReward);

            await("Alice receives +3500 C mission reward into server wallet (48500 C)", () -> {
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                return at != null && Math.abs(at.credits - 48500f) < 2f;
            });

            ShadowCampaignState.ShadowCmd bobBountyChat = new ShadowCampaignState.ShadowCmd();
            bobBountyChat.cmdType = ShadowCampaignState.CMD_CHAT_MESSAGE;
            bobBountyChat.targetEntityId = "/bounty";
            bob.sendShadowCmd(bobBountyChat);

            await("Bob receives /bounty system summary", () -> {
                ShadowCampaignState.ShadowCmd bc = fBob.pollShadowCmd();
                return bc != null && bc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE
                        && bc.paramByte == 2 && bc.targetEntityId != null
                        && bc.targetEntityId.contains("#" + bountyIdRef[0]);
            });
            System.out.println("[PASS] Test 9: Authoritative server bounty board (#" + bountyIdRef[0]
                    + ", " + bountyRewardRef[0] + " C) & non-combat mission reward sync (+3500 C -> 48500 C) verified");

            while (fAlice.pollShadowCmd() != null) {}
            while (fBob.pollShadowCmd() != null) {}
            final AtomicBoolean periodicBountySeen = new AtomicBoolean(false);

            final int gateLogStart;
            synchronized (serverLines) {
                gateLogStart = serverLines.size();
            }
            stdin.println("campaign gates");
            stdin.flush();
            final String[] gateLine = new String[1];
            await("Find unscanned gate entity for exploration sync test", () -> {
                synchronized (serverLines) {
                    for (int i = gateLogStart; i < serverLines.size(); i++) {
                        String ln = serverLines.get(i);
                        if (ln.startsWith("GATE|")) {
                            gateLine[0] = ln;
                            return true;
                        }
                    }
                }
                return false;
            });
            String[] gParts = gateLine[0].split("\\|", 6);
            if (gParts.length < 6) {
                throw new AssertionError("Malformed GATE line: " + gateLine[0]);
            }
            String testGateId = gParts[1];
            String gateLocId = gParts[2];
            boolean gateHyper = "1".equals(gParts[3]);
            float gateX = Float.parseFloat(gParts[4]);
            float gateY = Float.parseFloat(gParts[5]);

            SameSaveState.CoopPoseData farPose = new SameSaveState.CoopPoseData();
            farPose.locationId = gateLocId;
            farPose.hyperspace = gateHyper;
            farPose.x = gateX + 5000f;
            farPose.y = gateY;
            farPose.facing = 180f;
            alice.sendCoopPose(farPose);
            Thread.sleep(250L);

            ShadowCampaignState.ShadowCmd scanGate = new ShadowCampaignState.ShadowCmd();
            scanGate.cmdType = ShadowCampaignState.CMD_GATE_SYNC;
            scanGate.paramByte = 2;
            scanGate.targetEntityId = testGateId;
            alice.sendShadowCmd(scanGate);
            Thread.sleep(250L);
            ShadowCampaignState.ShadowCmd checkFar;
            while ((checkFar = fBob.pollShadowCmd()) != null) {
                if (checkFar.cmdType == ShadowCampaignState.CMD_GATE_SYNC && checkFar.paramByte == 2
                        && testGateId.equals(checkFar.targetEntityId)) {
                    throw new AssertionError("Server accepted out-of-range (>2500f) CMD_GATE_SYNC(2) for " + testGateId);
                }
                if (checkFar.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC && checkFar.paramByte == 1) {
                    periodicBountySeen.set(true);
                }
            }

            SameSaveState.CoopPoseData nearPose = new SameSaveState.CoopPoseData();
            nearPose.locationId = gateLocId;
            nearPose.hyperspace = gateHyper;
            nearPose.x = gateX + 120f;
            nearPose.y = gateY;
            nearPose.facing = 180f;
            alice.sendCoopPose(nearPose);
            Thread.sleep(300L);
            alice.sendShadowCmd(scanGate);

            final boolean[] gateSyncOk = new boolean[2];
            await("Bob receives Alice scanned gate sync & chat notification", () -> {
                ShadowCampaignState.ShadowCmd bc;
                while ((bc = fBob.pollShadowCmd()) != null) {
                    if (bc.cmdType == ShadowCampaignState.CMD_GATE_SYNC && bc.paramByte == 2
                            && testGateId.equals(bc.targetEntityId)) {
                        gateSyncOk[0] = true;
                    }
                    if (bc.cmdType == ShadowCampaignState.CMD_CHAT_MESSAGE && bc.paramByte == 2
                            && bc.targetEntityId != null && bc.targetEntityId.contains("Alice")) {
                        gateSyncOk[1] = true;
                    }
                    if (bc.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC && bc.paramByte == 1) {
                        periodicBountySeen.set(true);
                    }
                }
                return gateSyncOk[0] && gateSyncOk[1];
            });

            final int unlockLogStart;
            synchronized (serverLines) {
                unlockLogStart = serverLines.size();
            }
            stdin.println("campaign unlock-gates");
            stdin.flush();

            final boolean[] unlockOk = new boolean[2];
            await("Live campaign unlock-gates prints count & broadcasts CMD_GATE_SYNC(3)", () -> {
                synchronized (serverLines) {
                    for (int i = unlockLogStart; i < serverLines.size(); i++) {
                        String ln = serverLines.get(i);
                        if (ln.contains("GATES_UNLOCKED=") && !ln.contains("GATES_UNLOCKED=0")) {
                            unlockOk[0] = true;
                        }
                    }
                }
                ShadowCampaignState.ShadowCmd bc;
                while ((bc = fBob.pollShadowCmd()) != null) {
                    if (bc.cmdType == ShadowCampaignState.CMD_GATE_SYNC && bc.paramByte == 3) {
                        unlockOk[1] = true;
                    }
                    if (bc.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC && bc.paramByte == 1) {
                        periodicBountySeen.set(true);
                    }
                }
                return unlockOk[0] && unlockOk[1];
            });
            System.out.println("[PASS] Test 10: Exploration gate range check + scan sync (" + testGateId
                    + ") & live campaign unlock-gates broadcast verified");

            dupAlice = connectCfg("__ssmp_camp__:Alice", port);
            final MpClientNetwork fDupAlice = dupAlice;
            await("Duplicate online campaign login rejected", () -> fDupAlice.isJoinRejected());
            if (dupAlice.getJoinAck() != null) {
                throw new AssertionError("Duplicate online login unexpectedly obtained JoinAck");
            }
            dupAlice.stop();
            dupAlice = null;

            badEnc = connectCfg("__ssmp_enc__:999999:Alice", port);
            final MpClientNetwork fBadEnc = badEnc;
            await("Ended/unknown encounterId login rejected", () -> fBadEnc.isJoinRejected());
            badEnc.stop();
            badEnc = null;
            waitNextTick(alice, "Original Alice keeps receiving ticks after dup rejection");
            System.out.println("[PASS] Test 11: Duplicate online name login & ended encounterId rejection verified");

            final int discLogStart;
            synchronized (serverLines) {
                discLogStart = serverLines.size();
            }
            stdin.println("campaign find-hostile 3");
            stdin.flush();
            final String[] discHostile = new String[1];
            await("Find hostile fleet for combat-entry disconnect test", () -> {
                synchronized (serverLines) {
                    for (int i = discLogStart; i < serverLines.size(); i++) {
                        String ln = serverLines.get(i);
                        if (ln.startsWith("HOSTILE|") && !ln.contains("|" + hFleetId + "|")
                                && !ln.contains("|" + h1FleetId + "|") && !ln.contains("|" + h2FleetId + "|")) {
                            discHostile[0] = ln;
                            return true;
                        }
                    }
                }
                return false;
            });
            String[] dParts = discHostile[0].split("\\|", 7);
            String dLocId = dParts[1];
            boolean dHyper = "1".equals(dParts[2]);
            String dFleetId = dParts[3];
            float dX = Float.parseFloat(dParts[4]);
            float dY = Float.parseFloat(dParts[5]);

            SameSaveState.CoopPoseData dPose = new SameSaveState.CoopPoseData();
            dPose.locationId = dLocId;
            dPose.hyperspace = dHyper;
            dPose.x = dX + 90f;
            dPose.y = dY;
            dPose.facing = 180f;
            alice.sendCoopPose(dPose);

            final int[] dLocSeq = new int[] { -1 };
            await("Alice arrives at Test 12 target fleet", () -> {
                ShadowCampaignState.ShadowSystemData sys;
                while ((sys = fAlice.pollShadowSystem()) != null) {
                    if ((dHyper && sys.hyperspace) || (!dHyper && !sys.hyperspace && dLocId.equals(sys.locationId))) {
                        dLocSeq[0] = sys.locationSeq;
                    }
                }
                if (dLocSeq[0] < 0) return false;
                ShadowCampaignState.ShadowTickData at = fAlice.pollLatestShadowTick();
                if (at == null || at.locationSeq != dLocSeq[0]) return false;
                for (ShadowCampaignState.FleetEntry fe : at.fleets) {
                    if (dFleetId.equals(fe.id)) return true;
                }
                return false;
            });

            while (fAlice.pollShadowCmd() != null) {}
            ShadowCampaignState.ShadowCmd dEngage = new ShadowCampaignState.ShadowCmd();
            dEngage.cmdType = ShadowCampaignState.CMD_ENGAGE_FLEET;
            dEngage.locationSeq = dLocSeq[0];
            dEngage.targetEntityId = dFleetId;
            alice.sendShadowCmd(dEngage);

            final int[] discEncId = new int[1];
            await("Alice gets Test 12 battle invite", () -> {
                ShadowCampaignState.ShadowCmd ac = fAlice.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_BATTLE_INVITE && ac.paramByte == 1 && ac.locationSeq > 0) {
                    discEncId[0] = ac.locationSeq;
                    return true;
                }
                return false;
            });

            alice.stop();
            alice = null;
            Thread.sleep(250L);

            battleAlice3 = connectCfg("__ssmp_enc__:" + discEncId[0] + ":Alice", port);
            final MpClientNetwork fBA3 = battleAlice3;
            await("Battle client enters CAMPAIGN_CLAIM despite campaign disconnect", () -> {
                if (fBA3.isJoinRejected()) {
                    throw new AssertionError("Encounter was unexpectedly aborted on campaign subscriber leave");
                }
                RoomState r = fBA3.getRoom();
                return r != null && r.phase == RoomState.CAMPAIGN_CLAIM;
            });
            battleAlice3.sendRoomAction(battleAlice3.getRoom().epoch, RoomState.CAMPAIGN_LAUNCH, null);
            await("Test 12 battle enters STATE_FIGHTING", () -> {
                WorldSnapshot s = fBA3.getLatestSnapshot();
                return s != null && s.battleState == WorldSnapshot.STATE_FIGHTING && s.tick >= 2;
            });
            battleAlice3.sendRoomAction(battleAlice3.getJoinAck().battleEpoch, RoomState.SURRENDER, null);
            await("Test 12 battle settles to WAITING", () -> {
                RoomState r = fBA3.getRoom();
                return r != null && r.phase == RoomState.WAITING;
            });
            battleAlice3.stop();
            battleAlice3 = null;

            aliceReconn = connectCfg("__ssmp_camp__:Alice", port);
            final MpClientNetwork fAliceReconn = aliceReconn;
            await("Alice reconnects to campaign after battle", () -> fAliceReconn.getJoinAck() != null);
            aliceReconn.sendShadowCmd(sub);
            final boolean[] reconnMeta = new boolean[1];
            await("Reconnected Alice gets CMD_HOST_META", () -> {
                ShadowCampaignState.ShadowCmd c = fAliceReconn.pollShadowCmd();
                if (c != null && c.cmdType == ShadowCampaignState.CMD_HOST_META) {
                    reconnMeta[0] = true;
                    return true;
                }
                return false;
            });
            aliceReconn.sendShadowCmd(enable);
            await("Reconnected Alice resumes ShadowTick with 48500 C", () -> {
                ShadowCampaignState.ShadowTickData at = fAliceReconn.pollLatestShadowTick();
                return at != null && Math.abs(at.credits - 48500f) < 2f;
            });
            System.out.println("[PASS] Test 12: Campaign-disconnect during battle prep preserved encounter #"
                    + discEncId[0] + " & reconnected cleanly");

            await("20s periodic bounty refresh timer emits CMD_BOUNTY_SYNC", 25_000L, () -> {
                if (periodicBountySeen.get()) return true;
                ShadowCampaignState.ShadowCmd bc;
                while ((bc = fBob.pollShadowCmd()) != null) {
                    if (bc.cmdType == ShadowCampaignState.CMD_BOUNTY_SYNC && bc.paramByte == 1) {
                        periodicBountySeen.set(true);
                        return true;
                    }
                }
                return false;
            });
            System.out.println("[PASS] Test 13: 20s periodic bounty refresh timer verified");

            charlie.stop();
            charlie = null;
            aliceReconn.stop();
            aliceReconn = null;
            bob.stop();

            stdin.println("campaign save save_m3_persist");
            stdin.println("stop");
            stdin.flush();

            boolean exited1 = serverProc.waitFor(45, TimeUnit.SECONDS);
            if (!exited1 || serverProc.exitValue() != 0) {
                throw new AssertionError("Server #1 shutdown failed. Logs:\n" + joinLogs(serverLines));
            }
            Path savedOut = savesDir.resolve("save_m3_persist");
            if (!Files.isRegularFile(savedOut.resolve("descriptor.xml"))
                    || !Files.isRegularFile(savedOut.resolve("campaign.xml"))
                    || Files.size(savedOut.resolve("campaign.xml")) <= 0L) {
                throw new AssertionError("Saved output missing under " + savedOut);
            }

            Path cfgFile2 = sandboxDir.resolve("server2.properties");
            Path logsDir2 = sandboxDir.resolve("logs2");
            Files.createDirectories(logsDir2);
            String props2 = "server-ip=127.0.0.1\n"
                    + "server-port=" + port2 + "\n"
                    + "max-players=8\n"
                    + "tick-rate=60\n"
                    + "snapshot-rate=30\n"
                    + "campaign-save=save_m3_persist\n"
                    + "campaign-tick-rate=20\n"
                    + "campaign-autosave-minutes=0\n"
                    + "campaign-host-name=SS-Server\n"
                    + "campaign-shared-wallet=false\n"
                    + "campaign-starting-credits=50000\n";
            Files.writeString(cfgFile2, props2, StandardCharsets.US_ASCII);

            serverProc2 = buildServerProcess(
                    javaExe, workCore, cfgFile2, logsDir2, savesDir, screenshotsDir, modsDir, serverCp).start();
            AtomicBoolean server2Ready = new AtomicBoolean(false);
            List<String> server2Lines = new ArrayList<>();
            startLogPump(serverProc2, server2Lines, server2Ready);
            final Process fProc2 = serverProc2;
            await("Server #2 startup from save_m3_persist", 45_000L, () -> {
                if (!fProc2.isAlive()) {
                    throw new AssertionError("Server #2 exited early! Logs:\n" + joinLogs(server2Lines));
                }
                return server2Ready.get();
            });

            alice2 = connectCfg("__ssmp_camp__:Alice", port2);
            bob2 = connectCfg("__ssmp_camp__:Bob", port2);
            final MpClientNetwork fA2 = alice2;
            final MpClientNetwork fB2 = bob2;
            await("Alice & Bob reconnect to Server #2", () -> fA2.getJoinAck() != null && fB2.getJoinAck() != null);
            alice2.sendShadowCmd(sub);
            bob2.sendShadowCmd(sub);

            final String[] restartSeed = new String[2];
            await("Server #2 sends CMD_HOST_META", () -> {
                ShadowCampaignState.ShadowCmd ac = fA2.pollShadowCmd();
                if (ac != null && ac.cmdType == ShadowCampaignState.CMD_HOST_META) restartSeed[0] = ac.targetEntityId;
                ShadowCampaignState.ShadowCmd bc = fB2.pollShadowCmd();
                if (bc != null && bc.cmdType == ShadowCampaignState.CMD_HOST_META) restartSeed[1] = bc.targetEntityId;
                return restartSeed[0] != null && restartSeed[1] != null;
            });
            alice2.sendShadowCmd(enable);
            bob2.sendShadowCmd(enable);

            final float[] persistedCredits = new float[2];
            await("Alice resumes with 48500 C & Bob resumes with 53500 C across full server restart", () -> {
                ShadowCampaignState.ShadowTickData at = fA2.pollLatestShadowTick();
                if (at != null) persistedCredits[0] = at.credits;
                ShadowCampaignState.ShadowTickData bt = fB2.pollLatestShadowTick();
                if (bt != null) persistedCredits[1] = bt.credits;
                return Math.abs(persistedCredits[0] - 48500f) < 2f
                        && Math.abs(persistedCredits[1] - 53500f) < 2f;
            });

            alice2.stop();
            bob2.stop();
            PrintWriter stdin2 = new PrintWriter(new OutputStreamWriter(serverProc2.getOutputStream(), StandardCharsets.UTF_8), true);
            stdin2.println("stop");
            stdin2.flush();
            boolean exited2 = serverProc2.waitFor(45, TimeUnit.SECONDS);
            if (!exited2 || serverProc2.exitValue() != 0) {
                throw new AssertionError("Server #2 shutdown failed. Logs:\n" + joinLogs(server2Lines));
            }
            System.out.println("[PASS] Test 6: Full server restart persistence verified (Alice=48500 C, Bob=53500 C)");
            System.out.println("ALL HEADLESS CAMPAIGN SERVER E2E TESTS PASSED!");
        } finally {
            if (dupAlice != null) dupAlice.stop();
            if (badEnc != null) badEnc.stop();
            if (battleAlice3 != null) battleAlice3.stop();
            if (aliceReconn != null) aliceReconn.stop();
            if (battleAlice != null) battleAlice.stop();
            if (battleAlice2 != null) battleAlice2.stop();
            if (battleBob2 != null) battleBob2.stop();
            if (battleCharlie != null) battleCharlie.stop();
            if (charlie != null) charlie.stop();
            if (alice != null) alice.stop();
            if (bob != null) bob.stop();
            if (alice2 != null) alice2.stop();
            if (bob2 != null) bob2.stop();
            if (serverProc.isAlive()) serverProc.destroyForcibly();
            if (serverProc2 != null && serverProc2.isAlive()) serverProc2.destroyForcibly();
        }
    }
}
