import com.fs.starfarer.api.combat.CombatAssignmentType;
import java.io.File;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.WritableByteChannel;
import java.util.Arrays;
import ssmp.protocol.TcpFrameQueue;
import java.net.URLClassLoader;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import ssmp.client.MpClientConfig;
import ssmp.client.MpClientNetwork;
import ssmp.protocol.NetProtocol;
import ssmp.protocol.RoomState;
import ssmp.protocol.FleetRoster;
import ssmp.protocol.PlayerInputFrame;
import ssmp.protocol.TacticalState;
import ssmp.protocol.WorldSnapshot;

public final class SandboxAndE2ETest {
    public static void main(String[] args) throws Exception {
        if ("--replica".equals(args[0])) {
            verifyLivePanelAndReconnect();
            verifyServerMotionAndFire();
            verifyLockedAim();
            verifyOrdnanceFrames();
            verifySplitTimeline();
            verifyMissileLifetime();
            return;
        }
        String clientJarPath = args[0];
        int port = Integer.parseInt(args[1]);

        System.out.println("=== [TEST 1] Starsector Mod Sandbox (scripts.B) Verification ===");
        Class<?> settingsCls = Class.forName("com.fs.starfarer.settings.StarfarerSettings");
        for (java.lang.reflect.Field f : settingsCls.getDeclaredFields()) {
            if (f.getType().getName().equals("org.json.JSONObject") && java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                f.setAccessible(true);
                if (f.get(null) == null) {
                    org.json.JSONObject dummy = new org.json.JSONObject();
                    dummy.put("devMode", false);
                    f.set(null, dummy);
                }
            }
        }
        Class<?> sandboxCls = Class.forName("com.fs.starfarer.loading.scripts.B");
        ClassLoader sandboxCL = (ClassLoader) sandboxCls
                .getConstructor(ClassLoader.class)
                .newInstance(new ClassLoader(SandboxAndE2ETest.class.getClassLoader()) {
                    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (name.startsWith("ssmp.")) throw new ClassNotFoundException(name);
                        return super.loadClass(name, resolve);
                    }
                });

        String[] criticalClasses = {
            "java.nio.channels.SocketChannel",
            "java.nio.channels.Selector",
            "java.nio.channels.SelectionKey",
            "java.nio.ByteBuffer",
            "java.util.ArrayDeque",
            "java.nio.channels.WritableByteChannel",
            "java.net.InetSocketAddress",
            "java.net.SocketAddress",
            "java.net.StandardSocketOptions",
            "org.lwjgl.Sys",
            "java.awt.Toolkit",
            "java.awt.datatransfer.Clipboard",
            "java.awt.datatransfer.DataFlavor",
            "java.awt.datatransfer.StringSelection",
            "java.awt.datatransfer.Transferable",
            "java.io.IOException",
            "java.lang.Thread",
            "java.util.concurrent.ConcurrentLinkedQueue",
            "java.util.concurrent.atomic.AtomicBoolean",
            "java.util.concurrent.atomic.AtomicReference",
            "java.nio.charset.StandardCharsets"
        };
        for (String cc : criticalClasses) {
            sandboxCL.loadClass(cc);
        }

        URL[] urls = new URL[]{ new File(clientJarPath).toURI().toURL() };
        try (URLClassLoader modCL = new URLClassLoader(urls, sandboxCL);
             JarFile jf = new JarFile(clientJarPath)) {
            int loadedCount = 0;
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry e = en.nextElement();
                if (e.getName().endsWith(".class")) {
                    String clsName = e.getName().replace('/', '.').substring(0, e.getName().length() - 6);
                    Class<?> c = Class.forName(clsName, false, modCL);
                    if (c.getClassLoader() != modCL) throw new AssertionError("Wrong mod class loader: " + clsName);
                    c.getDeclaredMethods();
                    c.getDeclaredFields();
                    loadedCount++;
                }
            }
            Class<?> configType = modCL.loadClass("ssmp.client.MpClientConfig");
            Class<?> netType = modCL.loadClass("ssmp.client.MpClientNetwork");
            Object config = configType.getConstructor().newInstance();
            configType.getField("serverPort").setInt(config, port);
            configType.getField("playerName").set(config, "SandboxClient");
            Object network = netType.getConstructor(configType).newInstance(config);
            var latest = netType.getMethod("getLatestSnapshot");
            netType.getMethod("start").invoke(network);
            try {
                long deadline = System.nanoTime() + 4_000_000_000L;
                while (latest.invoke(network) == null && System.nanoTime() < deadline) Thread.sleep(20);
                if (latest.invoke(network) == null) throw new AssertionError("Sandbox client failed to receive: " + netType.getMethod("getLastError").invoke(network));
            } finally {
                netType.getMethod("stop").invoke(network);
            }
            System.out.println("  [PASS] Loaded & verified " + loadedCount + " mod classes + " + criticalClasses.length + " JDK classes inside scripts.B (ZERO SecurityException)!");
        }

        verifyProtocolAndFraming();
        verifyReplicaCallbacks();
        runHeadlessReplicaChecks(clientJarPath);

        System.out.println("=== [TEST 2] Three-ship fleets, 4-player lobby, ownership, Tactical & Disconnect Lifecycle Test ===");
        MpClientNetwork p1 = makeClient("127.0.0.1", port, "P1");
        MpClientNetwork p2 = makeClient("127.0.0.1", port, "P2");
        MpClientNetwork p3 = makeClient("127.0.0.1", port, "P3");
        MpClientNetwork p4 = makeClient("127.0.0.1", port, "P4");
        MpClientNetwork p3Rejoin = null;

        p1.start();
        Thread.sleep(150L);
        p2.start();
        Thread.sleep(150L);
        p3.start();
        Thread.sleep(150L);
        p4.start();

        int epochAtTest2Start;
        try {
            startRoom(new MpClientNetwork[]{p1, p2, p3, p4}, new int[]{0, 0, 1, 1});
            long deadline = System.currentTimeMillis() + 8000L;
            while (System.currentTimeMillis() < deadline) {
                if (ready(p1) && ready(p2) && ready(p3) && ready(p4)) {
                    break;
                }
                Thread.sleep(50L);
            }

            if (!ready(p1) || !ready(p2) || !ready(p3) || !ready(p4)) {
                throw new AssertionError("4-player handshake or battle start timed out");
            }

            NetProtocol.JoinAck a1 = p1.getJoinAck();
            NetProtocol.JoinAck a2 = p2.getJoinAck();
            NetProtocol.JoinAck a3 = p3.getJoinAck();
            NetProtocol.JoinAck a4 = p4.getJoinAck();
            epochAtTest2Start = a1.battleEpoch;

            System.out.printf("  [PASS] 4-Player Join OK: P1(T=%d,S=%d) P2(T=%d,S=%d) P3(T=%d,S=%d) P4(T=%d,S=%d)%n",
                    a1.teamId, a1.controlledShipId, a2.teamId, a2.controlledShipId,
                    a3.teamId, a3.controlledShipId, a4.teamId, a4.controlledShipId);

            if (a1.teamId != 0 || a2.teamId != 0 || a3.teamId != 1 || a4.teamId != 1) {
                throw new AssertionError("Faction assignment mismatch!");
            }
            for (NetProtocol.JoinAck ack : new NetProtocol.JoinAck[]{a1, a2, a3, a4}) {
                if (ack.roster.ships.size() != 12 || ack.roster.ownedSlot(ack.playerId, 0).shipId != ack.controlledShipId) {
                    throw new AssertionError("Incorrect initial fleet ownership");
                }
            }

            if (args.length > 2 && Integer.parseInt(args[2]) == 4) {
                try (java.net.Socket extra = new java.net.Socket("127.0.0.1", port)) {
                    extra.setSoTimeout(2500);
                    ByteBuffer join = ByteBuffer.allocate(128);
                    NetProtocol.encodeJoinReq(join, "Extra", 0L);
                    java.io.DataOutputStream stream = new java.io.DataOutputStream(extra.getOutputStream());
                    stream.writeShort(join.position());
                    stream.write(join.array(), 0, join.position());
                    if (extra.getInputStream().read() != -1) throw new AssertionError("Player limit ignored");
                }
            }
            try (java.net.Socket oldClient = new java.net.Socket("127.0.0.1", port)) {
                oldClient.setSoTimeout(2500);
                ByteBuffer join = ByteBuffer.allocate(64);
                NetProtocol.encodeJoinReq(join, "PreviousVersion", 0L);
                join.put(2, (byte) (ssmp.protocol.FleetRoster.PROTOCOL_VERSION - 1));
                java.io.DataOutputStream out = new java.io.DataOutputStream(oldClient.getOutputStream());
                out.writeShort(join.position());
                out.write(join.array(), 0, join.position());
                if (oldClient.getInputStream().read() != -1) throw new AssertionError("Incompatible header accepted");
            }
            Set<String> receivedCells = new HashSet<>();
            long armorDeadline = System.nanoTime() + 2_000_000_000L;
            while (receivedCells.size() <= 64 && System.nanoTime() < armorDeadline) {
                for (WorldSnapshot.ArmorDelta delta : p4.drainArmorDeltas()) {
                    receivedCells.add(delta.shipId + "/" + delta.cellX + "/" + delta.cellY);
                }
                Thread.sleep(10);
            }
            if (receivedCells.size() <= 64) throw new AssertionError("Armor updates stopped at first 64 cells");
            System.out.println("  [PASS] Incompatible peer isolated, armor continued across snapshots: " + receivedCells.size());
            Thread.sleep(200L);
            WorldSnapshot s1 = p1.getLatestSnapshot();
            WorldSnapshot s2 = p2.getLatestSnapshot();
            WorldSnapshot s3 = p3.getLatestSnapshot();
            WorldSnapshot s4 = p4.getLatestSnapshot();

            if (s1.ships.size() != 12) {
                throw new AssertionError("Expected 12 deployed ships, got " + s1.ships.size());
            }

            WorldSnapshot.ShipState p2SeesP1 = findShip(s2, a1.controlledShipId);
            WorldSnapshot.ShipState p1SeesP3 = findShip(s1, a3.controlledShipId);
            WorldSnapshot.ShipState p4SeesP3 = findShip(s4, a3.controlledShipId);
            WorldSnapshot.ShipState p3SeesP1 = findShip(s3, a1.controlledShipId);

            System.out.printf("  [PASS] Ally/Enemy Isolation: P2 sees P1(team=%d,pilotType=%d) & P1 sees P3(team=%d,pilotType=%d) | P4 sees P3(team=%d,pilotType=%d) & P3 sees P1(team=%d,pilotType=%d)%n",
                    p2SeesP1.teamId, p2SeesP1.pilotType, p1SeesP3.teamId, p1SeesP3.pilotType,
                    p4SeesP3.teamId, p4SeesP3.pilotType, p3SeesP1.teamId, p3SeesP1.pilotType);

            if (p2SeesP1.teamId != 0 || p2SeesP1.pilotType != WorldSnapshot.PILOT_ALLY_PLAYER) {
                throw new AssertionError("P2 must see P1 as uncontrollable ally player!");
            }
            if (p1SeesP3.teamId != 1 || p1SeesP3.pilotType != WorldSnapshot.PILOT_ENEMY_PLAYER) {
                throw new AssertionError("P1 must see P3 as enemy player!");
            }
            if (p4SeesP3.teamId != 0 || p4SeesP3.pilotType != WorldSnapshot.PILOT_ALLY_PLAYER) {
                throw new AssertionError("P4 must see P3 as uncontrollable ally player!");
            }
            if (p3SeesP1.teamId != 1 || p3SeesP1.pilotType != WorldSnapshot.PILOT_ENEMY_PLAYER) {
                throw new AssertionError("P3 must see P1 as enemy player!");
            }

            TacticalState tacA = new TacticalState();
            tacA.fullAssault = true;
            TacticalState.AssignmentEntry rallyA = new TacticalState.AssignmentEntry();
            rallyA.assignmentTypeOrdinal = (byte) CombatAssignmentType.RALLY_TASK_FORCE.ordinal();
            rallyA.targetKind = TacticalState.TARGET_WAYPOINT;
            rallyA.targetX = 600f;
            rallyA.targetY = -400f;
            tacA.assignments.add(rallyA);

            TacticalState.AssignmentEntry focusA = new TacticalState.AssignmentEntry();
            focusA.assignmentTypeOrdinal = (byte) CombatAssignmentType.ENGAGE.ordinal();
            focusA.targetKind = TacticalState.TARGET_SHIP;
            focusA.targetShipId = a3.controlledShipId;
            focusA.assignedShipIds.add(a1.controlledShipId);
            tacA.assignments.add(focusA);
            p1.sendTacticalSync(a1.battleEpoch, tacA);

            TacticalState tacB = new TacticalState();
            TacticalState.AssignmentEntry defendB = new TacticalState.AssignmentEntry();
            defendB.assignmentTypeOrdinal = (byte) CombatAssignmentType.DEFEND.ordinal();
            defendB.targetKind = TacticalState.TARGET_WAYPOINT;
            defendB.targetX = 300f;
            defendB.targetY = -500f;
            tacB.assignments.add(defendB);
            p3.sendTacticalSync(a3.battleEpoch, tacB);

            boolean hijackBlocked = true;
            boolean p3TeleportRejected = false;
            int p1Projs = 0;
            int p1SnapDrained = 0;
            WorldSnapshot.ShipState startPose = findShip(s1, a1.controlledShipId);
            float p1SimY = startPose.y;

            for (int step = 1; step <= 60; step++) {
                float speed = Math.min(75f, step * 1.5f);
                p1SimY += speed * 0.033f;
                PlayerInputFrame f1 = new PlayerInputFrame();
                f1.seq = step;
                f1.battleEpoch = a1.battleEpoch;
                f1.set(PlayerInputFrame.CMD_ACCELERATE, true);
                f1.set(PlayerInputFrame.CMD_FIRE, true);
                f1.set(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS, true);
                f1.clientShipId = a1.controlledShipId;
                f1.clientX = startPose.x;
                f1.clientY = p1SimY;
                f1.clientVx = 0f;
                f1.clientVy = speed;
                f1.clientFacing = 90f;
                f1.clientAngVel = 0f;
                f1.selectedGroup = 0;
                f1.autofireMask = 0;
                f1.set(PlayerInputFrame.CMD_HAS_AIM, true);
                f1.mouseX = 0f;
                f1.mouseY = 1400f;
                p1.sendInput(f1);

                PlayerInputFrame f2 = new PlayerInputFrame();
                f2.seq = step;
                f2.battleEpoch = a2.battleEpoch;
                if (step == 25) {
                    f2.requestedShipSlot = 2;
                }
                p2.sendInput(f2);

                PlayerInputFrame f3 = new PlayerInputFrame();
                f3.seq = step;
                f3.battleEpoch = a3.battleEpoch;
                f3.set(PlayerInputFrame.CMD_ACCELERATE, true);
                f3.set(PlayerInputFrame.CMD_SHIELD_DESIRED_ON, true);
                f3.set(PlayerInputFrame.CMD_FIRE, true);
                f3.selectedGroup = 0;
                f3.autofireMask = 0;
                f3.clientShipId = a3.controlledShipId;
                f3.set(PlayerInputFrame.CMD_HAS_AIM, true);
                f3.mouseX = 0f;
                f3.mouseY = 1400f;
                if (step == 35) {
                    f3.set(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS, true);
                    f3.clientShipId = a3.controlledShipId;
                    f3.clientX = 2800f;
                    f3.clientY = 2800f;
                    f3.clientVx = 0f;
                    f3.clientVy = 0f;
                    f3.clientFacing = 90f;
                }
                p3.sendInput(f3);

                Thread.sleep(33L);
                p1Projs += p1.drainProjEvents().size();
                p1SnapDrained += p1.drainSnapshots().size();

                for (WorldSnapshot snap3 : p3.drainSnapshots()) {
                    if (snap3.forcePositionReset) {
                        p3TeleportRejected = true;
                    }
                }

                WorldSnapshot c2 = p2.getLatestSnapshot();
                if (step > 28 && c2 != null && c2.controlledShipId != a2.roster.ownedSlot(a2.playerId, 2).shipId) {
                    hijackBlocked = false;
                }
            }

            WorldSnapshot endP1 = p1.getLatestSnapshot();
            WorldSnapshot endP2 = p2.getLatestSnapshot();
            WorldSnapshot endP4 = p4.getLatestSnapshot();
            WorldSnapshot.ShipState ship1SemiAuth = findShip(endP1, a1.controlledShipId);

            System.out.printf("  [PASS] Tactical Sync Team A (seen by P2): v=%d assignments=%d fullAssault=%s%n",
                    endP2.teamTactical.version, endP2.teamTactical.assignments.size(), endP2.teamTactical.fullAssault);
            System.out.printf("  [PASS] Tactical Sync Team B (mirrored seen by P4): v=%d assignments=%d target=(%.0f,%.0f)%n",
                    endP4.teamTactical.version, endP4.teamTactical.assignments.size(),
                    endP4.teamTactical.assignments.isEmpty() ? 0f : endP4.teamTactical.assignments.get(0).targetX,
                    endP4.teamTactical.assignments.isEmpty() ? 0f : endP4.teamTactical.assignments.get(0).targetY);
            System.out.printf("  [PASS] MC Semi-Auth & 20Hz Interp: P1.pos=(%.0f,%.0f) | AntiCheatSetback=%s | 20HzSnaps=%d | RTT=%dms%n",
                    ship1SemiAuth.x, ship1SemiAuth.y, p3TeleportRejected, p1SnapDrained, p1.getRttMs());
            System.out.println("  [PASS] Exclusive Ship Ownership: HijackP1Blocked=" + hijackBlocked + " | ProjSpawns=" + p1Projs);

            if (!hijackBlocked) throw new AssertionError("P2 was allowed to hijack P1's ship!");
            if (endP1.lastProcessedInputSeq < 50) throw new AssertionError("Input ack seq did not advance properly: " + endP1.lastProcessedInputSeq);
            if (Math.abs(ship1SemiAuth.x - startPose.x) > 35f || Math.abs(ship1SemiAuth.y - p1SimY) > 65f) {
                throw new AssertionError("MC semi-authoritative flagship kinematics failed: got (" + ship1SemiAuth.x + "," + ship1SemiAuth.y + ") expected (" + startPose.x + "," + p1SimY + ")");
            }
            if (!p3TeleportRejected) throw new AssertionError("Out-of-bounds movement did not trigger forcePositionReset");
            if (p1SnapDrained < 25) throw new AssertionError("20Hz snapshot queue drained too few snapshots: " + p1SnapDrained);
            if (endP2.teamTactical.version < 1 || endP2.teamTactical.assignments.size() != 2 || !endP2.teamTactical.fullAssault) {
                throw new AssertionError("Team A tactical sync to teammate P2 failed!");
            }
            if (endP4.teamTactical.version < 1 || endP4.teamTactical.assignments.size() != 1) {
                throw new AssertionError("Team B tactical sync to teammate P4 failed!");
            }
            if (Math.abs(endP4.teamTactical.assignments.get(0).targetX - 300f) > 1f
                    || Math.abs(endP4.teamTactical.assignments.get(0).targetY - (-500f)) > 1f) {
                throw new AssertionError("Team B tactical waypoint mirroring mismatch!");
            }
            if (p1Projs == 0) throw new AssertionError("No projectile spawn events observed!");

            p2.drainNotices();
            p4.stop();
            p1.stop();
            p3.stop();

            boolean p2KeptFleet = false;
            boolean p3DisconnectNoticeReceived = false;
            boolean ship2TakenOverByServerAi = false;
            WorldSnapshot.ShipState ship2StartAfterDisconnect = null;
            float ship2AiDisplacement = 0f;

            long discDeadline = System.currentTimeMillis() + 3500L;
            while (System.currentTimeMillis() < discDeadline) {
                for (String notice : p2.drainNotices()) {
                    if (notice.contains("P3") && notice.contains("Server AI")) {
                        p3DisconnectNoticeReceived = true;
                    }
                }
                for (WorldSnapshot s : p2.drainSnapshots()) {
                    if (s.controlledShipId == a2.roster.ownedSlot(a2.playerId, 2).shipId) {
                        p2KeptFleet = true;
                    }
                    WorldSnapshot.ShipState s2St = findShip(s, a3.controlledShipId);
                    if (s2St.pilotType == WorldSnapshot.PILOT_AI && s.teamBCount == 0 && s.battleState == WorldSnapshot.STATE_FIGHTING) {
                        ship2TakenOverByServerAi = true;
                        if (ship2StartAfterDisconnect == null) {
                            ship2StartAfterDisconnect = s2St;
                        } else {
                            float disp = (float) Math.hypot(s2St.x - ship2StartAfterDisconnect.x, s2St.y - ship2StartAfterDisconnect.y);
                            if (disp > ship2AiDisplacement) {
                                ship2AiDisplacement = disp;
                            }
                        }
                    }
                }
                if (p2KeptFleet && p3DisconnectNoticeReceived && ship2TakenOverByServerAi && ship2AiDisplacement > 35f) {
                    break;
                }
                Thread.sleep(40L);
            }

            System.out.printf("  [PASS] Player Disconnect & AI Takeover: P2KeptFleet=%s | Notice=%s | Ship2AI=%s | Ship2AIDisp=%.1f%n",
                    p2KeptFleet, p3DisconnectNoticeReceived, ship2TakenOverByServerAi, ship2AiDisplacement);

            if (!p2KeptFleet) {
                throw new AssertionError("P2 lost its own fleet after host departure");
            }
            if (!p3DisconnectNoticeReceived) {
                throw new AssertionError("Remaining client P2 did not receive P3 disconnect -> Server AI takeover notice!");
            }
            if (!ship2TakenOverByServerAi || ship2AiDisplacement <= 35f) {
                throw new AssertionError("Disconnected P3's Hammerhead was not actively controlled by Server AI! ai="
                        + ship2TakenOverByServerAi + " disp=" + ship2AiDisplacement);
            }

            p3Rejoin = makeClient("127.0.0.1", port, "P3Rejoin");
            field(p3Rejoin, "resumeToken").setLong(p3Rejoin, a3.resumeToken);
            p3Rejoin.start();
            boolean p3ReclaimedShip2 = false;
            long rejoinDeadline = System.currentTimeMillis() + 3000L;
            while (System.currentTimeMillis() < rejoinDeadline) {
                WorldSnapshot s = p2.getLatestSnapshot();
                if (ready(p3Rejoin) && p3Rejoin.getJoinAck().controlledShipId == a3.controlledShipId && s != null) {
                    WorldSnapshot.ShipState s2St = findShip(s, a3.controlledShipId);
                    if (s2St.pilotType == WorldSnapshot.PILOT_ENEMY_PLAYER && "P3".equals(s2St.pilotName)) {
                        p3ReclaimedShip2 = true;
                        break;
                    }
                }
                Thread.sleep(40L);
            }
            System.out.println("  [PASS] Reconnect Takeover from Server AI: P3RejoinReclaimedShip2=" + p3ReclaimedShip2);
            if (!p3ReclaimedShip2) {
                throw new AssertionError("Reconnecting Team B player failed to reclaim Ship 2 from Server AI!");
            }

            int beforeReset = p2.getJoinAck().battleEpoch;
            p2.sendResetRequest();
            long resetDeadline = System.currentTimeMillis() + 4000;
            while (System.currentTimeMillis() < resetDeadline
                    && (p2.getJoinAck().battleEpoch == beforeReset || p3Rejoin.getJoinAck().battleEpoch == beforeReset)) Thread.sleep(10);
            if (p2.getJoinAck().battleEpoch == beforeReset || p3Rejoin.getJoinAck().battleEpoch != p2.getJoinAck().battleEpoch
                    || p2.getJoinAck().controlledShipId != -1 || p3Rejoin.getJoinAck().controlledShipId != -1) throw new AssertionError("Reset ownership");
            p3Rejoin.stop();
            if (p3Rejoin.getJoinAck() != null || p3Rejoin.getLatestSnapshot() != null) throw new AssertionError("Stale connection state");
            p2.stop();

            System.out.println("[PASS] Room, fleet, tactical orders and disconnect checks");
        } finally {
            p1.stop();
            p2.stop();
            p3.stop();
            p4.stop();
            if (p3Rejoin != null) p3Rejoin.stop();
        }

        Thread.sleep(250L);
        runLiveCombatAndOverloadTest(port, epochAtTest2Start);
        Thread.sleep(250L);
        runMovingShieldAndSystemsTest(port);
    }

    private static void runHeadlessReplicaChecks(String clientJarPath) throws Exception {
        var dist = new File(clientJarPath).getAbsoluteFile().getParentFile().getParentFile().getParentFile();
        var shim = new File(dist, "ss-server/lwjgl-headless.jar");
        if (!shim.isFile()) throw new AssertionError("Missing packaged headless LWJGL: " + shim);
        var command = new java.util.ArrayList<String>();
        command.add(new File(System.getProperty("java.home"), "bin/java").toString());
        command.addAll(java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments());
        command.add("-cp");
        command.add(shim.getAbsolutePath() + File.pathSeparator + System.getProperty("java.class.path")
                + File.pathSeparator + new File(dist, "ss-server/ss-server.jar"));
        command.add(SandboxAndE2ETest.class.getName());
        command.add("--replica");
        Process child = new ProcessBuilder(command).inheritIO().start();
        try {
            if (!child.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw new AssertionError("Headless client callback regression");
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor();
        }
    }

    private static void verifyServerMotionAndFire() throws Exception {
        boolean[] flamed = {true}, venting = {false};
        int[] shots = {0};
        java.util.List<Integer> firedGroups = new java.util.ArrayList<>();
        java.util.List<Float> firedAt = new java.util.ArrayList<>();
        var loc = new org.lwjgl.util.vector.Vector2f();
        var velocity = new org.lwjgl.util.vector.Vector2f();
        var target = new org.lwjgl.util.vector.Vector2f(400f, 500f);
        var modes = new com.fs.starfarer.api.loading.WeaponGroupType[]{com.fs.starfarer.api.loading.WeaponGroupType.LINKED};
        var group = apiDouble(com.fs.starfarer.api.combat.WeaponGroupAPI.class, (name, args) -> {
            if (name.equals("getType")) return modes[0];
            if (name.equals("setType")) modes[0] = (com.fs.starfarer.api.loading.WeaponGroupType) args[0];
            return null;
        });
        var engines = apiDouble(com.fs.starfarer.api.combat.ShipEngineControllerAPI.class,
                (name, args) -> name.equals("isFlamedOut") ? flamed[0] : null);
        var flux = apiDouble(com.fs.starfarer.api.combat.FluxTrackerAPI.class,
                (name, args) -> name.equals("isOverloadedOrVenting") ? venting[0] : null);
        var shipType = com.fs.starfarer.api.combat.ShipAPI.class;
        var ship = apiDouble(shipType, (name, args) -> {
            switch (name) {
                case "isAlive": return true;
                case "getHitpoints": return 100f;
                case "getWeaponGroupsCopy": return java.util.List.of(group, group);
                case "getLocation": return loc;
                case "getAcceleration": case "getDeceleration": return 100f;
                case "getVelocity": return velocity;
                case "getMouseTarget": return target;
                case "getFluxTracker": return flux;
                case "getEngineController": return engines;
                case "giveCommand":
                    if (args[0] == com.fs.starfarer.api.combat.ShipCommand.FIRE) {
                        shots[0]++;
                        firedGroups.add((Integer) args[2]);
                        firedAt.add(((org.lwjgl.util.vector.Vector2f) args[1]).x);
                    }
                    break;
                default: break;
            }
            return null;
        });
        var type = Class.forName("ssmp.server.ServerPlayerShipAI");
        var ai = type.getConstructor(shipType, java.util.function.IntFunction.class)
                .newInstance(ship, (java.util.function.IntFunction<com.fs.starfarer.api.combat.ShipAPI>) id -> null);
        var setPose = type.getMethod("setValidatedKinematics", float.class, float.class, float.class, float.class, float.class, float.class);
        var advance = type.getMethod("advance", float.class);
        var input = new PlayerInputFrame();
        input.alternatingMask = 3;
        input.selectedGroup = 1;
        input.clientShipId = 1;
        var clicks = new java.util.ArrayDeque<NetProtocol.FirePress>();
        for (int i = 0; i < 2; i++) {
            NetProtocol.FirePress press = new NetProtocol.FirePress();
            press.shipId = 1;
            press.group = (byte) i;
            press.x = 75f + i;
            clicks.add(press);
        }
        type.getMethod("setHumanInput", PlayerInputFrame.class, shipType, java.util.ArrayDeque.class, java.util.ArrayDeque.class)
                .invoke(ai, input, null, new java.util.ArrayDeque<PlayerInputFrame.ActionPress>(), clicks);
        setPose.invoke(ai, 410f, 0f, 0f, 0f, 0f, 0f);
        advance.invoke(ai, 0.016f);
        if (loc.x != 0 || shots[0] != 1 || modes[0] != com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING) throw new AssertionError("Flameout, firing latch or alternating mode");
        input.alternatingMask = 0;
        flamed[0] = false;
        venting[0] = true;
        setPose.invoke(ai, 410f, 0f, 0f, 0f, 0f, 0f);
        advance.invoke(ai, 0.016f);
        if (!firedGroups.equals(java.util.List.of(0, 1)) || !firedAt.equals(java.util.List.of(75f, 76f))
                || target.x != 400f || target.y != 500f) throw new AssertionError("Queued click context or menu aim changed");
        if (loc.x != 0 || shots[0] != 2 || modes[0] != com.fs.starfarer.api.loading.WeaponGroupType.LINKED) throw new AssertionError("Venting motion or linked mode");
        venting[0] = false;
        advance.invoke(ai, 0.016f);
        if (loc.x != 0) throw new AssertionError("Replayed stale kinematics after vent");
        setPose.invoke(ai, 410f, 0f, 0f, 0f, 0f, 0f);
        advance.invoke(ai, 0.016f);
        if (loc.x != 0 || velocity.x <= 0 || velocity.x > 1.61f) throw new AssertionError("Manual correction must respect acceleration");
        System.out.println("  [PASS] Server motion handoff, one-tick fire and both weapon group modes");
    }

    private static void verifyLockedAim() throws Exception {
        var type = Class.forName("ssmp.server.TargetMotionHistory");
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object history = constructor.newInstance();
        var shipType = com.fs.starfarer.api.combat.ShipAPI.class;
        var vectorType = org.lwjgl.util.vector.Vector2f.class;
        var record = type.getDeclaredMethod("record", int.class, shipType, int.class);
        var translate = type.getDeclaredMethod("translate", vectorType, int.class, int.class, int.class, shipType);
        record.setAccessible(true);
        translate.setAccessible(true);
        var location = new org.lwjgl.util.vector.Vector2f();
        var velocity = new org.lwjgl.util.vector.Vector2f(180f, 0f);
        boolean[] phased = {false};
        var ship = apiDouble(shipType, (name, args) -> {
            switch (name) {
                case "getLocation": return location;
                case "getVelocity": return velocity;
                case "getCollisionRadius": return 32f;
                case "isAlive": return true;
                case "isPhased": return phased[0];
                default: return null;
            }
        });
        for (int tick = 1; tick <= 22; tick++) {
            location.set(tick * 3f, 0f);
            record.invoke(history, tick, ship, 60);
        }
        var aim = new org.lwjgl.util.vector.Vector2f(32f, 0f);
        translate.invoke(history, aim, 10, 23, 60, ship);
        if (aim.x != 68f) throw new AssertionError("Target-relative hull offset lost");
        aim.x = 80f;
        translate.invoke(history, aim, 10, 23, 60, ship);
        if (aim.x != 80f) throw new AssertionError("Free lead changed");
        aim.x = 10f;
        translate.invoke(history, aim, 3, 23, 60, ship);
        if (aim.x != 10f) throw new AssertionError("Old aim accepted");
        phased[0] = true;
        record.invoke(history, 23, ship, 60);
        phased[0] = false;
        location.x = 69f;
        record.invoke(history, 24, ship, 60);
        aim.x = 66f;
        translate.invoke(history, aim, 22, 25, 60, ship);
        if (aim.x != 66f) throw new AssertionError("Aim crossed phase transition");
        location.x = 600f;
        record.invoke(history, 25, ship, 60);
        aim.x = 69f;
        translate.invoke(history, aim, 24, 26, 60, ship);
        if (aim.x != 69f) throw new AssertionError("Aim crossed a teleport");
    }

    private static void verifyOrdnanceFrames() {
        WorldSnapshot source = new WorldSnapshot();
        source.tick = 44;
        source.animationOnly = true;
        source.fighterRosterChanged = true;
        for (int id = 1; id <= 50; id++) {
            WorldSnapshot.ProjectilePose pose = new WorldSnapshot.ProjectilePose();
            pose.projId = id;
            pose.x = 4f;
            pose.y = -7f;
            pose.vx = 800f;
            pose.vy = -10f;
            pose.facing = 340f;
            source.projectilePoses.add(pose);
            source.endedProjectiles.add(id + 50);
        }
        WorldSnapshot.MissileState missile = new WorldSnapshot.MissileState();
        missile.guidanceTarget = -8;
        missile.angularVelocity = -91f;
        missile.flags = WorldSnapshot.MISSILE_GUIDED | WorldSnapshot.MISSILE_THRUST;
        source.missiles.add(missile);
        WorldSnapshot.ProjSpawnEvent spawn = new WorldSnapshot.ProjSpawnEvent();
        spawn.weaponSpecId = "sabot";
        spawn.childSpecId = "sabot_warhead2";
        spawn.inFlight = true;
        spawn.vx = 1200f;
        spawn.shipVx = -20f;
        source.projSpawns.add(spawn);
        int count = 0;
        int ended = 0;
        int launches = 0;
        int guided = 0;
        int cells = 0;
        for (int i = 0; i < 89; i++) {
            WorldSnapshot.ArmorDelta cell = new WorldSnapshot.ArmorDelta();
            cell.cellX = (byte) i;
            source.armorDeltas.add(cell);
        }
        for (WorldSnapshot part : source.splitForTransport()) {
            ByteBuffer wire = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
            NetProtocol.encodeSnapshot(wire, part, 1, -1, null);
            wire.flip();
            if (NetProtocol.readHeader(wire) != NetProtocol.PKT_S2C_SNAPSHOT) throw new AssertionError("Ordnance header");
            WorldSnapshot decoded = NetProtocol.decodeSnapshot(wire);
            if (!decoded.animationOnly || !decoded.fighterRosterChanged) throw new AssertionError("Animation header lost");
            for (WorldSnapshot.ArmorDelta cell : decoded.armorDeltas) {
                if (cell.cellX != cells++) throw new AssertionError("Armor fragment order");
            }
            for (WorldSnapshot.ProjectilePose pose : decoded.projectilePoses) {
                if (pose.projId != ++count || pose.x != -4f || pose.y != 7f || pose.vx != -800f
                        || pose.vy != 10f || pose.facing != 160f) throw new AssertionError("Mirrored shell trajectory");
            }
            for (int id : decoded.endedProjectiles) {
                if (id != ++ended + 50) throw new AssertionError("Retired shell order");
            }
            for (WorldSnapshot.MissileState m : decoded.missiles) {
                guided++;
                if (m.guidanceTarget != -8 || m.angularVelocity != -91f || m.flags != missile.flags)
                    throw new AssertionError("Mirrored guidance");
            }
            for (WorldSnapshot.ProjSpawnEvent p : decoded.projSpawns) {
                launches++;
                if (!p.inFlight || !p.childSpecId.equals(spawn.childSpecId) || !p.weaponSpecId.equals("sabot")
                        || p.vx != -1200f || p.shipVx != 20f) throw new AssertionError("Submunition or inherited velocity");
            }
        }
        if (count != 50 || ended != 50 || launches != 1 || guided != 1 || cells != 89) throw new AssertionError("Incomplete ordnance frames");
    }

    private static void verifySplitTimeline() throws Exception {
        java.util.List<String> rendered = new java.util.ArrayList<>();
        var engine = apiDouble(com.fs.starfarer.api.combat.CombatEngineAPI.class, (name, args) -> {
            if (name.equals("addHitParticle")) {
                if (rendered.isEmpty()) rendered.add("split");
            }
            if (name.equals("spawnExplosion")) rendered.add("impact");
            if (name.equals("spawnProjectile")) rendered.add((String) args[3]);
            return null;
        });
        var weapon = apiDouble(com.fs.starfarer.api.combat.WeaponAPI.class, (name, args) -> name.equals("getId") ? "sabot" : null);
        var ship = apiDouble(com.fs.starfarer.api.combat.ShipAPI.class, (name, args) -> name.equals("getAllWeapons") ? java.util.List.of(weapon) : null);
        var plugin = new ssmp.client.MpCombatClientPlugin();
        field(plugin, "engine").set(plugin, engine);
        @SuppressWarnings("unchecked")
        var ships = (Map<Integer, com.fs.starfarer.api.combat.ShipAPI>) field(plugin, "shipsById").get(plugin);
        ships.put(1, ship);
        WorldSnapshot snap = new WorldSnapshot();
        snap.battleEpoch = 4;
        snap.tick = 6;
        var split = new WorldSnapshot.ExplosionEvent();
        split.kind = WorldSnapshot.EXPLOSION_MIRV_SPLIT;
        split.eventId = 1;
        split.missileId = 3;
        snap.explosions.add(split);
        var child = new WorldSnapshot.ProjSpawnEvent();
        child.projId = 8;
        child.sourceShipId = 1;
        child.childSpecId = "sabot_warhead2";
        child.vx = 1100f;
        child.vy = -250f;
        snap.projSpawns.add(child);
        for (int i = 0; i < 51; i++) {
            var missile = new WorldSnapshot.MissileState();
            missile.missileId = i + 20;
            snap.missiles.add(missile);
        }
        var network = new MpClientNetwork(new MpClientConfig());
        var receive = network.getClass().getDeclaredMethod("handleIncoming", ByteBuffer.class, long.class, long.class);
        receive.setAccessible(true);
        var ack = new NetProtocol.JoinAck();
        ack.battleEpoch = 4;
        ack.tickRate = 120;
        ByteBuffer packet = ByteBuffer.allocate(4096);
        NetProtocol.encodeJoinAck(packet, ack);
        receive.invoke(network, packet.flip(), 1000L, 1_000_000_000L);
        for (int i = 0; i < 19; i++) {
            long time = 1_000_000_000L + i * 50_000_000L;
            for (WorldSnapshot part : snap.splitForTransport()) {
                packet.clear();
                NetProtocol.encodeSnapshot(packet, part, 0, 1, null);
                receive.invoke(network, packet.flip(), time / 1_000_000L, time + (i == 1 ? 8_000_000L : 0));
                if (part.moreParts && network.getLatestSnapshot() != null) throw new AssertionError("Partial roster published");
            }
            if (i == 0 && network.getLatestSnapshot().missiles.size() != 51) throw new AssertionError("Missile roster truncated");
            snap.missiles.clear();
            if (network.getLatestSnapshot().sampleTimeNs != time) throw new AssertionError("120 Hz render time drifted");
            snap.tick += 6;
            snap.explosions.clear();
            snap.projSpawns.clear();
            if (i == 0) {
                var hit = new WorldSnapshot.ExplosionEvent();
                hit.eventId = 2;
                hit.kind = WorldSnapshot.EXPLOSION_MISSILE_HIT;
                snap.explosions.add(hit);
            }
        }
        var drain = network.getClass().getDeclaredMethod("drainBattleUpdate");
        drain.setAccessible(true);
        Object update = drain.invoke(network);
        var snapshots = (java.util.List<?>) field(update, "snapshots").get(update);
        if (snapshots.size() != 16 || ((WorldSnapshot) snapshots.get(0)).tick <= 6) throw new AssertionError("Pose queue fixture");
        @SuppressWarnings("unchecked")
        var events = (java.util.ArrayDeque<Object>) field(plugin, "eventTimeline").get(plugin);
        events.addAll((java.util.List<?>) field(update, "events").get(update));
        var render = plugin.getClass().getDeclaredMethod("advanceCombatTimeline", long.class);
        render.setAccessible(true);
        render.invoke(plugin, 999_999_999L);
        if (!rendered.isEmpty()) throw new AssertionError("Early MIRV flash");
        render.invoke(plugin, 1_000_000_000L);
        render.invoke(plugin, 1_049_999_999L);
        if (!rendered.equals(java.util.List.of("split", "sabot_warhead2"))) throw new AssertionError("Split timeline or orphan warhead: " + rendered);
        render.invoke(plugin, 1_050_000_000L);
        if (!rendered.equals(java.util.List.of("split", "sabot_warhead2", "impact"))) throw new AssertionError("Ordinary impact timing");
        System.out.println("  [PASS] MIRV split at 100 ms and correct orphan warhead without parent");
    }

    private static void verifyMissileLifetime() throws Exception {
        var missileType = com.fs.starfarer.api.combat.MissileAPI.class;
        int[] spawns = {0}, flameouts = {0};
        boolean[] expired = {false};
        var controller = apiDouble(com.fs.starfarer.api.combat.ShipEngineControllerAPI.class, (name, args) -> {
            if (name.equals("forceFlameout")) flameouts[0]++;
            return null;
        });
        var engine = apiDouble(com.fs.starfarer.api.combat.CombatEngineAPI.class, (name, args) -> {
            if (name.equals("isEntityInPlay")) return true;
            if (!name.equals("spawnProjectile")) return null;
            int serial = ++spawns[0];
            return apiDouble(missileType, (method, values) -> {
                if (method.equals("isExpired")) return serial == 1 && expired[0];
                if (method.equals("getVelocity")) return new org.lwjgl.util.vector.Vector2f();
                if (method.equals("getEngineController")) return controller;
                return null;
            });
        });
        var plugin = new ssmp.client.MpCombatClientPlugin();
        field(plugin, "engine").set(plugin, engine);
        var apply = plugin.getClass().getDeclaredMethod("applyMissileFrame", WorldSnapshot.class);
        apply.setAccessible(true);
        var state = new WorldSnapshot.MissileState();
        state.missileId = 19;
        state.weaponSpecId = "sabot";
        var snap = new WorldSnapshot();
        snap.missiles.add(state);
        apply.invoke(plugin, snap);
        expired[0] = true;
        state.flags = WorldSnapshot.MISSILE_FLAMED_OUT;
        apply.invoke(plugin, snap);
        var live = (Map<?, ?>) field(plugin, "missilesById").get(plugin);
        if (spawns[0] != 2 || flameouts[0] != 1 || !live.containsKey(19)) throw new AssertionError("Failed to restore live authoritative missile");
        snap.missiles.clear();
        snap.missilesComplete = false;
        apply.invoke(plugin, snap);
        if (!live.containsKey(19)) throw new AssertionError("Partial roster retired missile");
        snap.missilesComplete = true;
        apply.invoke(plugin, snap);
        if (live.containsKey(19)) throw new AssertionError("Complete roster did not retire missile");
    }

    private static java.lang.reflect.Field field(Object object, String name) throws Exception {
        var f = object.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void sendPacket(java.net.Socket peer, ByteBuffer packet) throws Exception {
        var stream = new java.io.DataOutputStream(peer.getOutputStream());
        stream.writeShort(packet.position());
        stream.write(packet.array(), 0, packet.position());
    }

    private static FleetRoster replicaPair() {
        FleetRoster roster = new FleetRoster();
        roster.ships.add(new FleetRoster.ShipSpecEntry(1, 0, 1, 0, "shrike_Attack", 0f, -1450f));
        roster.ships.add(new FleetRoster.ShipSpecEntry(2, 1, 2, 0, "hammerhead_Balanced", 0f, 1450f));
        return roster;
    }

    private static void publishReplica(java.net.Socket peer, WorldSnapshot snap, int team, int control, boolean join) throws Exception {
        ByteBuffer packet = ByteBuffer.allocate(4096);
        if (join) {
            NetProtocol.JoinAck ack = new NetProtocol.JoinAck();
            ack.roster = replicaPair();
            ack.teamId = (byte) team;
            ack.playerId = 1;
            ack.controlledShipId = control;
            ack.battleEpoch = snap.battleEpoch;
            NetProtocol.encodeJoinAck(packet, ack);
            sendPacket(peer, packet);
            packet.clear();
        }
        NetProtocol.encodeSnapshot(packet, snap, team, control, null);
        sendPacket(peer, packet);
    }

    private static PlayerInputFrame readInput(java.io.DataInputStream wire) throws Exception {
        for (int i = 0; i < 16; i++) {
            ByteBuffer packet = ByteBuffer.wrap(wire.readNBytes(wire.readUnsignedShort()));
            if (NetProtocol.readHeader(packet) == NetProtocol.PKT_C2S_INPUT) return NetProtocol.decodeInput(packet);
        }
        throw new AssertionError("Missing input frame");
    }

    private static void awaitTick(MpClientNetwork network, int tick) throws Exception {
        long end = System.nanoTime() + 2_000_000_000L;
        while (System.nanoTime() < end) {
            WorldSnapshot snap = network.getLatestSnapshot();
            if (snap != null && snap.tick == tick) return;
            Thread.sleep(4);
        }
        throw new AssertionError("Snapshot missing: " + tick);
    }

    private static void verifyLivePanelAndReconnect() throws Exception {
        var settings = apiDouble(com.fs.starfarer.api.SettingsAPI.class, (name, args) -> name.equals("getScreenHeight") ? 900f : null);
        com.fs.starfarer.api.Global.setSettings(settings);
        float[] cr = {-1};
        int[] spawned = {0};
        boolean[] paused = {false}, tactical = {false};
        var group = apiDouble(com.fs.starfarer.api.combat.WeaponGroupAPI.class, (name, args) -> null);
        var ui = apiDouble(com.fs.starfarer.api.combat.CombatUIAPI.class, (name, args) -> name.equals("isShowingCommandUI") ? tactical[0] : null);
        var view = apiDouble(com.fs.starfarer.api.combat.ViewportAPI.class, (name, args) ->
                name.startsWith("convertScreen") ? ((Float) args[0]) + 100f : null);
        var oldShot = apiDouble(com.fs.starfarer.api.combat.DamagingProjectileAPI.class, (name, args) -> null);
        var leftover = new java.util.ArrayList<>(java.util.List.of(oldShot));
        var loc = new org.lwjgl.util.vector.Vector2f();
        var vel = new org.lwjgl.util.vector.Vector2f();
        var engines = apiDouble(com.fs.starfarer.api.combat.ShipEngineControllerAPI.class, (name, args) -> null);
        var flux = apiDouble(com.fs.starfarer.api.combat.FluxTrackerAPI.class, (name, args) -> null);
        var ship = apiDouble(com.fs.starfarer.api.combat.ShipAPI.class, (name, args) -> {
            switch (name) {
                case "getLocation": return loc;
                case "getVelocity": return vel;
                case "getFluxTracker": return flux;
                case "getEngineController": return engines;
                case "isAlive": return true;
                case "getHitpoints": return 100f;
                case "getAllWeapons": return java.util.List.of();
                case "getWeaponGroupsCopy": return java.util.List.of(group);
                case "getSelectedGroupAPI": return group;
                case "getMouseTarget": return new org.lwjgl.util.vector.Vector2f(80f, 90f);
                case "setCurrentCR": cr[0] = (Float) args[0]; break;
                default: break;
            }
            return null;
        });
        var manager = apiDouble(com.fs.starfarer.api.combat.CombatFleetManagerAPI.class, (name, args) -> {
            if ("spawnShipOrWing".equals(name)) { spawned[0]++; return ship; }
            return null;
        });
        var timeMult = new com.fs.starfarer.api.combat.MutableStat(1);
        var engine = apiDouble(com.fs.starfarer.api.combat.CombatEngineAPI.class, (name, args) -> {
            switch (name) {
                case "getFleetManager": return manager;
                case "getMissiles": case "getShips": return java.util.List.of();
                case "getProjectiles": return leftover;
                case "getCombatUI": return ui;
                case "getViewport": return view;
                case "removeEntity": if (args[0] == oldShot) leftover.clear(); break;
                case "getTimeMult": return timeMult;
                case "isPaused": return paused[0];
                case "setPaused": paused[0] = (Boolean) args[0]; break;
                default: break;
            }
            return null;
        });
        var plugin = new ssmp.client.MpCombatClientPlugin();
        var config = new MpClientConfig();
        var overlay = new ssmp.client.ServerConnectOverlay(config);
        field(plugin, "engine").set(plugin, engine);
        field(plugin, "connectOverlay").set(plugin, overlay);
        plugin.advance(0.016f, java.util.List.of());
        if (!paused[0]) throw new AssertionError("Offline panel did not pause");
        WorldSnapshot snap = new WorldSnapshot();
        snap.battleEpoch = 1;
        snap.battleState = WorldSnapshot.STATE_FIGHTING;
        WorldSnapshot.ShipState state = new WorldSnapshot.ShipState();
        state.shipId = 1;
        state.flags = WorldSnapshot.SHIP_ALIVE;
        state.hp = 100;
        state.currentCR = 0.55f;
        snap.ships.add(state);
        try (var listener = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            listener.setSoTimeout(4000);
            var network = makeClient("127.0.0.1", listener.getLocalPort(), "Replica");
            var attach = network.getClass().getDeclaredMethod("attachPresentation");
            attach.setAccessible(true);
            attach.invoke(network);
            field(plugin, "network").set(plugin, network);
            field(plugin, "connectAttempted").setBoolean(plugin, true);
            network.start();
            try {
                try (var first = listener.accept()) {
                    first.setSoTimeout(3000);
                    snap.tick++;
                    var welcome = new NetProtocol.JoinAck();
                    welcome.battleEpoch = 1;
                    welcome.controlledShipId = 1;
                    welcome.roster = replicaPair();
                    var packet = ByteBuffer.allocate(96);
                    NetProtocol.encodeJoinAck(packet, welcome);
                    sendPacket(first, packet);
                    long deadline = System.nanoTime() + 2_000_000_000L;
                    while (network.getJoinAck() == null && System.nanoTime() < deadline) Thread.sleep(2);
                    overlay.hide();
                    plugin.advance(0.016f, java.util.List.of());
                    var wire = new java.io.DataInputStream(first.getInputStream());
                    PlayerInputFrame initial = readInput(wire);
                    if (initial.clientShipId != -1 || initial.has(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS) || !leftover.isEmpty()) {
                        throw new AssertionError("Uninitialized flagship pose or stale ballistic projectile");
                    }
                    publishReplica(first, snap, 0, 1, false);
                    awaitTick(network, snap.tick);
                    overlay.hide();
                    plugin.advance(0.016f, java.util.List.of());
                    var tap = apiDouble(com.fs.starfarer.api.input.InputEventAPI.class, (name, args) -> {
                        if (name.equals("isLMBDownEvent") || name.equals("isMouseDownEvent")) return true;
                        if (name.equals("getX")) return 200;
                        return null;
                    });
                    plugin.processInputPreCoreControls(0.016f, java.util.List.of(tap));
                    Thread.sleep(18);
                    plugin.advance(0.016f, java.util.List.of());
                    boolean fired = false;
                    for (int i = 0; i < 8 && !fired; i++) {
                        var sample = readInput(wire);
                        if (!sample.firePresses.isEmpty()) {
                            var press = sample.firePresses.get(0);
                            fired = press.shipId == 1 && press.group == 0 && press.x == 300f && press.y == 100f;
                        }
                    }
                    if (!fired) throw new AssertionError("Click lost between input samples");
                    tactical[0] = true;
                    plugin.processInputPreCoreControls(0.016f, java.util.List.of(tap));
                    field(plugin, "lastInputSendNs").setLong(plugin, 0);
                    plugin.advance(0.016f, java.util.List.of());
                    var menu = readInput(wire);
                    if (!menu.firePresses.isEmpty() || menu.has(PlayerInputFrame.CMD_FIRE) || menu.has(PlayerInputFrame.CMD_HAS_AIM)) throw new AssertionError("Tactical click reached combat");
                    tactical[0] = false;
                    var toggle = plugin.getClass().getDeclaredMethod("toggleConnectionPanel");
                    toggle.setAccessible(true);
                    toggle.invoke(plugin);
                    snap.tick++;
                    state.currentCR = 0.31f;
                    publishReplica(first, snap, 0, 1, false);
                    awaitTick(network, snap.tick);
                    plugin.advance(0.016f, java.util.List.of());
                    if (!overlay.isVisible() || paused[0] || cr[0] != state.currentCR) throw new AssertionError("Live panel stalled snapshots");
                }
                long end = System.nanoTime() + 2_000_000_000L;
                while (network.getJoinAck() != null && System.nanoTime() < end) Thread.sleep(4);
                if (network.getJoinAck() != null || network.getLatestSnapshot() != null) throw new AssertionError("Disconnected state leaked");
                try (var second = listener.accept()) {
                    snap.tick++;
                    state.shipId = 2;
                    state.x = 177;
                    publishReplica(second, snap, 1, 2, true);
                    awaitTick(network, snap.tick);
                    plugin.advance(0.016f, java.util.List.of());
                    if (field(plugin, "myTeamId").getByte(plugin) != 1 || spawned[0] != 4 || loc.x != -177f) throw new AssertionError("Same-epoch mirrored scene did not rebuild");
                    snap.tick++;
                    publishReplica(second, snap, 1, -1, false);
                    awaitTick(network, snap.tick);
                    plugin.advance(0.016f, java.util.List.of());
                    if (field(plugin, "myControlledShipId").getInt(plugin) != -1) throw new AssertionError("Client retained dead flagship");
                    field(network, "lastPluginHeartbeatMs").setLong(network, System.currentTimeMillis() - 20_000L);
                    long timeout = System.nanoTime() + 3_000_000_000L;
                    boolean idle = false;
                    while (!idle && System.nanoTime() < timeout) {
                        synchronized (network) { idle = field(network, "ioThread").get(network) == null; }
                        if (!idle) Thread.sleep(5L);
                    }
                    if (!idle) throw new AssertionError("Abandoned plugin kept its network worker");
                    network.notifyPluginAlive();
                    try (var resumed = listener.accept()) {
                        snap.tick++;
                        publishReplica(resumed, snap, 1, -1, true);
                        awaitTick(network, snap.tick);
                    }
                }
            } finally {
                network.stop();
            }
        }
        System.out.println("  [PASS] F10 offline pause and live snapshot consumption, quick click, reconnect mirror and spectator control");
    }

    private static <T> T apiDouble(Class<T> type, java.util.function.BiFunction<String, Object[], Object> body) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    Object value = body.apply(method.getName(), args);
                    if (value != null) return value;
                    Class<?> result = method.getReturnType();
                    if (result == boolean.class) return false;
                    if (result == float.class) return 0f;
                    if (result == int.class) return 0;
                    return null;
                }));
    }

    private static void verifyReplicaCallbacks() throws Exception {
        int[] flameStarts = {0}, ventStarts = {0}, retries = {0}, fireBlocks = {0};
        boolean[] disabled = {false};
        float[] currentCR = {-1f};
        var engines = apiDouble(com.fs.starfarer.api.combat.ShipEngineControllerAPI.class, (name, args) -> {
            if (name.equals("forceFlameout")) flameStarts[0]++;
            if (name.equals("isFlamedOut")) return flameStarts[0] > 0;
            return null;
        });
        var flux = apiDouble(com.fs.starfarer.api.combat.FluxTrackerAPI.class, (name, args) -> {
            if (name.equals("ventFlux")) ventStarts[0]++;
            return null;
        });
        var weapon = apiDouble(com.fs.starfarer.api.combat.WeaponAPI.class, (name, args) -> {
            if (name.equals("disable")) disabled[0] = true;
            if (name.equals("repair")) disabled[0] = false;
            if (name.equals("isDisabled")) return disabled[0];
            if (name.equals("setForceNoFireOneFrame")) fireBlocks[0]++;
            return null;
        });
        var system = apiDouble(com.fs.starfarer.api.combat.ShipSystemAPI.class, (name, args) -> null);
        var ship = apiDouble(com.fs.starfarer.api.combat.ShipAPI.class, (name, args) -> {
            switch (name) {
                case "getEngineController": return engines;
                case "getFluxTracker": return flux;
                case "getSystem": return system;
                case "getAllWeapons": return java.util.List.of(weapon);
                case "setCurrentCR": currentCR[0] = (Float) args[0]; break;
                case "useSystem": retries[0]++; break;
                default: break;
            }
            return null;
        });
        var plugin = new ssmp.client.MpCombatClientPlugin();
        var ships = plugin.getClass().getDeclaredField("shipsById");
        ships.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Integer, com.fs.starfarer.api.combat.ShipAPI> replicas = (Map<Integer, com.fs.starfarer.api.combat.ShipAPI>) ships.get(plugin);
        replicas.put(2, ship);
        var ingest = plugin.getClass().getDeclaredMethod("ingestSnapshot", WorldSnapshot.class);
        ingest.setAccessible(true);
        var present = plugin.getClass().getDeclaredMethod("advanceCombatTimeline", long.class);
        present.setAccessible(true);
        WorldSnapshot snap = new WorldSnapshot();
        WorldSnapshot.ShipState st = new WorldSnapshot.ShipState();
        st.shipId = 2;
        st.hp = 50;
        st.currentCR = 0.42f;
        st.flags = (byte) (WorldSnapshot.SHIP_ALIVE | WorldSnapshot.SHIP_FLAMED_OUT
                | WorldSnapshot.SHIP_VENTING | WorldSnapshot.SHIP_SYSTEM_ACTIVE);
        st.systemState = (byte) com.fs.starfarer.api.combat.ShipSystemAPI.SystemState.IDLE.ordinal();
        WorldSnapshot.WeaponState ws = new WorldSnapshot.WeaponState();
        ws.flags = WorldSnapshot.WPN_DISABLED;
        st.weapons.add(ws);
        snap.ships.add(st);
        ingest.invoke(plugin, snap);
        present.invoke(plugin, snap.sampleTimeNs);
        snap.tick++;
        st.systemState = (byte) com.fs.starfarer.api.combat.ShipSystemAPI.SystemState.IN.ordinal();
        ingest.invoke(plugin, snap);
        present.invoke(plugin, snap.sampleTimeNs);
        if (flameStarts[0] != 1 || ventStarts[0] != 1 || !disabled[0] || fireBlocks[0] != 2
                || retries[0] != 1 || currentCR[0] != st.currentCR) throw new AssertionError("Replica status application or retry");
        ws.flags = 0;
        st.flags = WorldSnapshot.SHIP_ALIVE;
        snap.tick++;
        ingest.invoke(plugin, snap);
        present.invoke(plugin, snap.sampleTimeNs);
        if (disabled[0]) throw new AssertionError("Weapon never recovered");
        st.flags |= WorldSnapshot.SHIP_VENTING;
        snap.tick++;
        ingest.invoke(plugin, snap);
        present.invoke(plugin, snap.sampleTimeNs);
        if (ventStarts[0] != 2) throw new AssertionError("Next vent suppressed");
        System.out.println("  [PASS] Client replica callbacks for EMP, CR, system retry and one vent per interval");
    }

    private static void verifyProtocolAndFraming() throws Exception {
        TcpFrameQueue queue = new TcpFrameQueue();
        byte[] a = new byte[317], b = new byte[11];
        Arrays.fill(a, (byte) 47);
        Arrays.fill(b, (byte) 88);
        queue.add(ByteBuffer.wrap(a));
        queue.add(ByteBuffer.wrap(b));
        ByteBuffer output = ByteBuffer.allocate(a.length + b.length + 4);
        WritableByteChannel slow = new WritableByteChannel() {
            int count;
            public int write(ByteBuffer src) {
                if ((++count % 3) == 0) return 0;
                int n = Math.min(3, src.remaining());
                for (int i = 0; i < n; i++) output.put(src.get());
                return n;
            }
            public boolean isOpen() { return true; }
            public void close() {}
        };
        for (int i = 0; !queue.isEmpty() && i < 512; i++) queue.flush(slow);
        output.flip();
        for (byte[] expected : new byte[][] {a, b}) {
            if (output.getShort() != expected.length) throw new AssertionError("Frame boundary");
            for (byte v : expected) if (output.get() != v) throw new AssertionError("Frame payload");
        }
        if (output.hasRemaining() || !queue.isEmpty()) throw new AssertionError("Queue did not drain");

        ByteBuffer buf = ByteBuffer.allocate(NetProtocol.MAX_PACKET_SIZE);
        PlayerInputFrame f = new PlayerInputFrame();
        f.alternatingMask = (byte) 0x85;
        f.clientShipId = 17;
        f.battleEpoch = 3;
        f.set(PlayerInputFrame.CMD_HAS_AIM, true);
        var press = new NetProtocol.FirePress();
        press.group = 4;
        press.x = -280f;
        press.y = 710f;
        f.firePresses.add(press);
        f.set(PlayerInputFrame.CMD_FIRE, true);
        f.set(PlayerInputFrame.CMD_VENT_FLUX, true);
        f.set(PlayerInputFrame.CMD_USE_SYSTEM, true);
        f.targetShipId = 101;
        f.action = new PlayerInputFrame.ActionPress(f.cmdMask & PlayerInputFrame.ACTION_MASK, 3, 17, 42, 18f, -75f);
        NetProtocol.encodeInput(buf, f);
        buf.flip();
        NetProtocol.readHeader(buf);
        PlayerInputFrame decoded = NetProtocol.decodeInput(buf);
        if (decoded.alternatingMask != f.alternatingMask || decoded.cmdMask != f.cmdMask || buf.hasRemaining()) throw new AssertionError("Input actions");
        if (decoded.action == null || decoded.action.targetShipId != 42 || decoded.targetShipId != 101
                || decoded.action.x != 18f || decoded.action.y != -75f || decoded.action.shipId != 17
                || decoded.action.battleEpoch != 3) throw new AssertionError("System activation context");
        var restored = decoded.firePresses.get(0);
        if (restored.shipId != 17 || restored.battleEpoch != 3 || restored.group != 4 || restored.x != -280f || restored.y != 710f) {
            throw new AssertionError("Point fire context");
        }
        WorldSnapshot snap = new WorldSnapshot();
        snap.missilesComplete = false;
        WorldSnapshot.ShipState ship = new WorldSnapshot.ShipState();
        ship.shipId = 17;
        ship.systemTargetId = 42;
        ship.systemActiveProgress = .75f;
        ship.engineDamage = new byte[] { 0x18, 1 };
        ship.currentCR = 0.375f;
        ship.carrierId = 3;
        ship.fighterVariant = "broadsword_Fighter";
        ship.cloakState = 2;
        ship.cloakEffect = 0.42f;
        ship.cloakCooldown = 1.75f;
        ship.flags = (byte) (WorldSnapshot.SHIP_FLAMED_OUT | WorldSnapshot.SHIP_VENTING);
        WorldSnapshot.WeaponState weapon = new WorldSnapshot.WeaponState();
        weapon.flags = WorldSnapshot.WPN_DISABLED;
        weapon.cooldownRemaining = 2.5f;
        weapon.intercepts = java.util.List.of(new WorldSnapshot.BeamContact(1, 23f, -41f));
        ship.weapons.add(weapon);
        snap.ships.add(ship);
        WorldSnapshot.ArmorDelta armor = new WorldSnapshot.ArmorDelta();
        armor.shipId = 70000;
        snap.armorDeltas.add(armor);
        buf.clear();
        NetProtocol.encodeSnapshot(buf, snap, 1, -1, null);
        int exact = buf.position();
        buf.flip();
        NetProtocol.readHeader(buf);
        WorldSnapshot replica = NetProtocol.decodeSnapshot(buf);
        if (replica.missilesComplete || replica.controlledShipId != -1 || replica.ships.get(0).flags != ship.flags
                || replica.ships.get(0).carrierId != 3 || !ship.fighterVariant.equals(replica.ships.get(0).fighterVariant)
                || replica.ships.get(0).cloakState != 2 || replica.ships.get(0).cloakEffect != ship.cloakEffect
                || replica.ships.get(0).cloakCooldown != ship.cloakCooldown
                || replica.ships.get(0).currentCR != ship.currentCR || replica.ships.get(0).weapons.get(0).flags != weapon.flags
                || replica.armorDeltas.get(0).shipId != armor.shipId || buf.hasRemaining()) throw new AssertionError("Snapshot fields");
        var mirrored = replica.ships.get(0);
        var ray = mirrored.weapons.get(0).intercepts.get(0);
        if (mirrored.systemTargetId != 42 || mirrored.systemActiveProgress != .75f
                || !java.util.Arrays.equals(mirrored.engineDamage, ship.engineDamage)
                || ray.ray != 1 || ray.x != -23f || ray.y != 41f || mirrored.weapons.get(0).cooldownRemaining != 0f) {
            throw new AssertionError("Spectator combat state");
        }
        buf.clear();
        NetProtocol.encodeSnapshot(buf, snap, 0, 17, null);
        if (buf.position() != exact + Float.BYTES) throw new AssertionError("Owner cooldown wire size");
        buf.flip();
        NetProtocol.readHeader(buf);
        if (NetProtocol.decodeSnapshot(buf).ships.get(0).weapons.get(0).cooldownRemaining != 2.5f) throw new AssertionError("Flagship cooldown");
        ByteBuffer shortBuffer = ByteBuffer.allocate(exact - 1);
        try {
            NetProtocol.encodeSnapshot(shortBuffer, snap, 0, -1, null);
            throw new AssertionError("Missing capacity guard");
        } catch (IllegalArgumentException expected) {
            if (shortBuffer.position() != 0) throw new AssertionError("Partial snapshot");
        }
        NetProtocol.encodeSnapshot(ByteBuffer.allocate(exact), snap, 0, -1, null);
        try {
            NetProtocol.decodeInput(ByteBuffer.allocate(0));
            throw new AssertionError("Empty input accepted");
        } catch (java.nio.BufferUnderflowException expected) {}
        System.out.println("  [PASS] Partial writes, frame boundaries, capacity, armor IDs, mode mask, vent, EMP and CR");
    }

    private static void runLiveCombatAndOverloadTest(int port, int prevBattleEpoch) throws Exception {
        System.out.println("=== [TEST 3] Auto-Reset After All Players Leave + Live Damage, Overload & Sabot MIRV Split Verification ===");
        MpClientNetwork pA = makeClient("127.0.0.1", port, "CombatA");
        MpClientNetwork pB = makeClient("127.0.0.1", port, "CombatB");
        pA.start();
        Thread.sleep(150L);
        pB.start();

        try {
            startRoom(new MpClientNetwork[]{pA, pB}, new int[]{0, 1});
            long deadline = System.currentTimeMillis() + 8000L;
            while (System.currentTimeMillis() < deadline) {
                if (ready(pA) && ready(pB)) break;
                Thread.sleep(50L);
            }
            if (!ready(pA) || !ready(pB)) {
                throw new AssertionError("TEST 3 client handshake timed out");
            }

            WorldSnapshot startSnapA = pA.getLatestSnapshot();
            WorldSnapshot startSnapB = pB.getLatestSnapshot();
            System.out.printf("  [PASS] Auto-Reset on All Players Leave: prevEpoch=%d -> newEpoch=%d (autoReset=%s)%n",
                    prevBattleEpoch, startSnapA.battleEpoch, startSnapA.battleEpoch > prevBattleEpoch);
            if (startSnapA.battleEpoch <= prevBattleEpoch || startSnapB.battleEpoch != startSnapA.battleEpoch) {
                throw new AssertionError("Server did not automatically reset battle when all players left at end of TEST 2! prevEpoch="
                        + prevBattleEpoch + " curEpoch=" + startSnapA.battleEpoch);
            }

            int epoch = startSnapA.battleEpoch;
            int shipAId = startSnapA.controlledShipId;
            int shipBId = startSnapB.controlledShipId;
            pA.drainDamageEvents();
            pA.drainExplosionEvents();
            pA.drainProjEvents();
            pB.drainDamageEvents();
            pB.drainExplosionEvents();

            float aX = 0f;
            float aY = -1450f;
            float bMirrorX = 0f;
            float bMirrorY = -1400f;
            int seq = 0;
            int dmgEventsTotal = 0;
            int shieldDmgEvents = 0;
            int armorHullDmgEvents = 0;
            float maxSingleDmgEvent = 0f;
            boolean enemyOverloaded = false;
            int explosionCount = 0;
            int mirvSplitCount = 0;
            int sabotChildren = 0;
            float maxMissileSpeed = 0f;
            float maxMissileDisplacement = 0f;
            Map<Integer, float[]> missileStarts = new HashMap<Integer, float[]>();
            Set<Integer> missileWeaponKeys = new HashSet<Integer>();
            Set<Integer> projWeaponKeys = new HashSet<Integer>();
            int launchPhaseTicks = 0;

            long testEnd = System.currentTimeMillis() + 18000L;
            while (System.currentTimeMillis() < testEnd) {
                seq++;
                if (bMirrorY < -400f) {
                    bMirrorY = Math.min(-400f, bMirrorY + 13f);
                }
                float sep = (-bMirrorY) - aY;
                boolean inMissileWindow = (sep <= 1150f && launchPhaseTicks < 35);
                if (inMissileWindow) {
                    launchPhaseTicks++;
                }
                if (!inMissileWindow && aY < -250f) {
                    aY = Math.min(-250f, aY + 13f);
                }

                boolean wantFire = (sep <= 1200f && Math.abs(aX - (-bMirrorX)) <= 120f);
                byte selGroup = inMissileWindow ? (byte) 1 : (byte) 0;
                byte autoMask = (byte) ((1 << 0) | (1 << 2) | (1 << 3));
                boolean useSys = (sep <= 850f && launchPhaseTicks >= 35 && !inMissileWindow);
                float aVy = (!inMissileWindow && aY < -250f) ? 300f : 0f;
                float bVy = (bMirrorY < -400f) ? 300f : 0f;
                PlayerInputFrame inA = makeKinematicInput(seq, epoch, shipAId, aX, aY, 0f, aVy, 90f,
                        wantFire, false, false, selGroup, autoMask, -bMirrorX, -bMirrorY, shipBId);
                if (useSys) {
                    inA.set(PlayerInputFrame.CMD_USE_SYSTEM, true);
                }
                pA.sendInput(inA);

                PlayerInputFrame inB = makeKinematicInput(seq, epoch, shipBId, bMirrorX, bMirrorY, 0f, bVy, 90f,
                        false, true, true, (byte) 0, (byte) 0, 0f, 500f, shipAId);
                pB.sendInput(inB);

                Thread.sleep(40L);

                for (WorldSnapshot.DamageEvent ev : pA.drainDamageEvents()) {
                    if (ev.targetShipId == shipBId) {
                        dmgEventsTotal++;
                        if (ev.hitType == WorldSnapshot.DMG_SHIELD) {
                            shieldDmgEvents++;
                        } else if (ev.hitType == WorldSnapshot.DMG_ARMOR || ev.hitType == WorldSnapshot.DMG_HULL) {
                            armorHullDmgEvents++;
                        }
                        if (!Float.isFinite(ev.amount) || ev.amount > maxSingleDmgEvent) {
                            maxSingleDmgEvent = ev.amount;
                        }
                    }
                }
                for (WorldSnapshot.ExplosionEvent ex : pA.drainExplosionEvents()) {
                    explosionCount++;
                    if (ex.kind == WorldSnapshot.EXPLOSION_MIRV_SPLIT && ex.missileId > 0) {
                        mirvSplitCount++;
                    }
                }
                for (WorldSnapshot.ProjSpawnEvent pe : pA.drainProjEvents()) {
                    if (!pe.childSpecId.isEmpty()) {
                        if ("sabot_warhead2".equals(pe.childSpecId)) sabotChildren++;
                        continue;
                    }
                    projWeaponKeys.add((pe.sourceShipId << 8) | (pe.weaponIndex & 0xFF));
                }

                for (WorldSnapshot snap : pA.drainSnapshots()) {
                    for (WorldSnapshot.MissileState ms : snap.missiles) {
                        if (ms.sourceShipId > 0) {
                            missileWeaponKeys.add((ms.sourceShipId << 8) | (ms.weaponIndex & 0xFF));
                        }
                        if (ms.sourceShipId != shipAId) continue;
                        float[] start = missileStarts.get(ms.missileId);
                        if (start == null) {
                            missileStarts.put(ms.missileId, new float[] { ms.x, ms.y });
                        } else {
                            float disp = (float) Math.hypot(ms.x - start[0], ms.y - start[1]);
                            if (disp > maxMissileDisplacement) maxMissileDisplacement = disp;
                        }
                        float spd = (float) Math.hypot(ms.vx, ms.vy);
                        if (spd > maxMissileSpeed) maxMissileSpeed = spd;
                    }
                    for (WorldSnapshot.ShipState st : snap.ships) {
                        if (st.shipId == shipBId && (st.flags & WorldSnapshot.SHIP_OVERLOADED) != 0) {
                            enemyOverloaded = true;
                        }
                    }
                }

                if (enemyOverloaded && armorHullDmgEvents > 0 && explosionCount > 0 && mirvSplitCount >= 2
                        && dmgEventsTotal > 0 && maxMissileSpeed > 130f && maxMissileDisplacement > 150f) {
                    break;
                }
            }

            WorldSnapshot endA = pA.getLatestSnapshot();
            WorldSnapshot.ShipState targetEnd = findShip(endA, shipBId);
            int bogusMissileProjSpawns = 0;
            for (Integer k : projWeaponKeys) {
                if (missileWeaponKeys.contains(k)) {
                    bogusMissileProjSpawns++;
                }
            }

            System.out.printf("  [PASS] Live Combat Damage: dmgEvents=%d shieldDmgEvents=%d armorHullDmgEvents=%d maxHit=%.1f enemyFlux=%.0f/%.0f enemyOverloaded=%s%n",
                    dmgEventsTotal, shieldDmgEvents, armorHullDmgEvents, maxSingleDmgEvent, targetEnd.currFlux, targetEnd.maxFlux, enemyOverloaded);
            System.out.printf("  [PASS] Sabot Missile Sync: uniqueMissiles=%d maxSpeed=%.1f maxDisp=%.1f explosions=%d mirvSplits=%d bogusMissileProjs=%d%n",
                    missileStarts.size(), maxMissileSpeed, maxMissileDisplacement, explosionCount, mirvSplitCount, bogusMissileProjSpawns);

            if (dmgEventsTotal == 0 || shieldDmgEvents == 0 || armorHullDmgEvents == 0) {
                throw new AssertionError("Expected live damage, shield damage, and post-overload armor/hull damage events, got total="
                        + dmgEventsTotal + " shield=" + shieldDmgEvents + " armorHull=" + armorHullDmgEvents);
            }
            if (!Float.isFinite(maxSingleDmgEvent) || maxSingleDmgEvent <= 0f || maxSingleDmgEvent > 15000f) {
                throw new AssertionError("Suspicious single DamageEvent amount: " + maxSingleDmgEvent);
            }
            if (!enemyOverloaded) {
                throw new AssertionError("Enemy Hammerhead failed to reach OVERLOADED state (flux=" + targetEnd.currFlux + "/" + targetEnd.maxFlux + ")");
            }
            if (missileStarts.isEmpty()) {
                throw new AssertionError("No Sabot missiles spawned from P1 Shrike!");
            }
            if (maxMissileSpeed <= 130f) {
                throw new AssertionError("Sabot missile failed to move cleanly (maxSpeed=" + maxMissileSpeed + ")");
            }
            if (maxMissileDisplacement <= 150f) {
                throw new AssertionError("Sabot missile failed to track/move (maxDisp=" + maxMissileDisplacement + ")");
            }
            if (explosionCount == 0) {
                throw new AssertionError("No missile explosion events received!");
            }
            if (mirvSplitCount < 2) {
                throw new AssertionError("Expected >=2 EXPLOSION_MIRV_SPLIT events from Shrike Sabot carriers, got " + mirvSplitCount);
            }
            if (sabotChildren == 0) throw new AssertionError("Missing authoritative Sabot warhead specs");
            if (bogusMissileProjSpawns > 0) {
                throw new AssertionError("Server emitted bogus ProjSpawnEvent(s) for missile weapons (submunition leak)! count=" + bogusMissileProjSpawns);
            }

            System.out.println("[PASS] Combat damage, overload, missiles and explosions");
        } finally {
            pA.stop();
            pB.stop();
        }
    }

    private static void runMovingShieldAndSystemsTest(int port) throws Exception {
        System.out.println("[TEST 4] Moving shields, omni-shield deployment, ship systems and destroyed ships");
        MpClientNetwork pA = makeClient("127.0.0.1", port, "SysA");
        MpClientNetwork pB = makeClient("127.0.0.1", port, "SysB");
        pA.start();
        Thread.sleep(150L);
        pB.start();

        try {
            startRoom(new MpClientNetwork[]{pA, pB}, new int[]{0, 1});
            long deadline = System.currentTimeMillis() + 8000L;
            while (System.currentTimeMillis() < deadline) {
                if (ready(pA) && ready(pB)) break;
                Thread.sleep(50L);
            }
            if (!ready(pA) || !ready(pB)) {
                throw new AssertionError("TEST 4 client handshake timed out");
            }

            WorldSnapshot startSnapA = pA.getLatestSnapshot();
            WorldSnapshot startSnapB = pB.getLatestSnapshot();
            int epoch = startSnapA.battleEpoch;
            int shipAId = startSnapA.controlledShipId;
            int shipBId = startSnapB.controlledShipId;
            if (!"shrike_Attack".equals(pA.getJoinAck().roster.getByShipId(shipAId).variantId)
                    || !"hammerhead_Balanced".equals(pB.getJoinAck().roster.getByShipId(shipBId).variantId)) {
                throw new AssertionError("Unexpected deployed flagships " + shipAId + " vs " + shipBId);
            }

            pA.drainDamageEvents();
            pB.drainDamageEvents();
            pA.drainSnapshots();
            pB.drainSnapshots();

            float aX = 0f;
            float aY = -1450f;
            float bMirrorX = 0f;
            float bMirrorY = -1400f;
            int seqA = 1;
            int seqB = 1;
            int hhShieldHits = 0;
            int hhArmorOrHullHitsWhileShielded = 0;
            int microburnActiveSnaps = 0;
            int ammoFeedActiveSnaps = 0;
            int shrikeOmniShieldOnSnaps = 0;
            float shrikeMaxOmniShieldArc = 0f;
            boolean hhShieldWasEverOn = false;
            float hhMinHpWhileShielded = Float.MAX_VALUE;
            float hhMaxHp = 5000f;

            long combatDeadline = System.currentTimeMillis() + 12000L;
            while (System.currentTimeMillis() < combatDeadline) {
                seqA++;
                seqB++;
                if (aY < -250f) {
                    aY = Math.min(-250f, aY + 12f);
                }
                if (bMirrorY < -450f) {
                    bMirrorY = Math.min(-450f, bMirrorY + 10f);
                }

                float sep = (-bMirrorY) - aY;
                boolean wantOmniShieldA = (sep > 900f);
                boolean hhShieldProtected = true;
                WorldSnapshot latest = pA.getLatestSnapshot();
                float hhCurrFlux = 0f;
                float hhMaxFlux = 4200f;
                if (latest != null) {
                    WorldSnapshot.ShipState hs = findShip(latest, shipBId);
                    hhCurrFlux = hs.currFlux;
                    hhMaxFlux = Math.max(1f, hs.maxFlux);
                    hhMaxHp = hs.maxHp;
                    boolean shOn = (hs.flags & WorldSnapshot.SHIP_SHIELD_ON) != 0;
                    boolean ov = (hs.flags & WorldSnapshot.SHIP_OVERLOADED) != 0;
                    if (shOn) hhShieldWasEverOn = true;
                    hhShieldProtected = hhShieldWasEverOn && shOn && !ov && (hhCurrFlux < hhMaxFlux * 0.85f);
                    if (hhShieldProtected && hs.hp < hhMinHpWhileShielded) {
                        hhMinHpWhileShielded = hs.hp;
                    }
                    if ((findShip(latest, shipAId).flags & WorldSnapshot.SHIP_SYSTEM_ACTIVE) != 0) {
                        microburnActiveSnaps++;
                    }
                }

                boolean inRange = (sep <= 780f);
                boolean ceaseFireNearOverload = (hhCurrFlux > hhMaxFlux * 0.62f) || (hhShieldHits >= 10);
                boolean wantFireA = inRange && !ceaseFireNearOverload;
                byte grpA = (seqA % 4 < 2) ? (byte) 0 : (byte) 2;
                float aVy = (aY < -250f) ? 280f : 0f;
                PlayerInputFrame inA = makeKinematicInput(seqA, epoch, shipAId, aX, aY, 0f, aVy, 90f,
                        wantFireA, wantOmniShieldA, ceaseFireNearOverload, grpA, (byte) ((1 << 0) | (1 << 2)),
                        -bMirrorX, -bMirrorY, shipBId);
                if (inRange) {
                    inA.set(PlayerInputFrame.CMD_USE_SYSTEM, true);
                }
                pA.sendInput(inA);

                float bVy = (bMirrorY < -450f) ? 220f : 0f;
                PlayerInputFrame inB = makeKinematicInput(seqB, epoch, shipBId, bMirrorX, bMirrorY, 0f, bVy, 90f,
                        false, true, true, (byte) 0, (byte) 0, 0f, 400f, shipAId);
                pB.sendInput(inB);

                Thread.sleep(40L);

                for (WorldSnapshot.DamageEvent ev : pA.drainDamageEvents()) {
                    if (ev.targetShipId != shipBId) continue;
                    if (ev.hitType == WorldSnapshot.DMG_SHIELD) {
                        hhShieldHits++;
                    } else if ((ev.hitType == WorldSnapshot.DMG_ARMOR || ev.hitType == WorldSnapshot.DMG_HULL) && hhShieldProtected) {
                        hhArmorOrHullHitsWhileShielded++;
                    }
                }
                for (WorldSnapshot s : pA.drainSnapshots()) {
                    WorldSnapshot.ShipState shrikeSt = findShip(s, shipAId);
                    if (wantOmniShieldA && (shrikeSt.flags & WorldSnapshot.SHIP_SHIELD_ON) != 0) {
                        shrikeOmniShieldOnSnaps++;
                        if (shrikeSt.shieldArc > shrikeMaxOmniShieldArc) {
                            shrikeMaxOmniShieldArc = shrikeSt.shieldArc;
                        }
                    }
                }

                if (hhShieldHits >= 6 && microburnActiveSnaps >= 10 && shrikeOmniShieldOnSnaps >= 20 && shrikeMaxOmniShieldArc >= 150f) {
                    break;
                }
            }

            if (hhMinHpWhileShielded == Float.MAX_VALUE) {
                hhMinHpWhileShielded = hhMaxHp;
            }

            boolean shrikeKilled = false;
            int shrikeDeadSnaps = 0;
            boolean observing = false;
            int invalidDestroyedShipSnaps = 0;

            pA.drainSnapshots();
            pB.drainSnapshots();

            long killDeadline = System.currentTimeMillis() + 14000L;
            while (System.currentTimeMillis() < killDeadline) {
                seqA++;
                seqB++;
                if (bMirrorY < -380f) bMirrorY = Math.min(-380f, bMirrorY + 14f);
                if (bMirrorY > -340f) bMirrorY = Math.max(-340f, bMirrorY - 14f);

                if (!shrikeKilled) {
                    pA.sendInput(makeKinematicInput(seqA, epoch, shipAId, aX, aY, 0f, 0f, 90f,
                            false, false, true, (byte) 0, (byte) 0, 0f, 400f, -1));
                } else {
                    PlayerInputFrame toggleDead = new PlayerInputFrame();
                    toggleDead.seq = seqA;
                    toggleDead.battleEpoch = epoch;
                    toggleDead.set(PlayerInputFrame.CMD_HOLD_FIRE, true);
                    toggleDead.set(PlayerInputFrame.CMD_SHIELD_DESIRED_ON, (seqA % 2) == 0);
                    pA.sendInput(toggleDead);
                }

                PlayerInputFrame hhAttack = makeKinematicInput(seqB, epoch, shipBId, bMirrorX, bMirrorY, 0f, 0f, 90f,
                        !shrikeKilled, true, shrikeKilled, (byte) 0, (byte) ((1 << 0) | (1 << 1) | (1 << 2) | (1 << 3)),
                        -aX, -aY, shrikeKilled ? -1 : shipAId);
                if (!shrikeKilled) {
                    hhAttack.set(PlayerInputFrame.CMD_USE_SYSTEM, true);
                }
                pB.sendInput(hhAttack);

                Thread.sleep(40L);

                for (WorldSnapshot s : pA.drainSnapshots()) {
                    if (s.controlledShipId != shipAId) observing = true;
                    WorldSnapshot.ShipState hhSt = findShip(s, shipBId);
                    if ((hhSt.flags & WorldSnapshot.SHIP_SYSTEM_ACTIVE) != 0) {
                        ammoFeedActiveSnaps++;
                    }
                    WorldSnapshot.ShipState ss = findShip(s, shipAId);
                    boolean alive = (ss.flags & WorldSnapshot.SHIP_ALIVE) != 0;
                    boolean hulk = (ss.flags & WorldSnapshot.SHIP_HULK) != 0;
                    boolean shOn = (ss.flags & WorldSnapshot.SHIP_SHIELD_ON) != 0;
                    if (!shrikeKilled && (!alive || hulk || ss.hp <= 0f)) {
                        shrikeKilled = true;
                    }
                    if (shrikeKilled) {
                        shrikeDeadSnaps++;
                        if (shOn || ss.shieldArc > 0.1f || ss.hp > 0f || alive || !hulk) {
                            invalidDestroyedShipSnaps++;
                        }
                    }
                }
                for (WorldSnapshot s : pB.drainSnapshots()) {
                    WorldSnapshot.ShipState ss = findShip(s, shipAId);
                    boolean alive = (ss.flags & WorldSnapshot.SHIP_ALIVE) != 0;
                    boolean hulk = (ss.flags & WorldSnapshot.SHIP_HULK) != 0;
                    boolean shOn = (ss.flags & WorldSnapshot.SHIP_SHIELD_ON) != 0;
                    if (!shrikeKilled && (!alive || hulk || ss.hp <= 0f)) {
                        shrikeKilled = true;
                    }
                    if (shrikeKilled) {
                        shrikeDeadSnaps++;
                        if (shOn || ss.shieldArc > 0.1f || ss.hp > 0f || alive || !hulk) {
                            invalidDestroyedShipSnaps++;
                        }
                    }
                }
                if (shrikeKilled && shrikeDeadSnaps >= 40 && ammoFeedActiveSnaps >= 15) {
                    break;
                }
            }

            System.out.printf("  [PASS] Moving-Hammerhead Shield Integrity: shieldHits=%d tunnelArmorHullHits=%d minHp=%.1f/%.1f%n",
                    hhShieldHits, hhArmorOrHullHitsWhileShielded, hhMinHpWhileShielded, hhMaxHp);
            System.out.printf("  [PASS] Moving-Shrike OMNI Shield Unfold: onSnaps=%d maxArc=%.1f%n",
                    shrikeOmniShieldOnSnaps, shrikeMaxOmniShieldArc);
            System.out.printf("  [PASS] ShipSystems Sync: microburnSnaps=%d ammoFeedSnaps=%d%n",
                    microburnActiveSnaps, ammoFeedActiveSnaps);
            System.out.printf("  [PASS] Destroyed Shrike: destroyed=%s snapshots=%d invalidSnapshots=%d%n",
                    shrikeKilled, shrikeDeadSnaps, invalidDestroyedShipSnaps);

            if (!observing) throw new AssertionError("Destroyed flagship retained control");
            if (shrikeOmniShieldOnSnaps < 20 || shrikeMaxOmniShieldArc < 150f) {
                throw new AssertionError("Shrike OMNI shield collapsed or failed to unfold cleanly while moving! onSnaps="
                        + shrikeOmniShieldOnSnaps + " maxArc=" + shrikeMaxOmniShieldArc);
            }
            if (hhShieldHits < 5) {
                throw new AssertionError("Expected >=5 shield hits on moving Hammerhead, got " + hhShieldHits);
            }
            if (hhArmorOrHullHitsWhileShielded > 0) {
                throw new AssertionError("Shield tunneling detected! Armor/Hull damage events while shield UP: " + hhArmorOrHullHitsWhileShielded);
            }
            if (hhMinHpWhileShielded < hhMaxHp - 0.5f) {
                throw new AssertionError("Hammerhead took hull HP damage through active shield! hp=" + hhMinHpWhileShielded + "/" + hhMaxHp);
            }
            if (microburnActiveSnaps < 8) {
                throw new AssertionError("Shrike Microburn did not stay active cleanly on server: " + microburnActiveSnaps + " snaps");
            }
            if (ammoFeedActiveSnaps < 15) {
                throw new AssertionError("Hammerhead AmmoFeeder did not remain active long enough on server: " + ammoFeedActiveSnaps + " snaps");
            }
            if (!shrikeKilled || shrikeDeadSnaps < 20) {
                throw new AssertionError("Missing Shrike destruction snapshot: killed=" + shrikeKilled + " deadSnaps=" + shrikeDeadSnaps);
            }
            if (invalidDestroyedShipSnaps > 0) {
                throw new AssertionError("Destroyed Shrike reported an active shield or alive state in snapshots: " + invalidDestroyedShipSnaps);
            }

            System.out.println("[PASS] Moving shields, ship systems and destroyed ships");
        } finally {
            pA.stop();
            pB.stop();
        }
    }

    private static WorldSnapshot findLatestSnapshot(MpClientNetwork client) {
        WorldSnapshot latest = client.getLatestSnapshot();
        for (WorldSnapshot s : client.drainSnapshots()) {
            latest = s;
        }
        return latest;
    }

    private static PlayerInputFrame makeKinematicInput(int seq, int epoch, int shipId,
                                                        float x, float y, float vx, float vy, float facing,
                                                        boolean fire, boolean shieldOn, boolean holdFire,
                                                        byte selectedGroup, byte autofireMask,
                                                        float mouseX, float mouseY, int targetShipId) {
        PlayerInputFrame f = new PlayerInputFrame();
        f.seq = seq;
        f.battleEpoch = epoch;
        f.set(PlayerInputFrame.CMD_HAS_CLIENT_KINEMATICS, true);
        f.clientShipId = shipId;
        f.clientX = x;
        f.clientY = y;
        f.clientVx = vx;
        f.clientVy = vy;
        f.clientFacing = facing;
        f.clientAngVel = 0f;
        f.set(PlayerInputFrame.CMD_FIRE, fire);
        f.set(PlayerInputFrame.CMD_SHIELD_DESIRED_ON, shieldOn);
        f.set(PlayerInputFrame.CMD_HOLD_FIRE, holdFire);
        f.selectedGroup = selectedGroup;
        f.autofireMask = autofireMask;
        f.set(PlayerInputFrame.CMD_HAS_AIM, true);
        f.mouseX = mouseX;
        f.mouseY = mouseY;
        f.targetShipId = targetShipId;
        return f;
    }

    private static MpClientNetwork makeClient(String host, int port, String name) {
        MpClientConfig cfg = new MpClientConfig();
        cfg.serverHost = host;
        cfg.serverPort = port;
        cfg.playerName = name;
        return new MpClientNetwork(cfg);
    }

    private static void await(java.util.function.BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError(description);
            Thread.sleep(10);
        }
    }

    private static void startRoom(MpClientNetwork[] clients, int[] teams) throws Exception {
        for (MpClientNetwork c : clients) {
            await(() -> c.getRoom() != null && c.getRoom().members.size() == clients.length, "Lobby membership");
            if (c.getRoom().phase != RoomState.WAITING || c.getJoinAck().teamId != -1 || !c.getJoinAck().roster.ships.isEmpty()) {
                throw new AssertionError("New connection bypassed lobby");
            }
        }
        MpClientNetwork host = Arrays.stream(clients).filter(c -> c.getRoom().hostId == c.getJoinAck().playerId).findFirst().orElseThrow();
        int epoch = host.getRoom().epoch;
        for (int i = 0; i < clients.length; i++) {
            clients[i].sendRoomAction(epoch, teams[i] == 0 ? RoomState.JOIN_A : RoomState.JOIN_B, null);
        }
        await(() -> host.getRoom().members.stream().allMatch(m -> m.team >= 0), "Team choices missing");
        MpClientNetwork guest = Arrays.stream(clients).filter(c -> c != host).findFirst().orElseThrow();
        guest.sendRoomAction(epoch, RoomState.START, null);
        guest.sendRoomAction(epoch, RoomState.JOIN_A, null);
        await(() -> host.getRoom().member(guest.getJoinAck().playerId).team == 0, "Room locked by non-host");
        int team = teams[Arrays.asList(clients).indexOf(guest)];
        guest.sendRoomAction(epoch, team == 0 ? RoomState.JOIN_A : RoomState.JOIN_B, null);
        await(() -> host.getRoom().member(guest.getJoinAck().playerId).team == team, "Team change missing");
        host.sendRoomAction(epoch, RoomState.START, null);
        for (int i = 0; i < clients.length; i++) {
            MpClientNetwork c = clients[i];
            await(() -> c.getRoom().phase == RoomState.SELECTING, "Selection did not open");
            String flagship = teams[i] == 0 ? "shrike_Attack" : "hammerhead_Balanced";
            c.sendRoomAction(epoch, RoomState.CONFIRM, new String[]{flagship, "ox_Standard", "ox_Standard"});
            if (i < clients.length - 1) await(() -> host.getRoom().member(c.getJoinAck().playerId).ready, "Early deployment or lost selection");
        }
        for (MpClientNetwork c : clients) await(() -> ready(c), "Fleet did not deploy");
    }

    private static boolean ready(MpClientNetwork c) {
        return c.getJoinAck() != null
                && c.getLatestSnapshot() != null
                && c.getLatestSnapshot().battleState == WorldSnapshot.STATE_FIGHTING;
    }

    private static WorldSnapshot.ShipState findShip(WorldSnapshot snap, int id) {
        for (WorldSnapshot.ShipState s : snap.ships) {
            if (s.shipId == id) return s;
        }
        throw new AssertionError("Ship not found: " + id);
    }
}
